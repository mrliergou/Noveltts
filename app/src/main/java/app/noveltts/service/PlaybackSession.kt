package app.noveltts.service

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.ElapsedClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal sealed interface PlaybackServiceAction {
    data object None : PlaybackServiceAction
    data object StartService : PlaybackServiceAction
    data object Sync : PlaybackServiceAction
    data class ScheduleStop(val deadlineMs: Long) : PlaybackServiceAction
    data object StopAndReleaseLocks : PlaybackServiceAction
}

internal enum class PlaybackStopReason(val wireName: String) {
    WARM_EXPIRED("warm-expired"),
    EXPLICIT_STOP("explicit-stop"),
    APP_SOURCE("app-source"),
    IMMEDIATE_CLOSE("immediate-close"),
    STARTUP_NO_WARM("startup-no-warm"),
    RECONCILE("reconcile"),
}

internal data class PlaybackLockState(
    val wakeLock: Boolean = false,
    val wifiLock: Boolean = false,
) {
    val summary: String
        get() = when {
            wakeLock && wifiLock -> "wakeLock+wifiLock"
            wakeLock -> "wakeLock"
            wifiLock -> "wifiLock"
            else -> "none"
        }
}

internal data class PlaybackStopRequest(
    val source: PlaybackNotificationSource?,
    val activeCount: Int,
    val reason: PlaybackStopReason,
    val restartPending: Boolean,
    val deadlineMs: Long?,
)

internal sealed interface PlaybackLifecycleTransition {
    val source: PlaybackNotificationSource?
    val activeCount: Int

    data class ServiceStart(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val restartPending: Boolean,
    ) : PlaybackLifecycleTransition

    data class WarmSchedule(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val deadlineMs: Long,
        val remainingMs: Long,
    ) : PlaybackLifecycleTransition

    data class WarmReuse(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val remainingMs: Long,
    ) : PlaybackLifecycleTransition

    data class WarmExpire(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val deadlineMs: Long,
    ) : PlaybackLifecycleTransition

    data class RestartPending(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val deadlineMs: Long?,
    ) : PlaybackLifecycleTransition

    data class StopRequested(
        override val source: PlaybackNotificationSource?,
        override val activeCount: Int,
        val reason: PlaybackStopReason,
        val restartPending: Boolean,
        val deadlineMs: Long?,
    ) : PlaybackLifecycleTransition
}

internal data class PlaybackLifecycleLogEntry(
    val event: String,
    val detail: String,
)

/** 原子持有当前前台服务实例的锁快照提供器；旧实例清理不会覆盖新实例。 */
internal class PlaybackLockStateRegistry {
    private class Registration(
        val owner: Any,
        val provider: () -> PlaybackLockState,
    )

    private val registration = AtomicReference<Registration?>(null)

    fun register(owner: Any, provider: () -> PlaybackLockState) {
        registration.set(Registration(owner, provider))
    }

    fun clear(owner: Any) {
        while (true) {
            val current = registration.get() ?: return
            if (current.owner !== owner) return
            if (registration.compareAndSet(current, null)) return
        }
    }

    fun snapshot(): PlaybackLockState = registration.get()?.provider?.invoke() ?: PlaybackLockState()
}

/** 将生命周期状态迁移转换为低频、脱敏的 key 事件；不参与生命周期决策。 */
internal class PlaybackLifecycleDiagnostics(
    private val lockState: () -> PlaybackLockState = { PlaybackLockState() },
    private val sink: (PlaybackLifecycleLogEntry) -> Unit = { entry ->
        DiagnosticsLog.key(Category.SPEECH, entry.event, entry.detail)
    },
) {
    private val pendingStopRequest = AtomicReference<PlaybackStopRequest?>(null)

    fun record(transition: PlaybackLifecycleTransition) {
        if (transition is PlaybackLifecycleTransition.StopRequested) {
            val locks = lockState()
            pendingStopRequest.set(
                PlaybackStopRequest(
                    source = transition.source,
                    activeCount = transition.activeCount,
                    reason = transition.reason,
                    restartPending = transition.restartPending,
                    deadlineMs = transition.deadlineMs,
                ),
            )
            sink(toLogEntry(transition, locks))
            return
        }
        sink(toLogEntry(transition))
    }

    /** 只有执行层确认真正停止并即将释放锁后才消费停止请求并记录释放事件。 */
    fun confirmStopRelease(locks: PlaybackLockState) {
        val request = pendingStopRequest.getAndSet(null) ?: return
        sink(
            PlaybackLifecycleLogEntry(
                STOP_RELEASE_LOCKS,
                stopDetail(
                    source = request.source,
                    activeCount = request.activeCount,
                    reason = request.reason,
                    restartPending = request.restartPending,
                    deadlineMs = request.deadlineMs,
                    locks = locks,
                ),
            ),
        )
    }

    internal fun toLogEntry(
        transition: PlaybackLifecycleTransition,
        locks: PlaybackLockState? = null,
    ): PlaybackLifecycleLogEntry {
        val fields = mutableListOf(
            "source=${transition.source?.name ?: "UNKNOWN"}",
            "activeCount=${transition.activeCount}",
        )
        val event = when (transition) {
            is PlaybackLifecycleTransition.ServiceStart -> {
                fields.add("restartPending=${transition.restartPending}")
                SERVICE_START
            }
            is PlaybackLifecycleTransition.WarmSchedule -> {
                fields.add("deadline=${transition.deadlineMs}")
                fields.add("remainingMs=${transition.remainingMs}")
                WARM_SCHEDULE
            }
            is PlaybackLifecycleTransition.WarmReuse -> {
                fields.add("remainingMs=${transition.remainingMs}")
                WARM_REUSE
            }
            is PlaybackLifecycleTransition.WarmExpire -> {
                fields.add("deadline=${transition.deadlineMs}")
                fields.add("remainingMs=0")
                WARM_EXPIRE
            }
            is PlaybackLifecycleTransition.RestartPending -> {
                fields.add("restartPending=true")
                fields.add("deadline=${transition.deadlineMs ?: "none"}")
                RESTART_PENDING
            }
            is PlaybackLifecycleTransition.StopRequested -> {
                fields.add("reason=${transition.reason.wireName}")
                fields.add("restartPending=${transition.restartPending}")
                transition.deadlineMs?.let { fields.add("deadline=$it") }
                fields.add("locks=${(locks ?: PlaybackLockState()).summary}")
                STOP_REQUESTED
            }
        }
        return PlaybackLifecycleLogEntry(event, fields.joinToString(" · "))
    }

    private fun stopDetail(
        source: PlaybackNotificationSource?,
        activeCount: Int,
        reason: PlaybackStopReason,
        restartPending: Boolean,
        deadlineMs: Long?,
        locks: PlaybackLockState,
    ): String = buildList {
        add("source=${source?.name ?: "UNKNOWN"}")
        add("activeCount=$activeCount")
        add("reason=${reason.wireName}")
        add("restartPending=$restartPending")
        deadlineMs?.let { add("deadline=$it") }
        add("locks=${locks.summary}")
    }.joinToString(" · ")

    companion object {
        const val SERVICE_START = "playback-service-start"
        const val WARM_SCHEDULE = "playback-warm-schedule"
        const val WARM_REUSE = "playback-warm-reuse"
        const val WARM_EXPIRE = "playback-warm-expire"
        const val RESTART_PENDING = "playback-restart-pending"
        const val STOP_REQUESTED = "playback-stop-requested"
        const val STOP_RELEASE_LOCKS = "playback-stop-release-locks"
    }
}

/**
 * 纯 Kotlin 前台服务生命周期状态机：只负责去重启动、保温窗口与停止决策。
 * 服务连接、通知与锁的副作用由 PlaybackSession 和 PlaybackForegroundService 执行。
 */
internal class PlaybackServiceLifecycle(
    private val warmGraceMs: Long = DEFAULT_WARM_GRACE_MS,
    private val onTransition: (PlaybackLifecycleTransition) -> Unit = {},
) {
    var activeCount: Int = 0
        private set
    var startRequested: Boolean = false
        private set
    var connected: Boolean = false
        private set
    var stopping: Boolean = false
        private set
    var restartPending: Boolean = false
        private set
    var warmDeadlineMs: Long? = null
        private set

    // 仅用于低频诊断去重：每个服务代次只记录首次保温调度和首次复用，避免逐句 lease 刷日志。
    private var lastSource: PlaybackNotificationSource? = null
    private var warmSource: PlaybackNotificationSource? = null
    private var pendingRestartSource: PlaybackNotificationSource? = null
    private var warmScheduleLogged: Boolean = false
    private var warmReuseLogged: Boolean = false

    fun open(
        nowMs: Long,
        source: PlaybackNotificationSource? = null,
    ): PlaybackServiceAction {
        val previousWarmDeadline = warmDeadlineMs
        val previousWarmSource = warmSource
        val wasStopping = stopping
        val warmWasExpired = previousWarmDeadline != null && nowMs >= previousWarmDeadline
        if (warmWasExpired) {
            warmScheduleLogged = false
            warmReuseLogged = false
        }
        activeCount += 1
        lastSource = source ?: lastSource
        warmDeadlineMs = null
        warmSource = null
        if (previousWarmDeadline != null && connected && !wasStopping && !warmReuseLogged) {
            warmReuseLogged = true
            onTransition(
                PlaybackLifecycleTransition.WarmReuse(
                    source = source ?: previousWarmSource ?: lastSource,
                    activeCount = activeCount,
                    remainingMs = (previousWarmDeadline - nowMs).coerceAtLeast(0L),
                ),
            )
        }
        if (wasStopping) {
            stopping = false
            startRequested = true
            restartPending = true
            pendingRestartSource = source ?: lastSource
            resetWarmLogForServiceStart()
            onTransition(
                PlaybackLifecycleTransition.ServiceStart(
                    source = pendingRestartSource ?: lastSource,
                    activeCount = activeCount,
                    restartPending = true,
                ),
            )
            return PlaybackServiceAction.StartService
        }
        if (!connected && !startRequested) {
            startRequested = true
            restartPending = false
            pendingRestartSource = source ?: lastSource
            resetWarmLogForServiceStart()
            onTransition(
                PlaybackLifecycleTransition.ServiceStart(
                    source = pendingRestartSource ?: lastSource,
                    activeCount = activeCount,
                    restartPending = false,
                ),
            )
            return PlaybackServiceAction.StartService
        }
        return if (connected) PlaybackServiceAction.Sync else PlaybackServiceAction.None
    }

    fun close(
        keepWarm: Boolean,
        nowMs: Long,
        source: PlaybackNotificationSource? = null,
        stopReason: PlaybackStopReason? = null,
    ): PlaybackServiceAction {
        if (source != null) lastSource = source
        if (activeCount > 0) activeCount -= 1
        if (activeCount > 0) {
            return if (connected && !stopping) PlaybackServiceAction.Sync else PlaybackServiceAction.None
        }
        if (keepWarm && !stopping && (connected || startRequested)) {
            val deadline = nowMs + warmGraceMs
            warmDeadlineMs = deadline
            warmSource = source ?: lastSource
            if (!warmScheduleLogged) {
                warmScheduleLogged = true
                onTransition(
                    PlaybackLifecycleTransition.WarmSchedule(
                        source = warmSource,
                        activeCount = activeCount,
                        deadlineMs = deadline,
                        remainingMs = warmGraceMs,
                    ),
                )
            }
            return PlaybackServiceAction.ScheduleStop(deadline)
        }
        warmDeadlineMs = null
        warmSource = null
        if (connected && !stopping) {
            val reason = stopReason ?: if (
                source == PlaybackNotificationSource.APP_READING ||
                source == PlaybackNotificationSource.APP_PREVIEW
            ) {
                PlaybackStopReason.APP_SOURCE
            } else {
                PlaybackStopReason.IMMEDIATE_CLOSE
            }
            transitionToStop(
                reason = reason,
                source = source ?: lastSource,
                deadlineMs = null,
            )
            return PlaybackServiceAction.StopAndReleaseLocks
        }
        return PlaybackServiceAction.None
    }

    fun serviceStarted(nowMs: Long): PlaybackServiceAction {
        connected = true
        startRequested = false
        restartPending = false
        stopping = false
        pendingRestartSource = null
        return reconcileInternal(nowMs, idleReason = PlaybackStopReason.STARTUP_NO_WARM)
    }

    fun reconcile(nowMs: Long): PlaybackServiceAction =
        reconcileInternal(nowMs, idleReason = PlaybackStopReason.RECONCILE)

    private fun reconcileInternal(nowMs: Long, idleReason: PlaybackStopReason): PlaybackServiceAction {
        if (activeCount > 0) return PlaybackServiceAction.Sync
        val deadline = warmDeadlineMs
        if (deadline != null) {
            if (nowMs < deadline) return PlaybackServiceAction.ScheduleStop(deadline)
            val source = warmSource ?: lastSource
            warmDeadlineMs = null
            warmSource = null
            onTransition(
                PlaybackLifecycleTransition.WarmExpire(
                    source = source,
                    activeCount = activeCount,
                    deadlineMs = deadline,
                ),
            )
            if (connected) {
                transitionToStop(PlaybackStopReason.WARM_EXPIRED, source, deadline)
                return PlaybackServiceAction.StopAndReleaseLocks
            }
            return PlaybackServiceAction.None
        }
        if (connected) {
            transitionToStop(idleReason, lastSource, deadlineMs = null)
            return PlaybackServiceAction.StopAndReleaseLocks
        }
        return PlaybackServiceAction.None
    }

    fun warmExpired(nowMs: Long): PlaybackServiceAction {
        if (activeCount > 0) return PlaybackServiceAction.Sync
        val deadline = warmDeadlineMs ?: return reconcile(nowMs)
        if (nowMs < deadline) return PlaybackServiceAction.ScheduleStop(deadline)
        val source = warmSource ?: lastSource
        warmDeadlineMs = null
        warmSource = null
        onTransition(
            PlaybackLifecycleTransition.WarmExpire(
                source = source,
                activeCount = activeCount,
                deadlineMs = deadline,
            ),
        )
        if (connected) {
            transitionToStop(PlaybackStopReason.WARM_EXPIRED, source, deadline)
            return PlaybackServiceAction.StopAndReleaseLocks
        }
        return PlaybackServiceAction.None
    }

    fun requestImmediateStop(): PlaybackServiceAction {
        val previousDeadline = warmDeadlineMs
        val source = warmSource ?: lastSource
        warmDeadlineMs = null
        warmSource = null
        if (!connected) return PlaybackServiceAction.None
        transitionToStop(PlaybackStopReason.EXPLICIT_STOP, source, previousDeadline)
        return PlaybackServiceAction.StopAndReleaseLocks
    }

    fun startFailed() {
        startRequested = false
        restartPending = false
        pendingRestartSource = null
        if (connected) stopping = true
    }

    fun hasValidWarmDeadline(nowMs: Long): Boolean =
        warmDeadlineMs?.let { nowMs < it } == true

    fun serviceDestroyed() {
        val hadConnected = connected
        connected = false
        stopping = false
        if (restartPending) {
            if (hadConnected) {
                onTransition(
                    PlaybackLifecycleTransition.RestartPending(
                        source = pendingRestartSource ?: lastSource,
                        activeCount = activeCount,
                        deadlineMs = warmDeadlineMs,
                    ),
                )
            }
            return
        }
        startRequested = false
        warmDeadlineMs = null
        warmSource = null
        pendingRestartSource = null
        lastSource = null
        warmScheduleLogged = false
        warmReuseLogged = false
    }

    private fun transitionToStop(
        reason: PlaybackStopReason,
        source: PlaybackNotificationSource?,
        deadlineMs: Long?,
    ) {
        if (stopping) return
        stopping = true
        onTransition(
            PlaybackLifecycleTransition.StopRequested(
                source = source ?: lastSource,
                activeCount = activeCount,
                reason = reason,
                restartPending = restartPending,
                deadlineMs = deadlineMs,
            ),
        )
    }

    private fun resetWarmLogForServiceStart() {
        warmScheduleLogged = false
        warmReuseLogged = false
    }

    companion object {
        const val DEFAULT_WARM_GRACE_MS = 30_000L

        fun keepsWarm(source: PlaybackNotificationSource?): Boolean =
            source == PlaybackNotificationSource.SYSTEM_TTS
    }
}

/** 保温通知快照的纯 Kotlin 持有器，供 currentSnapshot/stop(id) 在服务重启间隙继续工作。 */
internal class PlaybackWarmSnapshotStore<T : Any> {
    private var snapshot: T? = null

    fun retain(value: T) {
        snapshot = value
    }

    fun clear() {
        snapshot = null
    }

    fun currentSnapshot(active: T?): T? = active ?: snapshot

    fun takeWarmSnapshot(id: String?, idOf: (T) -> String): T? {
        val target = snapshot?.takeIf { id == null || idOf(it) == id } ?: return null
        snapshot = null
        return target
    }

    fun onServiceDestroyed(lifecycle: PlaybackServiceLifecycle, nowMs: Long) {
        lifecycle.serviceDestroyed()
        if (!lifecycle.restartPending && !lifecycle.hasValidWarmDeadline(nowMs)) snapshot = null
    }
}

/** Each owner holds one idempotent lease; stop and media controls never target an unrelated request. */
object PlaybackSession {
    const val ACTION_STOP_SYNTHESIS = "app.noveltts.action.STOP_SYNTHESIS"
    const val ACTION_TOGGLE_PAUSE = "app.noveltts.action.TOGGLE_PAUSE"
    const val ACTION_PREV_SEGMENT = "app.noveltts.action.PREV_SEGMENT"
    const val ACTION_NEXT_SEGMENT = "app.noveltts.action.NEXT_SEGMENT"
    const val EXTRA_SESSION_ID = "sessionId"

    data class Controls(
        val onStop: () -> Unit,
        val onPause: (() -> Unit)? = null,
        val onResume: (() -> Unit)? = null,
        val onPrevious: (() -> Unit)? = null,
        val onNext: (() -> Unit)? = null,
    )

    data class ActiveSnapshot(
        val sessionId: String,
        val notification: PlaybackNotificationState?,
        val mediaToken: MediaSession.Token?,
        val supportsPause: Boolean,
        val supportsSkip: Boolean,
    )

    interface Lease : AutoCloseable {
        fun update(state: PlaybackNotificationState, immediate: Boolean = false)
        fun close(immediate: Boolean)
        override fun close() = close(immediate = false)
    }

    private data class Session(
        val network: Boolean,
        val controls: Controls,
        val mediaToken: MediaSession.Token?,
        var notification: PlaybackNotificationState?,
        var immediateStop: Boolean = false,
    )

    private val sessions = linkedMapOf<String, Session>()

    private val lockStateRegistry = PlaybackLockStateRegistry()
    private val lifecycleDiagnostics = PlaybackLifecycleDiagnostics(
        lockState = lockStateRegistry::snapshot,
    )
    private val lifecycle = PlaybackServiceLifecycle(onTransition = lifecycleDiagnostics::record)
    private val warmSnapshots = PlaybackWarmSnapshotStore<ActiveSnapshot>()

    @Volatile
    private var updateListener: ((immediate: Boolean) -> Unit)? = null

    @Volatile
    private var serviceListener: (() -> Unit)? = null

    fun open(
        context: Context,
        requiresNetwork: Boolean,
        onStop: () -> Unit,
    ): Lease = open(
        context = context,
        requiresNetwork = requiresNetwork,
        controls = Controls(onStop = onStop),
        mediaToken = null,
        initialNotification = null,
    )

    fun open(
        context: Context,
        requiresNetwork: Boolean,
        controls: Controls,
        mediaToken: MediaSession.Token? = null,
        initialNotification: PlaybackNotificationState? = null,
    ): Lease {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val action = synchronized(this) {
            sessions[id] = Session(requiresNetwork, controls, mediaToken, initialNotification)
            warmSnapshots.clear()
            lifecycle.open(
                nowMs = ElapsedClock.millis(),
                source = initialNotification?.source,
            )
        }
        applyAction(app, action)
        if (action == PlaybackServiceAction.Sync) updateListener?.invoke(true)
        val closed = AtomicBoolean(false)
        return object : Lease {
            override fun update(state: PlaybackNotificationState, immediate: Boolean) {
                if (closed.get()) return
                val notify = synchronized(this@PlaybackSession) {
                    val existing = sessions[id] ?: return@synchronized false
                    existing.notification = state
                    sessions.keys.lastOrNull() == id
                }
                if (notify) updateListener?.invoke(immediate)
            }

            override fun close() = close(immediate = false)

            override fun close(immediate: Boolean) {
                if (!closed.compareAndSet(false, true)) return
                val action = synchronized(this@PlaybackSession) {
                    val session = sessions.remove(id) ?: return@synchronized PlaybackServiceAction.None
                    val keepWarm = !immediate && !session.immediateStop &&
                        PlaybackServiceLifecycle.keepsWarm(session.notification?.source)
                    val candidate = if (keepWarm) snapshotOf(id, session) else null
                    val stopReason = if (!keepWarm && session.immediateStop) {
                        PlaybackStopReason.EXPLICIT_STOP
                    } else {
                        null
                    }
                    val next = lifecycle.close(
                        keepWarm = keepWarm,
                        nowMs = ElapsedClock.millis(),
                        source = session.notification?.source,
                        stopReason = stopReason,
                    )
                    if (next is PlaybackServiceAction.ScheduleStop && candidate != null) {
                        warmSnapshots.retain(candidate)
                    } else if (sessions.isEmpty()) {
                        warmSnapshots.clear()
                    }
                    next
                }
                applyAction(app, action)
                if (action == PlaybackServiceAction.Sync) updateListener?.invoke(true)
            }
        }
    }

    internal fun setUpdateListener(callback: ((immediate: Boolean) -> Unit)?) {
        updateListener = callback
    }

    internal fun setServiceListener(callback: (() -> Unit)?) {
        serviceListener = callback
    }

    internal fun setLockStateProvider(owner: Any, provider: () -> PlaybackLockState) {
        lockStateRegistry.register(owner, provider)
    }

    internal fun clearLockStateProvider(owner: Any) {
        lockStateRegistry.clear(owner)
    }

    internal fun confirmStopRelease(locks: PlaybackLockState) {
        lifecycleDiagnostics.confirmStopRelease(locks)
    }

    @Synchronized fun activeCount(): Int = sessions.size
    @Synchronized fun currentId(): String? = sessions.keys.lastOrNull()
    @Synchronized fun requiresNetwork(): Boolean = sessions.values.any { it.network }
    @Synchronized internal fun isWarmGraceActive(): Boolean = lifecycle.warmDeadlineMs != null

    @Synchronized
    internal fun currentSnapshot(): ActiveSnapshot? {
        val id = sessions.keys.lastOrNull() ?: return warmSnapshots.currentSnapshot(active = null)
        val session = sessions[id] ?: return null
        return snapshotOf(id, session)
    }

    internal fun onServiceStarted(nowMs: Long): PlaybackServiceAction = synchronized(this) {
        val action = lifecycle.serviceStarted(nowMs)
        if (action == PlaybackServiceAction.StopAndReleaseLocks) warmSnapshots.clear()
        action
    }

    internal fun reconcileService(nowMs: Long): PlaybackServiceAction = synchronized(this) {
        val action = lifecycle.reconcile(nowMs)
        if (action == PlaybackServiceAction.StopAndReleaseLocks) warmSnapshots.clear()
        action
    }

    internal fun onWarmStopDue(nowMs: Long): PlaybackServiceAction = synchronized(this) {
        val action = lifecycle.warmExpired(nowMs)
        if (action == PlaybackServiceAction.StopAndReleaseLocks) warmSnapshots.clear()
        action
    }

    @Synchronized
    internal fun onServiceDestroyed() {
        warmSnapshots.onServiceDestroyed(lifecycle, ElapsedClock.millis())
    }

    fun stop(id: String?) {
        var warmStop = false
        val action = synchronized(this) {
            val session = sessions[id]
            if (session != null) {
                session.immediateStop = true
                session.controls.onStop
            } else {
                val warm = if (sessions.isEmpty()) {
                    warmSnapshots.takeWarmSnapshot(id) { it.sessionId }
                } else {
                    null
                }
                if (warm != null) {
                    warmStop = lifecycle.requestImmediateStop() == PlaybackServiceAction.StopAndReleaseLocks
                }
                null
            }
        }
        action?.invoke()
        if (warmStop) serviceListener?.invoke()
    }

    fun togglePause(id: String?) {
        val action = synchronized(this) {
            val session = sessions[id] ?: return@synchronized null
            if (session.notification?.isPaused == true) session.controls.onResume else session.controls.onPause
        }
        action?.invoke()
    }

    fun previous(id: String?) {
        val action = synchronized(this) { sessions[id]?.controls?.onPrevious }
        action?.invoke()
    }

    fun next(id: String?) {
        val action = synchronized(this) { sessions[id]?.controls?.onNext }
        action?.invoke()
    }

    private fun snapshotOf(id: String, session: Session): ActiveSnapshot = ActiveSnapshot(
        sessionId = id,
        notification = session.notification,
        mediaToken = session.mediaToken,
        supportsPause = session.controls.onPause != null || session.controls.onResume != null,
        supportsSkip = session.controls.onPrevious != null || session.controls.onNext != null,
    )

    private fun applyAction(app: Context, action: PlaybackServiceAction) {
        when (action) {
            PlaybackServiceAction.StartService -> startService(app)
            PlaybackServiceAction.Sync -> serviceListener?.invoke()
            is PlaybackServiceAction.ScheduleStop -> serviceListener?.invoke()
            PlaybackServiceAction.StopAndReleaseLocks -> serviceListener?.invoke()
            PlaybackServiceAction.None -> Unit
        }
    }

    private fun startService(app: Context) {
        runCatching { app.startForegroundService(Intent(app, PlaybackForegroundService::class.java)) }
            .onFailure {
                synchronized(this) { lifecycle.startFailed() }
                DiagnosticsLog.warn(Category.SPEECH, "无法启动后台朗读服务", it.message)
            }
    }
}
