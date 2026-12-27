package app.noveltts.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog

/**
 * HTTP 转发静音保活的纯状态机：仅在「用户开启 + 转发运行中 + 独立背景音乐未播放 + 活跃窗口内」
 * 要求维持静音媒体通道；空闲超过 [idleTimeoutMs] 或停服/让位时自动退出。
 */
internal class FreezeGuardGate(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    @Volatile
    var lastActivityMs: Long? = null
        private set
    private var holdingAudio: Boolean = false

    val isHoldingAudio: Boolean get() = holdingAudio

    fun recordActivity(nowMs: Long) {
        lastActivityMs = nowMs
    }

    fun clearActivity() {
        lastActivityMs = null
    }

    fun resetHolding() {
        holdingAudio = false
    }

    fun shouldHoldAudio(
        enabled: Boolean,
        forwardRunning: Boolean,
        independentMusicPlaying: Boolean,
        nowMs: Long,
    ): Boolean {
        if (!enabled || !forwardRunning) return false
        if (independentMusicPlaying) return false
        val activeAt = lastActivityMs ?: return false
        return nowMs - activeAt < idleTimeoutMs
    }

    /** 返回距离自动停轨的剩余毫秒数；当前未持有静音轨时返回 null，避免空闲期无效唤醒。 */
    fun remainingIdleMs(nowMs: Long): Long? {
        if (!holdingAudio) return null
        val activeAt = lastActivityMs ?: return 0L
        return (idleTimeoutMs - (nowMs - activeAt)).coerceAtLeast(0L)
    }

    /**
     * 推进状态机并返回本次是否需要切换静音轨：
     * - `+1`：从未持有进入持有（启动静音轨并补齐 MEDIA_PLAYBACK 前台类型）
     * - `-1`：从持有退出持有（停止静音轨并按需降回前台类型）
     * - `0`：状态不变
     */
    fun evaluate(
        enabled: Boolean,
        forwardRunning: Boolean,
        independentMusicPlaying: Boolean,
        nowMs: Long,
    ): Int {
        if (!enabled || !forwardRunning) {
            lastActivityMs = null
        }
        val desired = shouldHoldAudio(enabled, forwardRunning, independentMusicPlaying, nowMs)
        if (desired == holdingAudio) return 0
        holdingAudio = desired
        return if (desired) 1 else -1
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 5 * 60 * 1000L
    }
}

/**
 * 使用极低开销静态循环全零 PCM 维持系统 AudioMix 活跃（8 kHz 单声道 0.5 秒静音循环），
 * 绝不申请音频焦点，避免打断阅读器、游戏或其他应用播放。
 */
internal interface SilentAudioDriver {
    fun start(): Boolean
    fun stop()
}

internal class SilentKeepAliveTrack : SilentAudioDriver {
    private val lock = Any()
    private var track: AudioTrack? = null

    override fun start(): Boolean = synchronized(lock) {
        if (track != null) return@synchronized true
        val sampleRate = 8_000
        val pcm = ByteArray(sampleRate) // 0.5 秒 8 kHz 16-bit 单声道全零静音（4000 帧 / 8000 字节）
        val frameCount = pcm.size / 2
        val created = runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
                .apply {
                    val written = write(pcm, 0, pcm.size)
                    check(written == pcm.size) { "静音轨写入字节不足：$written/${pcm.size}" }
                    val loopResult = setLoopPoints(0, frameCount, -1)
                    check(loopResult == AudioTrack.SUCCESS) { "静音轨循环设置失败：$loopResult" }
                    play()
                }
        }.onFailure { error ->
            DiagnosticsLog.warn(Category.ENGINE, "HTTP 转发静音保活启动失败", error.message?.take(200))
        }.getOrNull()
        if (created == null) return@synchronized false
        track = created
        true
    }

    override fun stop() {
        synchronized(lock) {
            val current = track ?: return
            track = null
            runCatching { current.pause() }
            runCatching { current.flush() }
            runCatching { current.stop() }
            runCatching { current.release() }
        }
    }
}

/** 协调 HTTP 转发防冻结静音保活与前台服务类型切换。 */
internal class ForwardFreezeGuard(
    private val driver: SilentAudioDriver = SilentKeepAliveTrack(),
    private val idleTimeoutMs: Long = FreezeGuardGate.DEFAULT_IDLE_TIMEOUT_MS,
    private val diagnostics: FreezeGuardDiagnostics? = null,
    private val onMediaActiveChanged: (Boolean) -> Unit = {},
) {
    private val lock = Any()
    private val gate = FreezeGuardGate(idleTimeoutMs)
    @Volatile
    private var active = false

    val isActive: Boolean get() = active

    /** 仅观测两个可见字段，不参与状态判定；不能等保活锁，否则会掩盖回调已到达但音轨调用阻塞的现场。 */
    fun diagnosticSnapshot(): FreezeGuardSnapshot = FreezeGuardSnapshot(active, gate.lastActivityMs, idleTimeoutMs)

    fun remainingIdleMs(nowMs: Long): Long? = synchronized(lock) {
        gate.remainingIdleMs(nowMs)
    }

    fun onRequestActivity(
        enabled: Boolean,
        forwardRunning: Boolean,
        independentMusicPlaying: Boolean,
        nowMs: Long,
    ) {
        var transition = 0
        var started = false
        synchronized(lock) {
            if (enabled && forwardRunning) {
                gate.recordActivity(nowMs)
                diagnostics?.activity(diagnosticSnapshot())
            }
            transition = gate.evaluate(enabled, forwardRunning, independentMusicPlaying, nowMs)
            if (transition > 0) {
                diagnostics?.event("forward-guard-start-call", diagnosticSnapshot(), "reason=request")
                started = driver.start()
                diagnostics?.event("forward-guard-start-return", diagnosticSnapshot(), "started=$started")
                if (!started) {
                    // 音频轨启动失败时仅回滚持有态，保留活跃窗口以便下次活动重试。
                    gate.resetHolding()
                    return
                }
                active = true
                DiagnosticsLog.info(Category.ENGINE, "HTTP 转发静音保活已启动", "空闲 ${idleTimeoutMs / 60_000} 分钟后自动停用")
            } else if (transition < 0) {
                diagnostics?.event("forward-guard-stop-call", diagnosticSnapshot(), "reason=${stopCode(enabled, forwardRunning, independentMusicPlaying)}")
                driver.stop()
                active = false
                diagnostics?.event("forward-guard-stop-return", diagnosticSnapshot())
                DiagnosticsLog.info(Category.ENGINE, "HTTP 转发静音保活已停用", stopReason(enabled, forwardRunning, independentMusicPlaying))
            }
        }
        if (transition > 0 && started) onMediaActiveChanged(true)
        else if (transition < 0) onMediaActiveChanged(false)
    }

    fun sync(
        enabled: Boolean,
        forwardRunning: Boolean,
        independentMusicPlaying: Boolean,
        nowMs: Long,
    ) {
        var transition = 0
        var started = false
        synchronized(lock) {
            transition = gate.evaluate(enabled, forwardRunning, independentMusicPlaying, nowMs)
            if (transition > 0) {
                diagnostics?.event("forward-guard-start-call", diagnosticSnapshot(), "reason=sync")
                started = driver.start()
                diagnostics?.event("forward-guard-start-return", diagnosticSnapshot(), "started=$started")
                if (!started) {
                    gate.resetHolding()
                    return
                }
                active = true
                DiagnosticsLog.info(Category.ENGINE, "HTTP 转发静音保活已启动", "独立背景音乐已让位")
            } else if (transition < 0) {
                diagnostics?.event("forward-guard-stop-call", diagnosticSnapshot(), "reason=${stopCode(enabled, forwardRunning, independentMusicPlaying)}")
                driver.stop()
                active = false
                diagnostics?.event("forward-guard-stop-return", diagnosticSnapshot())
                DiagnosticsLog.info(Category.ENGINE, "HTTP 转发静音保活已停用", stopReason(enabled, forwardRunning, independentMusicPlaying))
            }
        }
        if (transition > 0 && started) onMediaActiveChanged(true)
        else if (transition < 0) onMediaActiveChanged(false)
    }

    fun shutdown() {
        val wasActive: Boolean
        synchronized(lock) {
            wasActive = active
            if (wasActive) diagnostics?.event("forward-guard-stop-call", diagnosticSnapshot(), "reason=destroy")
            gate.clearActivity()
            gate.evaluate(enabled = false, forwardRunning = false, independentMusicPlaying = false, nowMs = 0L)
            driver.stop()
            active = false
            if (wasActive) diagnostics?.event("forward-guard-stop-return", diagnosticSnapshot())
        }
        if (wasActive) DiagnosticsLog.info(Category.ENGINE, "HTTP 转发静音保活已停用", "服务销毁")
    }

    private fun stopCode(enabled: Boolean, forwardRunning: Boolean, independentMusicPlaying: Boolean): String = when {
        !forwardRunning -> "server-stopped"
        !enabled -> "disabled"
        independentMusicPlaying -> "music"
        else -> "idle"
    }

    private fun stopReason(enabled: Boolean, forwardRunning: Boolean, independentMusicPlaying: Boolean): String = when {
        !forwardRunning -> "转发已停止"
        !enabled -> "用户已关闭保活开关"
        independentMusicPlaying -> "独立背景音乐播放中，已让位复用"
        else -> "空闲超过 ${idleTimeoutMs / 60_000} 分钟自动停用"
    }
}
