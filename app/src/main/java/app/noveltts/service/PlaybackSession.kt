package app.noveltts.service

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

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
    }

    private data class Session(
        val network: Boolean,
        val controls: Controls,
        val mediaToken: MediaSession.Token?,
        var notification: PlaybackNotificationState?,
    )

    private val sessions = linkedMapOf<String, Session>()

    @Volatile
    private var listener: ((immediate: Boolean) -> Unit)? = null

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

    @Synchronized
    fun open(
        context: Context,
        requiresNetwork: Boolean,
        controls: Controls,
        mediaToken: MediaSession.Token? = null,
        initialNotification: PlaybackNotificationState? = null,
    ): Lease {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        sessions[id] = Session(requiresNetwork, controls, mediaToken, initialNotification)
        startOrSyncService(app)
        val closed = AtomicBoolean(false)
        return object : Lease {
            override fun update(state: PlaybackNotificationState, immediate: Boolean) {
                if (closed.get()) return
                val notify = synchronized(this@PlaybackSession) {
                    val existing = sessions[id] ?: return@synchronized false
                    existing.notification = state
                    sessions.keys.lastOrNull() == id
                }
                if (notify) listener?.invoke(immediate)
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    synchronized(this@PlaybackSession) {
                        sessions.remove(id)
                        startOrSyncService(app)
                    }
                }
            }
        }
    }

    internal fun setUpdateListener(callback: ((immediate: Boolean) -> Unit)?) {
        listener = callback
    }

    @Synchronized fun activeCount(): Int = sessions.size
    @Synchronized fun currentId(): String? = sessions.keys.lastOrNull()
    @Synchronized fun requiresNetwork(): Boolean = sessions.values.any { it.network }

    @Synchronized
    internal fun currentSnapshot(): ActiveSnapshot? {
        val id = sessions.keys.lastOrNull() ?: return null
        val session = sessions[id] ?: return null
        return ActiveSnapshot(
            sessionId = id,
            notification = session.notification,
            mediaToken = session.mediaToken,
            supportsPause = session.controls.onPause != null || session.controls.onResume != null,
            supportsSkip = session.controls.onPrevious != null || session.controls.onNext != null,
        )
    }

    fun stop(id: String?) {
        val action = synchronized(this) { sessions[id]?.controls?.onStop }
        action?.invoke()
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

    private fun startOrSyncService(app: Context) {
        // Even a very short cached request must let the service promote itself before stopping.
        // Stopping from this caller can race the pending onCreate/onStartCommand delivery.
        runCatching { app.startForegroundService(Intent(app, PlaybackForegroundService::class.java)) }
            .onFailure { DiagnosticsLog.warn(Category.SPEECH, "无法启动后台朗读服务", it.message) }
    }
}
