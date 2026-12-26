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
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import app.noveltts.MainActivity
import app.noveltts.R

/**
 * 朗读期间的前台服务：保活 + 唤醒锁 + （联网任务时）WiFi 锁 + 动态状态通知。
 *
 * - 应用内朗读绑定原生 `MediaSession` 与 `Notification.MediaStyle`，提供上一段 / 暂停·继续 / 下一段 / 停止；
 * - 系统 TTS 朗读绝不抢占阅读器 `MediaSession`，采用 `BigTextStyle` 展示当前合成句子与「角色规则 / 停止」快捷动作；
 * - 系统 TTS 最后一条 lease 关闭后保留 30 秒保温窗口，窗口内复用服务，到期停止并释放锁；
 * - 默认走 `VISIBILITY_PRIVATE` + 公开精简版，锁屏不泄露小说正文台词。
 */
class PlaybackForegroundService : Service() {

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var wifiLock: WifiManager.WifiLock? = null
    private var serviceDestroyed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val throttle = NotificationThrottle(minIntervalMs = 380L)
    private var pendingNotify = false

    private val renewal = object : Runnable {
        override fun run() {
            val keepAwake = app.noveltts.data.settings.SettingsStore(this@PlaybackForegroundService).keepAwake
            when {
                PlaybackSession.activeCount() > 0 && keepAwake -> {
                    acquireWakeLock()
                    mainHandler.postDelayed(this, 10 * 60 * 1000L)
                }
                PlaybackSession.isWarmGraceActive() && keepAwake -> Unit
                else -> releaseLocks()
            }
        }
    }

    private val warmStop = Runnable {
        if (serviceDestroyed) return@Runnable
        applyServiceAction(PlaybackSession.onWarmStopDue(SystemClock.elapsedRealtime()))
    }

    private val notifyRunnable = Runnable {
        pendingNotify = false
        if (PlaybackSession.currentSnapshot() == null) return@Runnable
        val manager = getSystemService(NotificationManager::class.java) ?: return@Runnable
        throttle.markEmitted(SystemClock.elapsedRealtime())
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getStringExtra(PlaybackSession.EXTRA_SESSION_ID)
            when (intent?.action) {
                PlaybackSession.ACTION_STOP_SYNTHESIS -> PlaybackSession.stop(id)
                PlaybackSession.ACTION_TOGGLE_PAUSE -> PlaybackSession.togglePause(id)
                PlaybackSession.ACTION_PREV_SEGMENT -> PlaybackSession.previous(id)
                PlaybackSession.ACTION_NEXT_SEGMENT -> PlaybackSession.next(id)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceDestroyed = false
        PlaybackSession.setLockStateProvider(this) { lockStateSnapshot() }
        createChannel()
        startAsForeground()
        PlaybackSession.setUpdateListener { immediate -> scheduleNotificationUpdate(immediate) }
        PlaybackSession.setServiceListener {
            mainHandler.post {
                if (serviceDestroyed) return@post
                applyServiceAction(PlaybackSession.reconcileService(SystemClock.elapsedRealtime()))
            }
        }
        val filter = IntentFilter().apply {
            addAction(PlaybackSession.ACTION_STOP_SYNTHESIS)
            addAction(PlaybackSession.ACTION_TOGGLE_PAUSE)
            addAction(PlaybackSession.ACTION_PREV_SEGMENT)
            addAction(PlaybackSession.ACTION_NEXT_SEGMENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(actionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(actionReceiver, filter, app.noveltts.data.voicepack.VoicePackEvents.INTERNAL_PERMISSION, null)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 通知必须在 5 秒内发出，否则系统会抛 ForegroundServiceDidNotStartInTimeException。
        startAsForeground()
        applyServiceAction(PlaybackSession.onServiceStarted(SystemClock.elapsedRealtime()))
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        PlaybackSession.clearLockStateProvider(this)
        PlaybackSession.onServiceDestroyed()
        serviceDestroyed = true
        PlaybackSession.setUpdateListener(null)
        PlaybackSession.setServiceListener(null)
        cancelPendingNotify()
        mainHandler.removeCallbacks(warmStop)
        runCatching { unregisterReceiver(actionReceiver) }
        releaseLocks()
        super.onDestroy()
    }

    private fun applyServiceAction(action: PlaybackServiceAction) {
        when (action) {
            PlaybackServiceAction.None,
            PlaybackServiceAction.StartService -> Unit
            PlaybackServiceAction.Sync -> {
                mainHandler.removeCallbacks(warmStop)
                syncLocks()
            }
            is PlaybackServiceAction.ScheduleStop -> {
                // 保温窗口保留已有锁且不新增获取；到期由 StopAndReleaseLocks 统一释放。
                mainHandler.removeCallbacks(warmStop)
                val delay = (action.deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (delay == 0L) {
                    applyServiceAction(PlaybackSession.onWarmStopDue(SystemClock.elapsedRealtime()))
                } else {
                    mainHandler.postDelayed(warmStop, delay)
                }
            }
            PlaybackServiceAction.StopAndReleaseLocks -> {
                val latest = PlaybackSession.reconcileService(SystemClock.elapsedRealtime())
                if (latest == PlaybackServiceAction.StopAndReleaseLocks) {
                    stopAndRelease()
                } else {
                    applyServiceAction(latest)
                }
            }
        }
    }

    private fun syncLocks() {
        mainHandler.removeCallbacks(renewal)
        if (app.noveltts.data.settings.SettingsStore(this).keepAwake) {
            acquireWakeLock()
            mainHandler.postDelayed(renewal, 10 * 60 * 1000L)
        } else {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
        }
        if (PlaybackSession.requiresNetwork()) {
            acquireWifiLock()
        } else {
            runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
            wifiLock = null
        }
    }

    private fun stopAndRelease() {
        mainHandler.removeCallbacks(warmStop)
        cancelPendingNotify()
        val locks = lockStateSnapshot()
        PlaybackSession.confirmStopRelease(locks)
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun lockStateSnapshot(): PlaybackLockState = PlaybackLockState(
        wakeLock = wakeLock?.isHeld == true,
        wifiLock = wifiLock?.isHeld == true,
    )

    private fun scheduleNotificationUpdate(immediate: Boolean) {
        mainHandler.post {
            if (PlaybackSession.currentSnapshot() == null) return@post
            val delay = throttle.delayBeforeEmit(SystemClock.elapsedRealtime(), immediate)
            if (delay <= 0L) {
                mainHandler.removeCallbacks(notifyRunnable)
                pendingNotify = false
                notifyRunnable.run()
            } else if (!pendingNotify) {
                pendingNotify = true
                mainHandler.postDelayed(notifyRunnable, delay)
            }
        }
    }

    private fun cancelPendingNotify() {
        mainHandler.removeCallbacks(notifyRunnable)
        pendingNotify = false
        throttle.reset()
    }

    private fun startAsForeground() {
        throttle.markEmitted(SystemClock.elapsedRealtime())
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val snapshot = PlaybackSession.currentSnapshot()
        val state = snapshot?.notification
        val sessionId = snapshot?.sessionId
        val formatted = NotificationFormatter.formatPlayback(state)

        val openApp = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openRoles = PendingIntent.getActivity(
            this,
            REQ_OPEN_ROLES,
            Intent(this, MainActivity::class.java).putExtra("open", "books"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = actionBroadcast(REQ_STOP, PlaybackSession.ACTION_STOP_SYNTHESIS, sessionId)

        val publicVersion = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_speech)
            .setContentTitle(formatted.publicTitle)
            .setContentText(formatted.publicText)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_speech)
            .setContentTitle(formatted.title)
            .setContentText(formatted.text)
            .setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)

        formatted.subText?.let { builder.setSubText(it) }

        val useMediaStyle = state?.source == PlaybackNotificationSource.APP_READING && snapshot.mediaToken != null
        if (useMediaStyle) {
            val actionCount: Int
            if (snapshot.supportsSkip && state.totalSegments > 1) {
                val prevIntent = actionBroadcast(REQ_PREV, PlaybackSession.ACTION_PREV_SEGMENT, sessionId)
                val pauseIntent = actionBroadcast(REQ_PAUSE, PlaybackSession.ACTION_TOGGLE_PAUSE, sessionId)
                val nextIntent = actionBroadcast(REQ_NEXT, PlaybackSession.ACTION_NEXT_SEGMENT, sessionId)
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_prev),
                        "上一段",
                        prevIntent,
                    ).build(),
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, if (state.isPaused) R.drawable.ic_notif_play else R.drawable.ic_notif_pause),
                        if (state.isPaused) "继续" else "暂停",
                        pauseIntent,
                    ).build(),
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_next),
                        "下一段",
                        nextIntent,
                    ).build(),
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_stop),
                        "停止",
                        stopIntent,
                    ).build(),
                )
                actionCount = 3
            } else if (snapshot.supportsPause) {
                val pauseIntent = actionBroadcast(REQ_PAUSE, PlaybackSession.ACTION_TOGGLE_PAUSE, sessionId)
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, if (state.isPaused) R.drawable.ic_notif_play else R.drawable.ic_notif_pause),
                        if (state.isPaused) "继续" else "暂停",
                        pauseIntent,
                    ).build(),
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_stop),
                        "停止",
                        stopIntent,
                    ).build(),
                )
                actionCount = 2
            } else {
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_stop),
                        "停止朗读",
                        stopIntent,
                    ).build(),
                )
                actionCount = 1
            }
            val style = Notification.MediaStyle().setMediaSession(snapshot.mediaToken)
            when (actionCount) {
                3 -> style.setShowActionsInCompactView(0, 1, 2)
                2 -> style.setShowActionsInCompactView(0, 1)
                else -> style.setShowActionsInCompactView(0)
            }
            builder.setStyle(style)
        } else {
            formatted.bigText?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
            if (state?.source == PlaybackNotificationSource.SYSTEM_TTS) {
                builder.addAction(Notification.Action.Builder(null, "角色规则", openRoles).build())
                builder.addAction(Notification.Action.Builder(null, "停止", stopIntent).build())
            } else {
                val stopLabel = if (state?.source == PlaybackNotificationSource.APP_PREVIEW) "停止试听" else "停止朗读"
                builder.addAction(Notification.Action.Builder(null, stopLabel, stopIntent).build())
            }
        }

        return builder.build()
    }

    private fun actionBroadcast(requestCode: Int, action: String, sessionId: String?): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            requestCode,
            Intent(action).setPackage(packageName).putExtra(PlaybackSession.EXTRA_SESSION_ID, sessionId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "朗读状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "朗读期间显示当前角色、台词与播控状态。"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = wakeLock ?: power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val lock = wifiLock ?: wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG).also {
            it.setReferenceCounted(false)
            wifiLock = it
        }
        runCatching { lock.acquire() }
    }

    private fun releaseLocks() {
        mainHandler.removeCallbacks(renewal)
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1001
        private const val REQ_OPEN_APP = 0
        private const val REQ_STOP = 1
        private const val REQ_PAUSE = 2
        private const val REQ_PREV = 3
        private const val REQ_NEXT = 4
        private const val REQ_OPEN_ROLES = 5
        private const val WAKE_LOCK_TAG = "NovelTTS:playback"
        private const val WIFI_LOCK_TAG = "NovelTTS:playback-wifi"
        private const val WAKE_LOCK_TIMEOUT_MS = 20 * 60 * 1000L
    }
}
