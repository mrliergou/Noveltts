package app.noveltts.service

import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.LogVerbosity
import java.util.UUID

internal data class FreezeGuardSnapshot(
    val active: Boolean,
    val lastActivityMs: Long?,
    val idleTimeoutMs: Long,
)

internal data class FreezeGuardTimerObservation(
    val sequence: Long,
    val elapsedMs: Long,
    val uptimeMs: Long,
    val delayMs: Long,
) {
    val dueElapsedMs: Long get() = elapsedMs + delayMs
    val dueUptimeMs: Long get() = uptimeMs + delayMs
}

/** Only observes the existing timer; none of these values control scheduling or audio. */
internal class FreezeGuardDiagnostics(
    private val elapsedMillis: () -> Long,
    private val uptimeMillis: () -> Long,
    private val verbose: () -> Boolean = { DiagnosticsLog.verbosity() == LogVerbosity.VERBOSE },
    private val write: (String, String) -> Unit = { event, detail -> DiagnosticsLog.key(Category.ENGINE, event, detail) },
) {
    private val instanceId = UUID.randomUUID().toString().take(8)
    // Timer observations are confined to the service main thread.
    private var sequence = 0L
    private var pending: FreezeGuardTimerObservation? = null
    // Activity observations are serialized by ForwardFreezeGuard's existing lock.
    private var lastRenewalLogMs: Long? = null

    fun scheduling(delayMs: Long): FreezeGuardTimerObservation =
        FreezeGuardTimerObservation(++sequence, elapsedMillis(), uptimeMillis(), delayMs).also { pending = it }

    fun scheduled(timer: FreezeGuardTimerObservation, accepted: Boolean, state: FreezeGuardSnapshot) {
        event("forward-guard-scheduled", state,
            "seq=${timer.sequence} accepted=$accepted delay=${timer.delayMs} dueE=${timer.dueElapsedMs} dueU=${timer.dueUptimeMs}")
    }

    fun executed(state: FreezeGuardSnapshot) {
        val timer = pending
        pending = null
        val elapsed = elapsedMillis()
        val uptime = uptimeMillis()
        val timing = if (timer == null) "seq=none" else {
            "seq=${timer.sequence} lateE=${elapsed - timer.dueElapsedMs} lateU=${uptime - timer.dueUptimeMs}" +
                " sleepDelta=${(elapsed - timer.elapsedMs) - (uptime - timer.uptimeMs)}"
        }
        emit("forward-guard-timeout", state, timing, elapsed, uptime)
    }

    fun cancelled(state: FreezeGuardSnapshot) {
        val timer = pending ?: return
        pending = null
        event("forward-guard-cancelled", state, "seq=${timer.sequence}")
    }

    fun screenOn(state: FreezeGuardSnapshot, scheduled: Boolean, destroyed: Boolean) {
        val timer = pending
        event("forward-guard-screen-on", state,
            "scheduled=$scheduled destroyed=$destroyed seq=${timer?.sequence} dueE=${timer?.dueElapsedMs} dueU=${timer?.dueUptimeMs}")
    }

    fun activity(state: FreezeGuardSnapshot) {
        if (!verbose()) return
        val now = elapsedMillis()
        val previous = lastRenewalLogMs
        if (previous != null && now - previous < 60_000L) return
        lastRenewalLogMs = now
        emit("forward-guard-renewed", state, "", now, uptimeMillis())
    }

    fun event(event: String, state: FreezeGuardSnapshot, extra: String = "") {
        if (!verbose()) return
        emit(event, state, extra, elapsedMillis(), uptimeMillis())
    }

    private fun emit(event: String, state: FreezeGuardSnapshot, extra: String, elapsed: Long, uptime: Long) {
        if (!verbose()) return
        val due = state.lastActivityMs?.plus(state.idleTimeoutMs)
        write(event, "service=$instanceId thread=${Thread.currentThread().name.takeLast(24)} e=$elapsed u=$uptime $extra" +
            " active=${state.active} last=${state.lastActivityMs} deadline=$due")
    }
}
