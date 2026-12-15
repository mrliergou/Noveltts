package app.noveltts.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import app.noveltts.data.config.BgmTrack
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 朗读期间的背景音乐播放器（[android.media.MediaPlayer] 实现）。
 *
 * 设计要点：
 * - 内部只有一条 [HandlerThread]，MediaPlayer 的创建、setDataSource、prepareAsync 与释放均在此执行。
 * - 显式维护 [PlayerState]，绝不在 [PlayerState.PREPARING] 态调用 `start()`，避免触发原生 `-38` 错误自毁。
 * - 优先通过 `openAssetFileDescriptor` 传递 fd 给 MediaPlayer，避开部分机型 `mediaserver` 跨进程读取 SAF URI 失败。
 * - URI 读不到或权限失效时通过回调上报真实原因（含 `permissionDenied` 标记），绝不向外抛异常。
 */
internal class BgmPlayer(
    context: Context,
    private val onStarted: (Long, BgmTrack) -> Unit,
    private val onCompleted: (Long) -> Unit,
    private val onError: (Long, Boolean, String) -> Unit,
) {
    private enum class PlayerState { IDLE, PREPARING, PREPARED, STARTED, PAUSED }
    private enum class Target { PLAY, PAUSE, RELEASE }

    private val appContext: Context = context.applicationContext
    private val thread = HandlerThread(THREAD_NAME).apply { start() }
    private val handler = Handler(thread.looper)
    private val released = AtomicBoolean(false)

    private var player: MediaPlayer? = null
    private var currentTrack: BgmTrack? = null
    private var playerState: PlayerState = PlayerState.IDLE
    private var globalVolumePercent: Int = 30
    private var looping: Boolean = false

    private var generation = 0L
    private var fade = BgmFade()
    private var target = Target.RELEASE
    private val fadeStep = object : Runnable {
        override fun run() = withPlayerErrors {
            val done = fade.step(up = target == Target.PLAY)
            applyVolume()
            if (!done) {
                handler.postDelayed(this, 16L)
            } else if (target == Target.PAUSE) {
                player?.pause()
                playerState = PlayerState.PAUSED
            } else if (target == Target.RELEASE) {
                releasePlayer()
            }
        }
    }

    fun play(track: BgmTrack, globalVolumePercent: Int, looping: Boolean, generation: Long) = runOnWorker {
        this.generation = generation
        applyPlay(track, globalVolumePercent, looping)
    }

    fun updateVolume(globalVolumePercent: Int, trackVolumePercent: Int) = runOnWorker {
        this.globalVolumePercent = globalVolumePercent.coerceIn(0, 100)
        currentTrack = currentTrack?.copy(volumePercent = trackVolumePercent.coerceIn(BgmTrack.VOLUME_RANGE))
        applyVolume()
    }

    fun updateLooping(looping: Boolean) = runOnWorker {
        this.looping = looping
        val active = player ?: return@runOnWorker
        if (playerState == PlayerState.PREPARED || playerState == PlayerState.STARTED) {
            active.isLooping = looping
        }
    }

    fun stop(keepPosition: Boolean = false) = runOnWorker {
        val next = if (keepPosition) Target.PAUSE else Target.RELEASE
        if (target == next || target == Target.RELEASE) return@runOnWorker
        target = next
        if (playerState == PlayerState.STARTED) {
            handler.removeCallbacks(fadeStep)
            fadeStep.run()
        } else if (!keepPosition || playerState != PlayerState.PAUSED) {
            releasePlayer()
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        val posted = handler.post {
            releasePlayer()
            thread.quitSafely()
        }
        if (!posted) thread.quitSafely()
    }

    private fun runOnWorker(block: () -> Unit) {
        if (released.get()) return
        handler.post {
            if (released.get()) return@post
            withPlayerErrors(block)
        }
    }

    private fun withPlayerErrors(block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            DiagnosticsLog.warn(Category.SPEECH, "背景音乐播放器异常", error.javaClass.simpleName)
            releasePlayer()
            onError(generation, error is SecurityException, "背景音乐播放异常：${error.javaClass.simpleName}")
        }
    }

    private fun applyPlay(track: BgmTrack, globalVolumePercent: Int, looping: Boolean) {
        this.globalVolumePercent = globalVolumePercent.coerceIn(0, 100)
        this.looping = looping
        // 淡出期间再次点继续，也不能复用已决定释放的播放位置。
        val reusePosition = target != Target.RELEASE
        val resuming = target == Target.PAUSE
        target = Target.PLAY
        val current = player
        if (reusePosition && current != null && currentTrack?.uri == track.uri) {
            currentTrack = track
            when (playerState) {
                PlayerState.PREPARING -> {
                    // 仍在异步准备中：禁止调用 start()，等 OnPreparedListener 回调时自动应用最新音量与循环设置并启动。
                    return
                }
                PlayerState.PREPARED, PlayerState.PAUSED -> {
                    start(current, track)
                    return
                }
                PlayerState.STARTED -> {
                    current.isLooping = looping
                    applyVolume()
                    if (resuming) {
                        handler.removeCallbacks(fadeStep)
                        fadeStep.run()
                    }
                    onStarted(generation, track)
                    return
                }
                PlayerState.IDLE -> Unit
            }
        }
        releasePlayer()
        prepare(track)
    }

    private fun start(active: MediaPlayer, track: BgmTrack) {
        active.isLooping = looping
        fade = BgmFade()
        applyVolume()
        active.start()
        playerState = PlayerState.STARTED
        handler.post(fadeStep)
        onStarted(generation, track)
    }

    private fun prepare(track: BgmTrack) {
        val created = MediaPlayer()
        player = created
        currentTrack = track
        playerState = PlayerState.PREPARING
        created.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        created.setOnPreparedListener { prepared ->
            if (player !== prepared) return@setOnPreparedListener
            playerState = PlayerState.PREPARED
            withPlayerErrors { start(prepared, currentTrack ?: track) }
        }
        created.setOnCompletionListener { completed ->
            if (player !== completed) return@setOnCompletionListener
            handler.removeCallbacks(fadeStep)
            if (target != Target.PLAY) {
                releasePlayer()
                return@setOnCompletionListener
            }
            playerState = PlayerState.PREPARED
            onCompleted(generation)
        }
        created.setOnErrorListener { failed, what, extra ->
            if (player === failed) {
                val failedTrack = currentTrack ?: track
                val message = "背景音乐播放失败（${failedTrack.displayName}，code=$what/$extra）"
                DiagnosticsLog.warn(Category.SPEECH, message)
                releasePlayer()
                onError(generation, false, message)
            }
            true
        }
        try {
            setDataSourceSafely(created, Uri.parse(track.uri))
            created.prepareAsync()
        } catch (error: SecurityException) {
            val message = "缺少读取权限，无法播放「${track.displayName}」，请重新授权文件或文件夹"
            DiagnosticsLog.warn(Category.SPEECH, message, error.javaClass.simpleName)
            releasePlayer()
            onError(generation, true, message)
        } catch (error: Exception) {
            val message = "背景音乐无法读取（${track.displayName}）"
            DiagnosticsLog.warn(Category.SPEECH, message, error.javaClass.simpleName)
            releasePlayer()
            onError(generation, false, message)
        }
    }

    private fun setDataSourceSafely(target: MediaPlayer, uri: Uri) {
        val afd = appContext.contentResolver.openAssetFileDescriptor(uri, "r")
        if (afd != null) {
            afd.use { descriptor ->
                if (descriptor.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH) {
                    target.setDataSource(descriptor.fileDescriptor)
                } else {
                    target.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                }
            }
        } else {
            target.setDataSource(appContext, uri)
        }
    }

    private fun applyVolume() {
        val active = player ?: return
        if (playerState == PlayerState.IDLE || playerState == PlayerState.PREPARING) return
        val trackPercent = currentTrack?.volumePercent ?: BgmTrack.DEFAULT_VOLUME_PERCENT
        val volume = bgmEffectiveVolume(globalVolumePercent, trackPercent) * fade.gain
        active.setVolume(volume, volume)
    }

    private fun releasePlayer() {
        handler.removeCallbacks(fadeStep)
        val current = player
        player = null
        currentTrack = null
        val previousState = playerState
        playerState = PlayerState.IDLE
        if (current == null) return
        if (previousState == PlayerState.STARTED) {
            runCatching { current.stop() }
        }
        runCatching { current.reset() }
        runCatching { current.release() }
    }

    private companion object {
        const val THREAD_NAME = "noveltts-bgm"
    }
}
