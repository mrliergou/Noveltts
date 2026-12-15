package app.noveltts.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.noveltts.data.config.BgmPlayMode
import app.noveltts.data.config.BgmPlaylist
import app.noveltts.data.config.BgmPlaylistRepository
import app.noveltts.data.config.BgmTrack
import app.noveltts.data.settings.SettingsStore
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 供 UI 展示的真实背景音乐播放状态。 */
data class BgmPlaybackState(
    val isPlaying: Boolean = false,
    val isPreview: Boolean = false,
    val currentTrackId: String? = null,
    val currentTrackName: String = "",
    val lastError: String? = null,
    val permissionError: Boolean = false,
    val independent: IndependentBgm = IndependentBgm.OFF,
)

/**
 * 进程级背景音乐协调器。
 *
 * 统一管理独立播放、应用内朗读、系统 TTS（[app.noveltts.service.NovelTtsService]）与设置页试听，
 * 共享同一只 [BgmPlayer] 与 [BgmQueue]，保证同一时刻最多只播一路背景音乐，且绝不抢占系统音频焦点。
 * 磁盘配置读取始终在 [lock] 外执行，避免与 `CONFIGURATION_LOCK` 形成锁序死锁。
 */
object BgmCoordinator {
    private const val SYSTEM_TTS_GRACE_MS = 3_000L
    private const val SYSTEM_TTS_MAX_AHEAD_MS = 60_000L

    private data class DiskConfig(
        val enabled: Boolean,
        val volumePercent: Int,
        val playMode: BgmPlayMode,
        val tracks: List<BgmTrack>,
    )

    private val lock = Any()
    private val queue = BgmQueue()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(BgmPlaybackState())
    val state: StateFlow<BgmPlaybackState> = _state.asStateFlow()

    private var player: BgmPlayer? = null
    private var playbackGeneration: Long = 0L
    private val independent get() = _state.value.independent

    private var enabled: Boolean = SettingsStore.DEFAULT_BGM_ENABLED
    private var rememberPosition = SettingsStore.DEFAULT_BGM_REMEMBER_POSITION
    private var globalVolumePercent: Int = SettingsStore.DEFAULT_BGM_VOLUME
    private var playMode: BgmPlayMode = BgmPlayMode.DEFAULT
    private var tracks: List<BgmTrack> = emptyList()

    private var appReadingActive: Boolean = false
    private var previewActive: Boolean = false
    private var systemTtsActive: Boolean = false
    private var systemTtsEstimatedEndMs: Long = 0L
    private var systemTtsMinGeneration: Long = 0L

    private val systemTtsStopRunnable: Runnable = object : Runnable {
        override fun run() {
            synchronized(lock) {
                if (!systemTtsActive) return
                val now = SystemClock.elapsedRealtime()
                val remaining = (systemTtsEstimatedEndMs + SYSTEM_TTS_GRACE_MS) - now
                if (remaining > 50L) {
                    mainHandler.postDelayed(this, remaining)
                    return
                }
                systemTtsActive = false
                systemTtsEstimatedEndMs = 0L
                reconcileLocked(null)
            }
        }
    }

    /** 同步设置与歌单（调用方不得持有 `CONFIGURATION_LOCK`）。 */
    fun syncConfig(
        context: Context,
        enabled: Boolean,
        globalVolumePercent: Int,
        playMode: BgmPlayMode,
        tracks: List<BgmTrack>,
        rememberPosition: Boolean,
    ) = synchronized(lock) {
        this.rememberPosition = rememberPosition
        applyConfigLocked(DiskConfig(enabled, globalVolumePercent, playMode, tracks))
        reconcileLocked(context)
    }

    fun setIndependent(context: Context, mode: IndependentBgm, trackId: String? = null) = synchronized(lock) {
        if (mode == IndependentBgm.PAUSED && !independent.active) return@synchronized
        if (mode.active && tracks.isEmpty()) {
            _state.value = BgmPlaybackState(lastError = "请先添加背景音乐文件或文件夹")
            return@synchronized
        }
        if (trackId != null && queue.selectTrack(trackId) == null) return@synchronized
        if (independent == mode && trackId == null) return@synchronized
        if (!independent.active && mode.active) clearSystemTimerLocked()
        previewActive = false
        _state.value = _state.value.copy(independent = mode, isPreview = false, lastError = null, permissionError = false)
        reconcileLocked(context)
    }

    /** 应用内正式朗读开始/结束。 */
    fun setAppReading(context: Context, active: Boolean) {
        val disk = if (active) loadDiskConfig(context) else null
        synchronized(lock) {
            appReadingActive = active
            if (active) {
                previewActive = false
                if (disk != null) applyConfigLocked(disk)
            }
            reconcileLocked(context)
        }
    }

    /** 设置页试听（可指定曲目，默认当前曲目）。 */
    fun startPreview(context: Context, trackId: String? = null) {
        val disk = loadDiskConfig(context)
        synchronized(lock) {
            if (independent.active) return
            applyConfigLocked(disk)
            if (tracks.isEmpty()) {
                previewActive = false
                _state.value = BgmPlaybackState(lastError = "请先添加背景音乐文件或文件夹")
                return
            }
            if (trackId != null) {
                queue.selectTrack(trackId)
            }
            previewActive = true
            // 同曲目已在播放时，MediaPlayer 快速路径不会重新触发 onStarted，需立即同步 isPreview 状态。
            val current = queue.current()
            if (_state.value.isPlaying && current != null && _state.value.currentTrackId == current.id) {
                _state.value = _state.value.copy(isPreview = true, lastError = null, permissionError = false)
            }
            reconcileLocked(context, forcePlay = true)
        }
    }

    fun stopPreview() = synchronized(lock) {
        if (!previewActive) return@synchronized
        previewActive = false
        _state.value = _state.value.copy(isPreview = false)
        reconcileLocked(null)
    }

    fun nextTrack(context: Context) = synchronized(lock) { selectLocked(context, queue.next()) }

    fun previousTrack(context: Context) = synchronized(lock) { selectLocked(context, queue.previous()) }

    private fun selectLocked(context: Context, track: BgmTrack?) {
        if (track == null) return
        _state.value = _state.value.copy(lastError = null, permissionError = false)
        reconcileLocked(context)
    }

    /** 系统 TTS 开始处理一条非空朗读请求；[generation] 低于已停止代际时自动忽略。 */
    fun onSystemTtsRequestStart(context: Context, generation: Long) {
        if (independent.active) return
        val disk = loadDiskConfig(context)
        synchronized(lock) {
            if (generation < systemTtsMinGeneration || independent.active) return
            applyConfigLocked(disk)
            if (!enabled || tracks.isEmpty()) return
            val now = SystemClock.elapsedRealtime()
            systemTtsActive = true
            if (systemTtsEstimatedEndMs < now) {
                systemTtsEstimatedEndMs = now
            }
            scheduleSystemTtsStopLocked(now)
            reconcileLocked(context)
        }
    }

    /** 系统 TTS 交付了一段 PCM 音频，按采样率推进预计播放结束时间。 */
    fun onSystemTtsAudio(context: Context, generation: Long, pcmBytes: Int, sampleRateHz: Int, channels: Int) = synchronized(lock) {
        if (generation < systemTtsMinGeneration || independent.active) return@synchronized
        if (pcmBytes <= 0 || sampleRateHz <= 0 || channels <= 0) return@synchronized
        if (!enabled || tracks.isEmpty()) return@synchronized
        val bytesPerSecond = sampleRateHz.toLong() * 2L * channels.toLong()
        val durationMs = (pcmBytes.toLong() * 1000L) / bytesPerSecond
        val now = SystemClock.elapsedRealtime()
        systemTtsActive = true
        val base = maxOf(now, systemTtsEstimatedEndMs)
        systemTtsEstimatedEndMs = minOf(base + durationMs, now + SYSTEM_TTS_MAX_AHEAD_MS)
        scheduleSystemTtsStopLocked(now)
        reconcileLocked(context)
    }

    /** 系统 TTS 收到 `onStop()` 或服务销毁时立即停播，并推进最小有效代际拦截迟到回调。 */
    fun onSystemTtsStop(newGeneration: Long) = synchronized(lock) {
        if (newGeneration > systemTtsMinGeneration) {
            systemTtsMinGeneration = newGeneration
        }
        clearSystemTimerLocked()
        if (!independent.active) reconcileLocked(null)
    }

    private fun clearSystemTimerLocked() {
        mainHandler.removeCallbacks(systemTtsStopRunnable)
        systemTtsActive = false
        systemTtsEstimatedEndMs = 0L
    }

    fun clearError() = synchronized(lock) {
        _state.value = _state.value.copy(lastError = null, permissionError = false)
    }

    private fun loadDiskConfig(context: Context): DiskConfig {
        val app = context.applicationContext
        val settings = SettingsStore(app)
        val playlist = runCatching {
            BgmPlaylistRepository(app).load(legacyUri = settings.legacyBgmUri())
        }.getOrDefault(BgmPlaylist())
        return DiskConfig(
            enabled = settings.bgmEnabled,
            volumePercent = settings.bgmVolume,
            playMode = BgmPlayMode.fromStorage(settings.bgmPlayMode),
            tracks = playlist.tracks,
        )
    }

    private fun applyConfigLocked(config: DiskConfig) {
        enabled = config.enabled
        globalVolumePercent = config.volumePercent.coerceIn(SettingsStore.BGM_VOLUME_RANGE)
        playMode = config.playMode
        tracks = config.tracks
        queue.update(tracks, playMode)
        if (tracks.isEmpty()) {
            previewActive = false
            _state.value = _state.value.copy(independent = IndependentBgm.OFF)
        }
    }

    private fun scheduleSystemTtsStopLocked(now: Long) {
        mainHandler.removeCallbacks(systemTtsStopRunnable)
        val delayMs = ((systemTtsEstimatedEndMs + SYSTEM_TTS_GRACE_MS) - now).coerceAtLeast(SYSTEM_TTS_GRACE_MS)
        mainHandler.postDelayed(systemTtsStopRunnable, delayMs)
    }

    private fun shouldPlayLocked(): Boolean =
        tracks.isNotEmpty() && independent.wantsAudio(previewActive, enabled && (appReadingActive || systemTtsActive))

    private fun reconcileLocked(context: Context?, forcePlay: Boolean = false) {
        if (!shouldPlayLocked()) {
            playbackGeneration++
            val cur = queue.current()
            val sameTrack = cur != null && cur.id == _state.value.currentTrackId
            player?.stop(keepPosition = independent.keepPosition(rememberPosition, sameTrack))
            _state.value = _state.value.copy(
                isPlaying = false,
                isPreview = false,
                currentTrackId = cur?.id,
                currentTrackName = cur?.displayName.orEmpty(),
            )
            return
        }
        val target = queue.current() ?: queue.update(tracks, playMode) ?: return
        val alreadyPlayingTarget = _state.value.isPlaying && _state.value.currentTrackId == target.id
        if (alreadyPlayingTarget && !forcePlay) {
            player?.let { active ->
                active.updateLooping(shouldLoopSingleTrackLocked())
                active.updateVolume(globalVolumePercent, target.volumePercent)
            }
            return
        }
        val appContext = context?.applicationContext
        if (forcePlay || player != null || appContext != null) {
            if (appContext != null) {
                playTrackLocked(appContext, target)
            } else {
                player?.let { active ->
                    active.updateLooping(shouldLoopSingleTrackLocked())
                    active.updateVolume(globalVolumePercent, target.volumePercent)
                }
            }
        }
    }

    private fun shouldLoopSingleTrackLocked(): Boolean =
        playMode == BgmPlayMode.SINGLE_LOOP || tracks.size <= 1

    private fun ensurePlayerLocked(context: Context): BgmPlayer {
        val existing = player
        if (existing != null) return existing
        val app = context.applicationContext
        return BgmPlayer(
            context = app,
            onStarted = { generation, track ->
                synchronized(lock) {
                    if (!shouldPlayLocked() || generation != playbackGeneration) return@synchronized
                    queue.markPlaybackStarted()
                    val source = when {
                        independent.active -> "independent"
                        previewActive -> "preview"
                        appReadingActive -> "app"
                        systemTtsActive -> "system-tts"
                        else -> "other"
                    }
                    val effective = (bgmEffectiveVolume(globalVolumePercent, track.volumePercent) * 100f).toInt()
                    DiagnosticsLog.debug(
                        Category.SPEECH,
                        "BGM 开始播放",
                        "source=$source · mode=${playMode.name} · vol=$effective% (global=$globalVolumePercent% × track=${track.volumePercent}%)",
                    )
                    _state.value = BgmPlaybackState(
                        isPlaying = true,
                        independent = independent,
                        isPreview = previewActive,
                        currentTrackId = track.id,
                        currentTrackName = track.displayName,
                        lastError = null,
                        permissionError = false,
                    )
                }
            },
            onCompleted = { generation ->
                synchronized(lock) {
                    if (!shouldPlayLocked() || generation != playbackGeneration) return@synchronized
                    val next = queue.onTrackCompleted() ?: return@synchronized
                    playTrackLocked(app, next)
                }
            },
            onError = { generation, permissionDenied, message ->
                synchronized(lock) {
                    if (generation != playbackGeneration) return@synchronized
                    if (!shouldPlayLocked()) {
                        _state.value = _state.value.copy(
                            isPlaying = false,
                            isPreview = false,
                            lastError = message,
                            permissionError = permissionDenied,
                        )
                        return@synchronized
                    }
                    val fallback = queue.skipFailed()
                    if (fallback != null) {
                        _state.value = _state.value.copy(
                            lastError = message,
                            permissionError = permissionDenied,
                        )
                        playTrackLocked(app, fallback)
                    } else {
                        previewActive = false
                        _state.value = BgmPlaybackState(
                            isPlaying = false,
                            isPreview = false,
                            currentTrackId = queue.current()?.id,
                            currentTrackName = queue.current()?.displayName.orEmpty(),
                            lastError = message,
                            permissionError = permissionDenied,
                        )
                    }
                }
            },
        ).also { player = it }
    }

    private fun playTrackLocked(context: Context, track: BgmTrack) {
        playbackGeneration++
        if (_state.value.currentTrackId != track.id) {
            _state.value = _state.value.copy(
                currentTrackId = track.id,
                currentTrackName = track.displayName,
                isPlaying = false,
            )
        }
        val activePlayer = ensurePlayerLocked(context)
        activePlayer.play(
            track = track,
            globalVolumePercent = globalVolumePercent,
            looping = shouldLoopSingleTrackLocked(),
            generation = playbackGeneration,
        )
    }
}
