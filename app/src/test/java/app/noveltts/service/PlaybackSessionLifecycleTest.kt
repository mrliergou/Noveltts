package app.noveltts.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionLifecycleTest {

    @Test
    fun firstSystemLeaseStartsServiceOnceAndWarmCloseSchedulesStop() {
        val lifecycle = PlaybackServiceLifecycle()
        assertEquals(30_000L, PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS)
        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 1_000L))
        assertEquals(PlaybackServiceAction.None, lifecycle.open(nowMs = 1_010L))
        assertEquals(PlaybackServiceAction.Sync, lifecycle.serviceStarted(nowMs = 1_020L))

        assertEquals(PlaybackServiceAction.Sync, lifecycle.close(keepWarm = true, nowMs = 1_030L))
        assertEquals(
            PlaybackServiceAction.ScheduleStop(deadlineMs = 1_030L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS),
            lifecycle.close(keepWarm = true, nowMs = 1_030L),
        )
        assertFalse(lifecycle.startRequested)
        assertTrue(lifecycle.connected)
    }

    @Test
    fun leasesWithinWarmWindowReuseServiceAndCancelPendingStop() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        val firstDeadline = 100L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(PlaybackServiceAction.ScheduleStop(firstDeadline), lifecycle.close(keepWarm = true, nowMs = 100L))

        val reopen = lifecycle.open(nowMs = 10_000L)
        assertEquals(PlaybackServiceAction.Sync, reopen)
        assertNull(lifecycle.warmDeadlineMs)
        assertEquals(PlaybackServiceAction.Sync, lifecycle.reconcile(nowMs = 10_100L))

        val secondDeadline = 20_000L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(
            PlaybackServiceAction.ScheduleStop(secondDeadline),
            lifecycle.close(keepWarm = true, nowMs = 20_000L),
        )
        assertEquals(secondDeadline, lifecycle.warmDeadlineMs)
    }

    @Test
    fun warmWindowExpiryStopsAndReleasesLocksAtDeadline() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        val deadline = 100L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.close(keepWarm = true, nowMs = 100L))

        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.warmExpired(nowMs = deadline - 1L))
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.warmExpired(nowMs = deadline))
        assertNull(lifecycle.warmDeadlineMs)
        assertTrue(lifecycle.stopping)

        lifecycle.serviceDestroyed()
        assertFalse(lifecycle.connected)
        assertEquals(PlaybackServiceAction.None, lifecycle.reconcile(nowMs = deadline + 1L))
    }

    @Test
    fun onlySystemTtsSourceKeepsPlaybackWarm() {
        assertTrue(PlaybackServiceLifecycle.keepsWarm(PlaybackNotificationSource.SYSTEM_TTS))
        assertFalse(PlaybackServiceLifecycle.keepsWarm(PlaybackNotificationSource.APP_READING))
        assertFalse(PlaybackServiceLifecycle.keepsWarm(PlaybackNotificationSource.APP_PREVIEW))
        assertFalse(PlaybackServiceLifecycle.keepsWarm(null))
    }

    @Test
    fun nonSystemLeaseStopsImmediatelyWithoutWarmWindow() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)

        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.close(keepWarm = false, nowMs = 20L))
        assertNull(lifecycle.warmDeadlineMs)
        assertTrue(lifecycle.stopping)
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.reconcile(nowMs = 30L))
    }

    @Test
    fun shortSystemRequestBeforeServiceConnectionStillPromotesThenSchedulesWarmStop() {
        val lifecycle = PlaybackServiceLifecycle()
        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 0L))
        val deadline = PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.close(keepWarm = true, nowMs = 0L))
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.serviceStarted(nowMs = 10L))
        assertTrue(lifecycle.connected)
        assertFalse(lifecycle.startRequested)
    }

    @Test
    fun shortNonSystemRequestDoesNotRestartServiceAndStopsAfterPromotion() {
        val lifecycle = PlaybackServiceLifecycle()
        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 0L))
        assertEquals(PlaybackServiceAction.None, lifecycle.close(keepWarm = false, nowMs = 0L))
        assertTrue(lifecycle.startRequested)
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.serviceStarted(nowMs = 10L))
    }

    @Test
    fun oldServiceDestroyPreservesPendingRestartWarmDeadlineAndSnapshot() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.close(keepWarm = false, nowMs = 20L))

        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 30L))
        assertTrue(lifecycle.restartPending)
        val deadline = 40L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.close(keepWarm = true, nowMs = 40L))

        val snapshot = activeSnapshot("warm-session")
        val snapshots = PlaybackWarmSnapshotStore<PlaybackSession.ActiveSnapshot>()
        snapshots.retain(snapshot)

        snapshots.onServiceDestroyed(lifecycle, nowMs = 50L)

        assertTrue(lifecycle.restartPending)
        assertEquals(deadline, lifecycle.warmDeadlineMs)
        // 对应 PlaybackSession.currentSnapshot() 在无活动 lease 时回退 warmSnapshot。
        assertEquals(snapshot, snapshots.currentSnapshot(active = null))
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.serviceStarted(nowMs = 50L))
        // 对应 PlaybackSession.stop(id) 消费同一 warmSnapshot。
        assertEquals(snapshot, snapshots.takeWarmSnapshot("warm-session") { it.sessionId })
        assertNull(snapshots.currentSnapshot(active = null))
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.requestImmediateStop())
        assertFalse(lifecycle.restartPending)
    }

    @Test
    fun serviceDestroyedWithoutPendingRestartClearsWarmDeadlineAndSnapshot() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        val deadline = 100L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(PlaybackServiceAction.ScheduleStop(deadline), lifecycle.close(keepWarm = true, nowMs = 100L))

        val snapshots = PlaybackWarmSnapshotStore<PlaybackSession.ActiveSnapshot>()
        snapshots.retain(activeSnapshot("warm-session"))

        snapshots.onServiceDestroyed(lifecycle, nowMs = 200L)

        assertFalse(lifecycle.restartPending)
        assertNull(lifecycle.warmDeadlineMs)
        assertNull(snapshots.currentSnapshot(active = null))
    }

    @Test
    fun newLeaseDuringStopTransitionRequestsOneRestart() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.close(keepWarm = false, nowMs = 20L))

        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 30L))
        assertTrue(lifecycle.restartPending)
        assertEquals(PlaybackServiceAction.Sync, lifecycle.serviceStarted(nowMs = 40L))
        assertFalse(lifecycle.restartPending)
        assertFalse(lifecycle.stopping)
    }

    @Test
    fun failedStartClearsPendingRequestSoNextLeaseCanRetry() {
        val lifecycle = PlaybackServiceLifecycle()
        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 0L))
        lifecycle.startFailed()
        assertFalse(lifecycle.startRequested)
        assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 10L))
    }

    @Test
    fun explicitStopDuringWarmWindowRequestsImmediateStop() {
        val lifecycle = PlaybackServiceLifecycle()
        lifecycle.open(nowMs = 0L)
        lifecycle.serviceStarted(nowMs = 10L)
        lifecycle.close(keepWarm = true, nowMs = 20L)

        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.requestImmediateStop())
        assertNull(lifecycle.warmDeadlineMs)
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.reconcile(nowMs = 30L))
    }

    @Test
    fun continuousSystemTtsLogsWarmLifecycleOnceUntilExpiry() {
        val locks = PlaybackLockState(wakeLock = true)
        val entries = mutableListOf<PlaybackLifecycleLogEntry>()
        val diagnostics = PlaybackLifecycleDiagnostics({ locks }) { entries += it }
        val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)

        assertEquals(
            PlaybackServiceAction.StartService,
            lifecycle.open(nowMs = 0L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        assertEquals(PlaybackServiceAction.Sync, lifecycle.serviceStarted(nowMs = 10L))
        assertEquals(
            PlaybackServiceAction.ScheduleStop(deadlineMs = 30_020L),
            lifecycle.close(
                keepWarm = true,
                nowMs = 20L,
                source = PlaybackNotificationSource.SYSTEM_TTS,
            ),
        )

        repeat(3) { index ->
            val openedAt = 1_000L + index * 1_000L
            assertEquals(
                PlaybackServiceAction.Sync,
                lifecycle.open(nowMs = openedAt, source = PlaybackNotificationSource.SYSTEM_TTS),
            )
            assertEquals(
                PlaybackServiceAction.ScheduleStop(
                    deadlineMs = openedAt + 10L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS,
                ),
                lifecycle.close(
                    keepWarm = true,
                    nowMs = openedAt + 10L,
                    source = PlaybackNotificationSource.SYSTEM_TTS,
                ),
            )
        }

        val finalDeadline = 3_010L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(
            PlaybackServiceAction.StopAndReleaseLocks,
            lifecycle.warmExpired(nowMs = finalDeadline),
        )
        assertEquals(
            PlaybackServiceAction.StopAndReleaseLocks,
            lifecycle.reconcile(nowMs = finalDeadline + 1L),
        )

        assertEquals(
            listOf(
                PlaybackLifecycleDiagnostics.SERVICE_START,
                PlaybackLifecycleDiagnostics.WARM_SCHEDULE,
                PlaybackLifecycleDiagnostics.WARM_REUSE,
                PlaybackLifecycleDiagnostics.WARM_EXPIRE,
                PlaybackLifecycleDiagnostics.STOP_REQUESTED,
            ),
            entries.map { it.event },
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=1 · restartPending=false",
            entries[0].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · deadline=30020 · remainingMs=30000",
            entries[1].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=1 · remainingMs=29020",
            entries[2].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · deadline=33010 · remainingMs=0",
            entries[3].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=warm-expired · restartPending=false · deadline=33010 · locks=wakeLock",
            entries[4].detail,
        )

        diagnostics.confirmStopRelease(PlaybackLockState(wakeLock = true))
        assertEquals(6, entries.size)
        assertEquals(PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS, entries.last().event)
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=warm-expired · restartPending=false · deadline=33010 · locks=wakeLock",
            entries.last().detail,
        )
        diagnostics.confirmStopRelease(PlaybackLockState(wakeLock = true))
        assertEquals(6, entries.size)
    }

    @Test
    fun explicitStopDuringWarmWindowLogsRequestedAndOnlyConfirmedReleaseOnce() {
        val requestLocks = PlaybackLockState(wakeLock = true, wifiLock = true)
        val entries = mutableListOf<PlaybackLifecycleLogEntry>()
        val diagnostics = PlaybackLifecycleDiagnostics({ requestLocks }) { entries += it }
        val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)

        lifecycle.open(nowMs = 0L, source = PlaybackNotificationSource.SYSTEM_TTS)
        lifecycle.serviceStarted(nowMs = 10L)
        assertEquals(
            PlaybackServiceAction.ScheduleStop(deadlineMs = 30_020L),
            lifecycle.close(
                keepWarm = true,
                nowMs = 20L,
                source = PlaybackNotificationSource.SYSTEM_TTS,
            ),
        )

        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.requestImmediateStop())
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.reconcile(nowMs = 30L))
        assertEquals(1, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_REQUESTED })
        assertEquals(0, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })
        assertEquals(0, entries.count { it.event == PlaybackLifecycleDiagnostics.WARM_EXPIRE })
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=explicit-stop · restartPending=false · deadline=30020 · locks=wakeLock+wifiLock",
            entries.single { it.event == PlaybackLifecycleDiagnostics.STOP_REQUESTED }.detail,
        )

        diagnostics.confirmStopRelease(PlaybackLockState(wakeLock = true))
        assertEquals(1, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=explicit-stop · restartPending=false · deadline=30020 · locks=wakeLock",
            entries.single { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS }.detail,
        )
        diagnostics.confirmStopRelease(PlaybackLockState(wifiLock = true))
        assertEquals(1, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=explicit-stop · restartPending=false · deadline=30020 · locks=wakeLock",
            entries.single { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS }.detail,
        )
    }

    @Test
    fun canceledStopBeforeServiceExecutionDoesNotLogReleaseLocks() {
        val locks = PlaybackLockState(wakeLock = true, wifiLock = true)
        val entries = mutableListOf<PlaybackLifecycleLogEntry>()
        val diagnostics = PlaybackLifecycleDiagnostics({ locks }) { entries += it }
        val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)

        lifecycle.open(nowMs = 0L, source = PlaybackNotificationSource.SYSTEM_TTS)
        lifecycle.serviceStarted(nowMs = 10L)
        assertEquals(
            PlaybackServiceAction.StopAndReleaseLocks,
            lifecycle.close(keepWarm = false, nowMs = 20L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        assertEquals(1, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_REQUESTED })
        assertEquals(0, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })

        assertEquals(
            PlaybackServiceAction.StartService,
            lifecycle.open(nowMs = 30L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        assertTrue(lifecycle.restartPending)
        assertEquals(0, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })

        assertEquals(PlaybackServiceAction.Sync, lifecycle.serviceStarted(nowMs = 40L))
        assertEquals(
            PlaybackServiceAction.StopAndReleaseLocks,
            lifecycle.close(keepWarm = false, nowMs = 50L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        assertEquals(2, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_REQUESTED })
        assertEquals(0, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })

        diagnostics.confirmStopRelease(locks)
        assertEquals(1, entries.count { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS })
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · reason=immediate-close · restartPending=false · locks=wakeLock+wifiLock",
            entries.single { it.event == PlaybackLifecycleDiagnostics.STOP_RELEASE_LOCKS }.detail,
        )
    }

    @Test
    fun appSourcesStopImmediatelyAndLogSourceReasonWithoutWarmEvents() {
        for (source in listOf(PlaybackNotificationSource.APP_READING, PlaybackNotificationSource.APP_PREVIEW)) {
            val entries = mutableListOf<PlaybackLifecycleLogEntry>()
            val diagnostics = PlaybackLifecycleDiagnostics(
                lockState = { PlaybackLockState() },
                sink = { entries += it },
            )
            val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)

            assertEquals(PlaybackServiceAction.StartService, lifecycle.open(nowMs = 0L, source = source))
            assertEquals(PlaybackServiceAction.Sync, lifecycle.serviceStarted(nowMs = 10L))
            assertEquals(
                PlaybackServiceAction.StopAndReleaseLocks,
                lifecycle.close(keepWarm = false, nowMs = 20L, source = source),
            )
            assertEquals(
                listOf(
                    PlaybackLifecycleDiagnostics.SERVICE_START,
                    PlaybackLifecycleDiagnostics.STOP_REQUESTED,
                ),
                entries.map { it.event },
            )
            assertEquals(
                "source=${source.name} · activeCount=0 · reason=app-source · restartPending=false · locks=none",
                entries.last().detail,
            )
        }
    }

    @Test
    fun shortAppRequestLogsStartupNoWarmStopAfterPromotion() {
        val entries = mutableListOf<PlaybackLifecycleLogEntry>()
        val diagnostics = PlaybackLifecycleDiagnostics(
            lockState = { PlaybackLockState() },
            sink = { entries += it },
        )
        val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)

        assertEquals(
            PlaybackServiceAction.StartService,
            lifecycle.open(nowMs = 0L, source = PlaybackNotificationSource.APP_PREVIEW),
        )
        assertEquals(
            PlaybackServiceAction.None,
            lifecycle.close(keepWarm = false, nowMs = 0L, source = PlaybackNotificationSource.APP_PREVIEW),
        )
        assertEquals(PlaybackServiceAction.StopAndReleaseLocks, lifecycle.serviceStarted(nowMs = 10L))

        assertEquals(
            listOf(
                PlaybackLifecycleDiagnostics.SERVICE_START,
                PlaybackLifecycleDiagnostics.STOP_REQUESTED,
            ),
            entries.map { it.event },
        )
        assertEquals(
            "source=APP_PREVIEW · activeCount=0 · reason=startup-no-warm · restartPending=false · locks=none",
            entries.last().detail,
        )
    }

    @Test
    fun oldServiceDestroyLogsRestartPendingAndKeepsWarmDeadline() {
        val entries = mutableListOf<PlaybackLifecycleLogEntry>()
        val diagnostics = PlaybackLifecycleDiagnostics(
            lockState = { PlaybackLockState() },
            sink = { entries += it },
        )
        val lifecycle = PlaybackServiceLifecycle(onTransition = diagnostics::record)
        lifecycle.open(nowMs = 0L, source = PlaybackNotificationSource.SYSTEM_TTS)
        lifecycle.serviceStarted(nowMs = 10L)
        lifecycle.close(keepWarm = false, nowMs = 20L, source = PlaybackNotificationSource.SYSTEM_TTS)
        entries.clear()

        assertEquals(
            PlaybackServiceAction.StartService,
            lifecycle.open(nowMs = 30L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        val deadline = 40L + PlaybackServiceLifecycle.DEFAULT_WARM_GRACE_MS
        assertEquals(
            PlaybackServiceAction.ScheduleStop(deadlineMs = deadline),
            lifecycle.close(keepWarm = true, nowMs = 40L, source = PlaybackNotificationSource.SYSTEM_TTS),
        )
        lifecycle.serviceDestroyed()

        assertEquals(
            listOf(
                PlaybackLifecycleDiagnostics.SERVICE_START,
                PlaybackLifecycleDiagnostics.WARM_SCHEDULE,
                PlaybackLifecycleDiagnostics.RESTART_PENDING,
            ),
            entries.map { it.event },
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=1 · restartPending=true",
            entries[0].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · deadline=30040 · remainingMs=30000",
            entries[1].detail,
        )
        assertEquals(
            "source=SYSTEM_TTS · activeCount=0 · restartPending=true · deadline=30040",
            entries[2].detail,
        )
        assertEquals(PlaybackServiceAction.ScheduleStop(deadlineMs = deadline), lifecycle.serviceStarted(nowMs = 50L))
        assertEquals(3, entries.size)
    }

    @Test
    fun lockStateRegistryKeepsNewOwnerWhenOldServiceClears() {
        val registry = PlaybackLockStateRegistry()
        val oldOwner = Any()
        val newOwner = Any()

        assertEquals(PlaybackLockState(), registry.snapshot())
        registry.register(oldOwner) { PlaybackLockState(wakeLock = true) }
        registry.register(newOwner) { PlaybackLockState(wifiLock = true) }

        registry.clear(oldOwner)
        assertEquals(PlaybackLockState(wifiLock = true), registry.snapshot())

        registry.clear(Any())
        assertEquals(PlaybackLockState(wifiLock = true), registry.snapshot())

        registry.clear(newOwner)
        assertEquals(PlaybackLockState(), registry.snapshot())
    }

    private fun activeSnapshot(sessionId: String): PlaybackSession.ActiveSnapshot =
        PlaybackSession.ActiveSnapshot(
            sessionId = sessionId,
            notification = PlaybackNotificationState(
                source = PlaybackNotificationSource.SYSTEM_TTS,
                speaker = "旁白",
                sentence = "测试句子",
            ),
            mediaToken = null,
            supportsPause = false,
            supportsSkip = false,
        )
}
