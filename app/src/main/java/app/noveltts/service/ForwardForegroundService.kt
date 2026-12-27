package app.noveltts.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import app.noveltts.MainActivity
import app.noveltts.R
import app.noveltts.audio.BgmCoordinator
import app.noveltts.audio.IndependentBgm
import app.noveltts.data.settings.SettingsStore
import app.noveltts.forward.ForwardController
import app.noveltts.forward.ForwardRuntimeState
import app.noveltts.forward.ForwardServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ForwardForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandsLock = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val throttle = NotificationThrottle(minIntervalMs = FORWARD_NOTIFICATION_THROTTLE_MS)
    private var pendingNotify = false
    private var lastRendered: FormattedNotification? = null
    private lateinit var server: ForwardServer
    private lateinit var settingsStore: SettingsStore
    private var powerManager: PowerManager? = null
    @Volatile private var freezeGuardEnabled = false
    @Volatile private var freezeGuardTimeoutScheduled = false
    private var idleClearScheduled = false
    private var screenOnReceiverRegistered = false
    private val freezeGuardDiagnostics = FreezeGuardDiagnostics(SystemClock::elapsedRealtime, SystemClock::uptimeMillis)
    private val freezeGuard = ForwardFreezeGuard(diagnostics = freezeGuardDiagnostics) {
        mainHandler.post { if (!destroyed) syncOwners() }
    }
    private var pendingCommands = 0
    private var lastStartId = 0
    private var destroyed = false
    private val music get() = BgmCoordinator.state.value.independent
    private var foregroundMusic = IndependentBgm.OFF

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                freezeGuardDiagnostics.screenOn(freezeGuard.diagnosticSnapshot(), freezeGuardTimeoutScheduled, destroyed)
            }
            if (!destroyed && intent?.action == Intent.ACTION_SCREEN_ON) {
                scheduleNotificationUpdate(immediate = true)
            }
        }
    }

    private val freezeGuardTimeoutRunnable: Runnable = Runnable {
        freezeGuardDiagnostics.executed(freezeGuard.diagnosticSnapshot())
        freezeGuardTimeoutScheduled = false
        if (destroyed) return@Runnable
        syncFreezeGuard()
        scheduleFreezeGuardTimeoutOnMain()
    }

    private val idleClearRunnable: Runnable = Runnable {
        idleClearScheduled = false
        if (destroyed) return@Runnable
        val delay = currentIdleClearDelayMs()
        if (delay != null) {
            idleClearScheduled = true
            mainHandler.postDelayed(idleClearRunnable, delay)
        } else {
            scheduleNotificationUpdate(immediate = true)
        }
    }

    private val notifyRunnable = Runnable {
        pendingNotify = false
        emitNotification(immediate = false)
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "HTTP 转发与背景音乐", NotificationManager.IMPORTANCE_LOW).apply {
                description = "转发监听、语音合成和独立播放状态。"
                setShowBadge(false)
            },
        )
        powerManager = getSystemService(PowerManager::class.java)
        app.noveltts.data.backup.ConfigurationRecovery.recover(this)
        settingsStore = SettingsStore(this).also { it.attachDiagnostics() }
        freezeGuardDiagnostics.event("forward-guard-service-create", freezeGuard.diagnosticSnapshot())
        freezeGuardEnabled = settingsStore.forwardFreezeGuard
        server = ForwardServer(
            context = this,
            onActivityChanged = { onForwardActivityChanged() },
            onSynthesisActivity = { onSynthesisRequestActivity() },
            onServerStopped = { onServerStopped() },
        )
        val screenFilter = IntentFilter(Intent.ACTION_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenOnReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenOnReceiver, screenFilter)
            }
            screenOnReceiverRegistered = true
        }
        scope.launch(Dispatchers.Main) {
            BgmCoordinator.state.collect { state ->
                val mode = state.independent
                syncFreezeGuard()
                if (mode != foregroundMusic) {
                    syncOwners()
                } else if (mode.active) {
                    scheduleNotificationUpdate(immediate = true)
                }
            }
        }
        scope.launch(Dispatchers.Main) {
            ForwardController.freezeGuardRevision.drop(1).collect {
                freezeGuardEnabled = settingsStore.forwardFreezeGuard
                syncFreezeGuard()
                scheduleFreezeGuardTimeoutOnMain()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val action = intent?.action
        if (action == ACTION_PLAY_BGM || action == ACTION_PAUSE_BGM || action == ACTION_RESUME_BGM || action == ACTION_END_BGM) {
            when {
                action == ACTION_PLAY_BGM -> BgmCoordinator.setIndependent(this, IndependentBgm.PLAYING)
                !music.active -> Unit
                action == ACTION_END_BGM -> BgmCoordinator.setIndependent(this, IndependentBgm.OFF)
                action == ACTION_PAUSE_BGM -> BgmCoordinator.setIndependent(this, IndependentBgm.PAUSED)
                else -> BgmCoordinator.setIndependent(this, IndependentBgm.PLAYING)
            }
            if (music.active || server.isRunning) {
                promote()
            } else {
                // 过期的通知动作也必须先满足 startForegroundService 的启动约定。
                if (lastRendered == null) promote()
                syncOwners()
            }
            return START_NOT_STICKY
        }
        promote()
        val commandId = intent?.getStringExtra(EXTRA_COMMAND)
        val command = ForwardController.take(commandId)
            .also {
                if (commandId != null && it == null) {
                    syncOwners()
                    return START_NOT_STICKY
                }
            }
            ?: ForwardController.Command(
                ForwardController.configured(this).let {
                    if (intent?.action == ACTION_STOP) it.copy(enabled = false) else it
                },
                persist = intent?.action == ACTION_STOP,
            )
        pendingCommands++
        scope.launch {
            try {
                commandsLock.withLock {
                    command.lock.withLock commandLock@{
                        if (command.cancelled) {
                            return@commandLock
                        }
                        val previous = server.runningConfig
                        val wasRunning = server.isRunning
                        val result = runCatching {
                            val config = command.config
                            config.validationError()?.let { error(it) }
                            if (config.enabled) check(server.start(config)) { server.lastError ?: "服务未开始监听" }
                            else server.stop()
                            if (command.persist) SettingsStore(this@ForwardForegroundService).commitForward(config)
                            ForwardRuntimeState(config.enabled, server.isRunning, false, host = config.host, port = config.port)
                        }
                        if (result.isFailure) {
                            val message = result.exceptionOrNull()?.message ?: "配置应用失败"
                            if (previous != null) server.start(previous) else server.stop()
                            ForwardController.publish(
                                ForwardRuntimeState(
                                    command.config.enabled,
                                    server.isRunning,
                                    error = message,
                                    host = previous?.host.orEmpty(),
                                    port = previous?.port ?: 0,
                                ),
                            )
                        } else {
                            val stopMusic = shouldEndIndependentBgm(
                                wasRunning = wasRunning,
                                enabled = command.config.enabled,
                                persist = command.persist,
                                linked = if (wasRunning && !command.config.enabled && command.persist) {
                                    SettingsStore(this@ForwardForegroundService).bgmStopWithForward
                                } else {
                                    false
                                },
                            )
                            if (stopMusic) {
                                BgmCoordinator.setIndependent(this@ForwardForegroundService, IndependentBgm.OFF)
                            }
                            ForwardController.publish(result.getOrThrow())
                        }
                        command.result.complete(result)
                    }
                }
            } finally {
                mainHandler.post {
                    pendingCommands--
                    syncOwners()
                }
                if (!command.result.isCompleted) {
                    command.result.complete(Result.failure(IllegalStateException("转发服务已停止")))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // 主线程统一判定，停止监听不能带走仍在独立播放的歌单，反之亦然。
    private fun syncOwners() {
        if (destroyed || pendingCommands > 0) return
        freezeGuardEnabled = settingsStore.forwardFreezeGuard
        syncFreezeGuard()
        scheduleFreezeGuardTimeoutOnMain()
        syncIdleClearTimerOnMain()
        if (server.isRunning || music.active) {
            promote()
        } else if (stopSelfResult(lastStartId)) {
            foregroundMusic = IndependentBgm.OFF
            cancelPendingNotify()
            cancelFreezeGuardTimeout()
            cancelIdleClearTimer()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun onForwardActivityChanged() {
        if (destroyed || !::server.isInitialized) return
        publishServerRuntime()
        mainHandler.post {
            if (!destroyed) syncIdleClearTimerOnMain()
        }
        scheduleNotificationUpdate(immediate = false)
    }

    private fun onServerStopped() {
        if (destroyed || !::server.isInitialized) return
        publishServerRuntime()
        mainHandler.post {
            if (!destroyed) syncOwners()
        }
    }

    private fun publishServerRuntime() {
        val current = ForwardController.state.value
        if (!current.running || current.applying) return
        val updated = current.copy(
            running = server.isRunning,
            error = server.lastError,
            activeRequests = server.activeRequests,
            queuedRequests = server.queuedRequests,
        )
        if (updated != current) {
            ForwardController.publish(updated)
        }
    }

    private fun onSynthesisRequestActivity() {
        if (destroyed || !::server.isInitialized || !::settingsStore.isInitialized) return
        freezeGuard.onRequestActivity(
            enabled = freezeGuardEnabled,
            forwardRunning = server.isRunning,
            independentMusicPlaying = music == IndependentBgm.PLAYING,
            nowMs = SystemClock.elapsedRealtime(),
        )
        if (freezeGuard.isActive && !freezeGuardTimeoutScheduled) {
            val accepted = mainHandler.post { if (!destroyed) scheduleFreezeGuardTimeoutOnMain() }
            freezeGuardDiagnostics.event("forward-guard-dispatch", freezeGuard.diagnosticSnapshot(), "accepted=$accepted")
        }
    }

    private fun syncFreezeGuard() {
        if (destroyed || !::server.isInitialized || !::settingsStore.isInitialized) return
        freezeGuard.sync(
            enabled = freezeGuardEnabled,
            forwardRunning = server.isRunning,
            independentMusicPlaying = music == IndependentBgm.PLAYING,
            nowMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun scheduleFreezeGuardTimeoutOnMain() {
        val remaining = freezeGuard.remainingIdleMs(SystemClock.elapsedRealtime())
        if (remaining == null) {
            cancelFreezeGuardTimeout()
        } else if (!freezeGuardTimeoutScheduled) {
            freezeGuardTimeoutScheduled = true
            val delay = remaining.coerceAtLeast(1L)
            val observation = freezeGuardDiagnostics.scheduling(delay)
            val accepted = mainHandler.postDelayed(freezeGuardTimeoutRunnable, delay)
            freezeGuardDiagnostics.scheduled(observation, accepted, freezeGuard.diagnosticSnapshot())
        }
    }

    private fun cancelFreezeGuardTimeout() {
        mainHandler.removeCallbacks(freezeGuardTimeoutRunnable)
        freezeGuardTimeoutScheduled = false
        freezeGuardDiagnostics.cancelled(freezeGuard.diagnosticSnapshot())
    }

    private fun currentIdleClearDelayMs(): Long? {
        if (!::server.isInitialized) return null
        val runtime = ForwardController.state.value
        return forwardIdleClearDelayMs(
            running = runtime.running && server.isRunning,
            activeRequests = server.activeRequests,
            queuedRequests = server.queuedRequests,
            lastActiveAtMs = server.activitySnapshot().lastActiveAtMs,
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun syncIdleClearTimerOnMain() {
        val delay = currentIdleClearDelayMs()
        if (delay == null) {
            cancelIdleClearTimer()
        } else if (!idleClearScheduled) {
            idleClearScheduled = true
            mainHandler.postDelayed(idleClearRunnable, delay)
        }
    }

    private fun cancelIdleClearTimer() {
        mainHandler.removeCallbacks(idleClearRunnable)
        idleClearScheduled = false
    }

    override fun onDestroy() {
        destroyed = true
        freezeGuardDiagnostics.event("forward-guard-destroy-start", freezeGuard.diagnosticSnapshot(), "scheduled=$freezeGuardTimeoutScheduled")
        if (screenOnReceiverRegistered) {
            screenOnReceiverRegistered = false
            runCatching { unregisterReceiver(screenOnReceiver) }
        }
        freezeGuard.shutdown()
        cancelFreezeGuardTimeout()
        cancelIdleClearTimer()
        cancelPendingNotify()
        scope.cancel()
        if (music.active) BgmCoordinator.setIndependent(this, IndependentBgm.OFF)
        if (::server.isInitialized) server.shutdown()
        freezeGuardDiagnostics.event("forward-guard-destroy-finish", freezeGuard.diagnosticSnapshot())
        ForwardController.publish(
            ForwardController.state.value.copy(
                running = false,
                applying = false,
                activeRequests = 0,
                queuedRequests = 0,
            ),
        )
        super.onDestroy()
    }

    private fun emitNotification(immediate: Boolean) {
        val runtime = ForwardController.state.value
        if (destroyed || (!runtime.running && !runtime.applying && !music.active)) return
        val interactive = powerManager?.isInteractive ?: true
        if (shouldSkipScreenOffForwardNotification(interactive, immediate, lastRendered != null)) return
        val formatted = currentFormattedNotification()
        if (formatted == lastRendered) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        lastRendered = formatted
        throttle.markEmitted(SystemClock.elapsedRealtime())
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(formatted)) }
    }

    private fun scheduleNotificationUpdate(immediate: Boolean) {
        mainHandler.post {
            val runtime = ForwardController.state.value
            if (destroyed || (!runtime.running && !runtime.applying && !music.active)) return@post
            val interactive = powerManager?.isInteractive ?: true
            if (shouldSkipScreenOffForwardNotification(interactive, immediate, lastRendered != null)) return@post
            val delay = throttle.delayBeforeEmit(SystemClock.elapsedRealtime(), immediate)
            if (delay <= 0L) {
                mainHandler.removeCallbacks(notifyRunnable)
                pendingNotify = false
                emitNotification(immediate)
            } else if (!pendingNotify) {
                pendingNotify = true
                mainHandler.postDelayed(notifyRunnable, delay)
            }
        }
    }

    private fun cancelPendingNotify() {
        mainHandler.removeCallbacks(notifyRunnable)
        pendingNotify = false
        lastRendered = null
        throttle.reset()
    }

    private fun currentFormattedNotification(): FormattedNotification {
        val runtime = ForwardController.state.value
        val active = if (::server.isInitialized) server.activeRequests else runtime.activeRequests
        val queued = if (::server.isInitialized) server.queuedRequests else runtime.queuedRequests
        val activity = if (::server.isInitialized) server.activitySnapshot() else null
        return NotificationFormatter.formatForward(
            snapshot = ForwardNotificationSnapshot(
                host = runtime.host,
                port = runtime.port,
                running = runtime.running,
                applying = runtime.applying,
                activeRequests = active,
                queuedRequests = queued,
                speaker = activity?.speaker.orEmpty(),
                voiceName = activity?.voiceName.orEmpty(),
                sentence = activity?.sentence.orEmpty(),
                music = BgmCoordinator.state.value,
                lastActiveAtMs = activity?.lastActiveAtMs ?: 0L,
            ),
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun buildNotification(formatted: FormattedNotification): Notification {
        val openSettings = PendingIntent.getActivity(
            this,
            REQ_OPEN_FORWARD,
            Intent(this, MainActivity::class.java).putExtra("open", if (music.active) "bgm" else "external"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openRoles = PendingIntent.getActivity(
            this,
            REQ_OPEN_ROLES,
            Intent(this, MainActivity::class.java).putExtra("open", "books"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getForegroundService(
            this,
            REQ_STOP_FORWARD,
            Intent(this, ForwardForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val publicVersion = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif_forward)
            .setContentTitle(formatted.publicTitle)
            .setContentText(formatted.publicText)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()

        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif_forward)
            .setContentTitle(formatted.title)
            .setContentText(formatted.text)
            .setContentIntent(openSettings)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
        val mode = music
        if (mode.active) {
            val paused = mode == IndependentBgm.PAUSED
            builder.addAction(musicAction(if (paused) "继续音乐" else "暂停音乐", if (paused) ACTION_RESUME_BGM else ACTION_PAUSE_BGM))
            builder.addAction(musicAction("结束独立播放", ACTION_END_BGM))
        } else {
            builder.addAction(Notification.Action.Builder(null, "角色规则", openRoles).build())
        }
        if (ForwardController.state.value.running) {
            builder.addAction(Notification.Action.Builder(null, "停止转发", stop).build())
        }
        formatted.subText?.let { builder.setSubText(it) }
        formatted.bigText?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
        return builder.build()
    }

    private fun musicAction(label: String, action: String): Notification.Action {
        val pending = PendingIntent.getForegroundService(
            this, REQ_MUSIC, Intent(this, ForwardForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(null, label, pending).build()
    }

    private fun promote() {
        foregroundMusic = music
        val formatted = currentFormattedNotification()
        lastRendered = formatted
        throttle.markEmitted(SystemClock.elapsedRealtime())
        val notification = buildNotification(formatted)
        val needsMedia = foregroundMusic.active || freezeGuard.isActive
        if (Build.VERSION.SDK_INT >= 34) {
            val forwarding = server.isRunning || ForwardController.state.value.applying || !foregroundMusic.active
            val media = if (needsMedia) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            val forward = if (forwarding) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            startForeground(NOTIFICATION_ID, notification, media or forward)
        } else if (Build.VERSION.SDK_INT >= 29 && needsMedia) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val EXTRA_COMMAND = "command"
        const val ACTION_PLAY_BGM = "app.noveltts.action.PLAY_BGM"
        private const val ACTION_PAUSE_BGM = "app.noveltts.action.PAUSE_BGM"
        private const val ACTION_RESUME_BGM = "app.noveltts.action.RESUME_BGM"
        private const val ACTION_END_BGM = "app.noveltts.action.END_BGM"
        private const val REQ_MUSIC = 5
        private const val ACTION_STOP = "app.noveltts.action.STOP_FORWARD"
        private const val CHANNEL = "forward"
        private const val NOTIFICATION_ID = 1002
        private const val REQ_OPEN_FORWARD = 2
        private const val REQ_STOP_FORWARD = 3
        private const val REQ_OPEN_ROLES = 4
        private const val FORWARD_NOTIFICATION_THROTTLE_MS = 1_500L
    }
}

/** 只在命令已成功提交时调用。未监听时保存端口不属于关闭转发。 */
internal fun shouldEndIndependentBgm(wasRunning: Boolean, enabled: Boolean, persist: Boolean, linked: Boolean) =
    wasRunning && !enabled && persist && linked

/** 灭屏期间跳过非关键的纯台词滚动刷新，避免锁屏不可见时高频唤醒 NotificationManagerService；亮屏时由广播立即补刷。 */
internal fun shouldSkipScreenOffForwardNotification(
    interactive: Boolean,
    immediate: Boolean,
    hasRendered: Boolean,
): Boolean = !interactive && !immediate && hasRendered

/** 计算待机后自动清除「上次：角色」文案的精确剩余毫秒数；不在清理窗口内返回 null。 */
internal fun forwardIdleClearDelayMs(
    running: Boolean,
    activeRequests: Int,
    queuedRequests: Int,
    lastActiveAtMs: Long,
    nowMs: Long,
): Long? {
    if (!running || activeRequests > 0 || queuedRequests > 0 || lastActiveAtMs <= 0L) return null
    val elapsed = nowMs - lastActiveAtMs
    return if (elapsed in 0L until NotificationFormatter.FORWARD_IDLE_CLEAR_MS) {
        NotificationFormatter.FORWARD_IDLE_CLEAR_MS - elapsed
    } else {
        null
    }
}
