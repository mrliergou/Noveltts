package app.noveltts.service

import app.noveltts.audio.BgmPlaybackState
import app.noveltts.audio.IndependentBgm

/**
 * 三入口前台服务通知的纯 Kotlin 文本规整、状态映射与节流辅助。
 *
 * - 所有通知均区分「解锁详情（含当前台词）」与「锁屏公开版（零正文隐私）」，默认走 `VISIBILITY_PRIVATE`；
 * - 外部阅读器短句连发通过 [NotificationThrottle] 合并刷新，避免触发 Android 通知限流与视觉闪烁。
 */
enum class PlaybackNotificationSource {
    APP_READING,
    APP_PREVIEW,
    SYSTEM_TTS,
}

data class PlaybackNotificationState(
    val source: PlaybackNotificationSource,
    val speaker: String = "",
    val voiceName: String = "",
    val sentence: String = "",
    val ruleName: String = "",
    val segmentIndex: Int = -1,
    val totalSegments: Int = 0,
    val isPaused: Boolean = false,
    val isPreparing: Boolean = false,
    val bgmActive: Boolean = false,
    val fallbackReason: String? = null,
    val canSkipPrevious: Boolean = false,
    val canSkipNext: Boolean = false,
)

data class ForwardNotificationSnapshot(
    val host: String,
    val port: Int,
    val running: Boolean,
    val applying: Boolean = false,
    val activeRequests: Int = 0,
    val queuedRequests: Int = 0,
    val speaker: String = "",
    val voiceName: String = "",
    val sentence: String = "",
    val music: BgmPlaybackState = BgmPlaybackState(),
    val lastActiveAtMs: Long = 0L,
)

data class FormattedNotification(
    val title: String,
    val text: String,
    val bigText: String?,
    val subText: String?,
    val publicTitle: String,
    val publicText: String,
)

object NotificationFormatter {
    const val COLLAPSED_SNIPPET_MAX = 48
    const val EXPANDED_SNIPPET_MAX = 140
    const val FORWARD_IDLE_CLEAR_MS = 120_000L

    /** 清洗换行、制表符与控制字符，压缩连续空白并按字符数平滑截断。 */
    fun sanitizeSnippet(raw: String, maxChars: Int): String {
        if (raw.isEmpty() || maxChars <= 0) return ""
        val sb = StringBuilder(minOf(raw.length, maxChars + 2))
        var pendingSpace = false
        for (ch in raw) {
            if (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t') continue
            if (ch.isWhitespace()) {
                if (sb.isNotEmpty()) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                if (sb.length >= maxChars) return sb.toString().trimEnd() + "…"
                sb.append(' ')
                pendingSpace = false
            }
            if (sb.length >= maxChars) return sb.toString().trimEnd() + "…"
            sb.append(ch)
        }
        return sb.toString().trim()
    }

    fun speakerVoiceLabel(speaker: String, voiceName: String): String {
        val sp = speaker.trim()
        val vn = voiceName.trim()
        return when {
            sp.isNotEmpty() && vn.isNotEmpty() -> "$sp · $vn"
            sp.isNotEmpty() -> sp
            vn.isNotEmpty() -> vn
            else -> ""
        }
    }

    fun formatPlayback(state: PlaybackNotificationState?): FormattedNotification {
        if (state == null) {
            return FormattedNotification(
                title = "正在朗读",
                text = "准备中…",
                bigText = null,
                subText = null,
                publicTitle = "NovelTTS",
                publicText = "正在朗读",
            )
        }

        val label = speakerVoiceLabel(state.speaker, state.voiceName)
        val collapsed = sanitizeSnippet(state.sentence, COLLAPSED_SNIPPET_MAX)
        val expanded = sanitizeSnippet(state.sentence, EXPANDED_SNIPPET_MAX)
        val progress = if (state.totalSegments > 0 && state.segmentIndex >= 0) {
            "第 ${state.segmentIndex + 1}/${state.totalSegments} 段"
        } else {
            ""
        }
        val rule = state.ruleName.trim()
        val fallback = state.fallbackReason?.trim().orEmpty()

        val title = when (state.source) {
            PlaybackNotificationSource.APP_PREVIEW -> when {
                label.isNotEmpty() -> "试听 · $label"
                else -> "正在试听"
            }

            PlaybackNotificationSource.APP_READING -> when {
                state.isPaused && label.isNotEmpty() -> "已暂停 · $label"
                state.isPaused -> "朗读已暂停"
                label.isNotEmpty() -> label
                else -> "正在朗读"
            }

            PlaybackNotificationSource.SYSTEM_TTS -> when {
                label.isNotEmpty() -> label
                else -> "系统朗读"
            }
        }

        val text = when {
            collapsed.isNotEmpty() -> collapsed
            state.isPreparing -> "正在合成语音…"
            state.isPaused -> "已暂停 · 点击继续朗读"
            state.source == PlaybackNotificationSource.SYSTEM_TTS -> "正在为阅读器合成语音…"
            else -> "点击返回朗读工作台"
        }

        val bigText = buildString {
            if (expanded.isNotEmpty()) append(expanded)
            if (fallback.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("临时回落：").append(fallback)
            }
        }.ifBlank { null }

        val subParts = buildList {
            if (rule.isNotEmpty()) add(rule)
            else if (state.source == PlaybackNotificationSource.SYSTEM_TTS) add("系统语音")
            if (progress.isNotEmpty()) add(progress)
            if (state.bgmActive) add("伴乐")
            if (fallback.isNotEmpty()) add("已回落备用音色")
        }
        val subText = subParts.joinToString(" · ").ifBlank { null }

        // 锁屏公开版本：绝不包含小说台词，仅呈现在读状态与角色/进度概览。
        val publicTitle = when {
            state.source == PlaybackNotificationSource.APP_PREVIEW -> "NovelTTS · 试听中"
            state.isPaused -> "NovelTTS · 已暂停"
            state.source == PlaybackNotificationSource.SYSTEM_TTS -> "NovelTTS · 系统朗读"
            else -> "NovelTTS · 正在朗读"
        }
        val publicParts = buildList {
            if (progress.isNotEmpty()) add(progress)
            if (label.isNotEmpty()) add(label)
        }
        val publicText = publicParts.joinToString(" · ").ifBlank {
            if (state.isPaused) "朗读已暂停" else "语音合成进行中"
        }

        return FormattedNotification(
            title = title,
            text = text,
            bigText = bigText,
            subText = subText,
            publicTitle = publicTitle,
            publicText = publicText,
        )
    }

    fun formatForward(snapshot: ForwardNotificationSnapshot, nowMs: Long): FormattedNotification {
        val music = snapshot.music
        val musicStatus = when {
            !music.independent.active -> ""
            music.independent == IndependentBgm.PAUSED -> "音乐已暂停"
            music.isPlaying -> "独立播放中"
            else -> "音乐准备中"
        }
        val track = sanitizeSnippet(music.currentTrackName, COLLAPSED_SNIPPET_MAX)
        val musicLine = if (musicStatus.isEmpty() || track.isBlank()) musicStatus else "$musicStatus · $track"
        if (!snapshot.running && !snapshot.applying && music.independent.active) {
            return FormattedNotification(
                title = "背景音乐 · $musicStatus",
                text = track.ifBlank { "独立播放" },
                bigText = null,
                subText = null,
                publicTitle = "NovelTTS 背景音乐",
                publicText = musicStatus,
            )
        }
        val address = if (snapshot.host.isNotBlank() && snapshot.port > 0) "${snapshot.host}:${snapshot.port}" else ""
        if (!snapshot.running) {
            val status = if (snapshot.applying) "正在应用监听配置…" else "正在准备监听…"
            return FormattedNotification(
                title = "HTTP 转发",
                text = status,
                bigText = null,
                subText = null,
                publicTitle = "NovelTTS HTTP 转发",
                publicText = status,
            )
        }

        val busy = snapshot.activeRequests > 0 || snapshot.queuedRequests > 0
        val label = speakerVoiceLabel(snapshot.speaker, snapshot.voiceName)

        if (busy) {
            val titleParts = buildList {
                add(if (label.isNotEmpty()) "正在合成 · $label" else "正在合成语音")
                if (snapshot.activeRequests > 1) add("${snapshot.activeRequests} 路")
                if (snapshot.queuedRequests > 0) add("排队 ${snapshot.queuedRequests}")
            }
            val collapsed = sanitizeSnippet(snapshot.sentence, COLLAPSED_SNIPPET_MAX)
            val expanded = sanitizeSnippet(snapshot.sentence, EXPANDED_SNIPPET_MAX)
            val footer = listOf(musicLine, address).filter { it.isNotEmpty() }.joinToString(" · ")
            val bigText = buildString {
                if (expanded.isNotEmpty()) append(expanded)
                if (footer.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(footer)
                }
            }.ifBlank { null }

            return FormattedNotification(
                title = titleParts.joinToString(" · "),
                text = collapsed.ifEmpty { "正在处理阅读器请求…" },
                bigText = bigText,
                subText = musicStatus.ifBlank { "HTTP 转发" },
                publicTitle = "NovelTTS HTTP 转发",
                publicText = if (address.isNotEmpty()) "正在合成语音 · $address" else "正在合成语音",
            )
        }

        val recentlyActive = snapshot.lastActiveAtMs > 0L &&
            (nowMs - snapshot.lastActiveAtMs) in 0L until FORWARD_IDLE_CLEAR_MS
        val idleText = when {
            recentlyActive && label.isNotEmpty() -> listOf(address, "上次：$label").filter { it.isNotEmpty() }.joinToString(" · ")
            address.isNotEmpty() -> "监听 $address · 等待新请求"
            else -> "服务已就绪 · 等待新请求"
        }
        val idleBigText = listOf(
            musicLine,
            if (address.isNotEmpty()) "监听 $address · 等待新请求" else "服务已就绪 · 等待新请求",
            if (recentlyActive && label.isNotEmpty()) "上次：$label" else "",
            "阅读器可继续播放已获取的音频，实际播放状态请以阅读器为准。",
            if (!recentlyActive) "游戏中停声时，可点此通知打开 NovelTTS，再回阅读器从最后听清的段落重播。" else "",
        ).filter { it.isNotEmpty() }.joinToString("\n")

        return FormattedNotification(
            title = "HTTP 转发 · 待机",
            text = musicLine.ifBlank { idleText },
            bigText = idleBigText,
            subText = null,
            publicTitle = "NovelTTS HTTP 转发",
            publicText = if (address.isNotEmpty()) "监听 $address" else "服务运行中",
        )
    }
}

/** 单线程/主线程通知刷新节流器：首帧或关键切换立即放行，连续刷新合并到 [minIntervalMs] 窗口尾部。 */
internal class NotificationThrottle(private val minIntervalMs: Long = 380L) {
    private var lastEmitMs: Long = Long.MIN_VALUE

    fun delayBeforeEmit(nowMs: Long, immediate: Boolean = false): Long {
        if (immediate || lastEmitMs == Long.MIN_VALUE) return 0L
        val elapsed = nowMs - lastEmitMs
        return if (elapsed >= minIntervalMs || elapsed < 0L) 0L else (minIntervalMs - elapsed)
    }

    fun markEmitted(nowMs: Long) {
        lastEmitMs = nowMs
    }

    fun reset() {
        lastEmitMs = Long.MIN_VALUE
    }
}
