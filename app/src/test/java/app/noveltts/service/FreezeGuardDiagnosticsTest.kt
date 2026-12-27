package app.noveltts.service

import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.DiagnosticsLogger
import app.noveltts.engine.LogVerbosity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FreezeGuardDiagnosticsTest {
    @get:Rule val temp = TemporaryFolder()
    @Before fun setUp() = DiagnosticsLog.reset()
    @After fun tearDown() = DiagnosticsLog.reset()

    @Test
    fun timerSeparatesDeepSleepFromAwakeDelayAndKeepsRenewedDeadline() {
        var elapsed = 1_000L
        var uptime = 800L
        val events = mutableListOf<Pair<String, String>>()
        val diagnostics = FreezeGuardDiagnostics({ elapsed }, { uptime }, write = { event, detail -> events += event to detail })
        val initial = FreezeGuardSnapshot(true, 1_000L, 300_000L)
        val timer = diagnostics.scheduling(300_000L)
        diagnostics.scheduled(timer, true, initial)
        val renewed = initial.copy(lastActivityMs = 61_000L)
        elapsed = 361_050L
        uptime = 300_850L
        diagnostics.executed(renewed)
        val timeout = events.last()
        assertEquals("forward-guard-timeout", timeout.first)
        for (field in listOf("seq=1", "lateE=60050", "lateU=50", "sleepDelta=60000", "deadline=361000")) {
            assertTrue(timeout.second, timeout.second.contains(field))
        }
        val next = diagnostics.scheduling(50L)
        diagnostics.scheduled(next, false, renewed)
        assertTrue(events.last().second.contains("seq=2 accepted=false"))
        elapsed += 550L
        uptime += 550L
        diagnostics.executed(renewed)
        assertTrue(events.last().second.contains("lateE=500 lateU=500 sleepDelta=0"))
        assertEquals(events.first().second.substringBefore(' '), events.last().second.substringBefore(' '))
    }

    @Test
    fun screenOnAndCancellationKeepTimerIdentityWithoutCreatingAnotherTimer() {
        var elapsed = 1_000L
        val events = mutableListOf<Pair<String, String>>()
        val diagnostics = FreezeGuardDiagnostics({ elapsed }, { elapsed }, write = { event, detail -> events += event to detail })
        val state = FreezeGuardSnapshot(true, 1_000L, 300_000L)
        val timer = diagnostics.scheduling(300_000L)
        diagnostics.scheduled(timer, true, state)
        elapsed = 601_000L
        diagnostics.screenOn(state, scheduled = true, destroyed = false)
        assertTrue(events.last().second.contains("seq=1 dueE=301000 dueU=301000"))
        diagnostics.cancelled(state)
        assertEquals("forward-guard-cancelled", events.last().first)
        assertTrue(events.last().second.contains("seq=1"))
        diagnostics.cancelled(state)
        assertEquals(3, events.size)
        diagnostics.executed(state)
        assertTrue(events.last().second.contains("seq=none"))
        val secondService = FreezeGuardDiagnostics({ elapsed }, { elapsed }, write = { event, detail -> events += event to detail })
        secondService.event("forward-guard-service-create", state)
        assertFalse(events.first().second.substringBefore(' ') == events.last().second.substringBefore(' '))
    }

    @Test
    fun diagnosticEventsDoNotChangeRenewalMusicYieldOrStopOrdering() {
        var now = 1_000L
        val events = mutableListOf<Pair<String, String>>()
        val diagnostics = FreezeGuardDiagnostics({ now }, { now }, write = { event, detail -> events += event to detail })
        var starts = 0
        var stops = 0
        val driver = object : SilentAudioDriver {
            override fun start(): Boolean {
                assertEquals("forward-guard-start-call", events.last().first)
                starts++
                return true
            }
            override fun stop() {
                assertEquals("forward-guard-stop-call", events.last().first)
                assertTrue(events.last().second.contains("active=true"))
                stops++
            }
        }
        val guard = ForwardFreezeGuard(driver, diagnostics = diagnostics)
        guard.onRequestActivity(true, true, false, now)
        now = 2_000L
        guard.onRequestActivity(true, true, false, now)
        now = 250_000L
        guard.onRequestActivity(true, true, false, now)
        assertEquals(2, events.count { it.first == "forward-guard-renewed" })
        assertEquals(300_000L, guard.remainingIdleMs(now))
        now = 301_000L
        guard.sync(true, true, false, now)
        assertTrue(guard.isActive)
        assertEquals(0, stops)
        guard.sync(true, true, true, now)
        assertFalse(guard.isActive)
        assertEquals(1, stops)
        assertTrue(events[events.lastIndex - 1].second.contains("reason=music"))
        assertEquals("forward-guard-stop-return", events.last().first)
        assertTrue(events.last().second.contains("active=false"))
        now = 400_000L
        guard.sync(true, true, false, now)
        assertTrue(guard.isActive)
        assertEquals(2, starts)
        now = 550_000L
        guard.sync(true, true, false, now)
        assertFalse(guard.isActive)
        assertEquals(2, stops)
        assertTrue(events[events.lastIndex - 1].second.contains("reason=idle"))
        assertTrue(events.last().second.contains("last=250000 deadline=550000"))
        now = 560_000L
        guard.onRequestActivity(true, true, false, now)
        guard.shutdown()
        assertEquals(3, stops)
        assertTrue(events[events.lastIndex - 1].second.contains("reason=destroy"))
        assertTrue(events.last().second.contains("active=false last=null deadline=null"))
    }

    @Test
    fun keyEventsSurviveOrdinaryRateLimitsAndRespectVerbosityAndDetailLimit() {
        var now = 7_123_456_789L
        val logger = DiagnosticsLogger(infoRatePerSecond = 0)
        val diagnostics = FreezeGuardDiagnostics({ now }, { now - 50_000L }, verbose = { logger.verbosity() == LogVerbosity.VERBOSE },
            write = { event, detail -> logger.key(Category.ENGINE, event, detail) })
        val state = FreezeGuardSnapshot(true, now, 300_000L)
        try {
            logger.attachStore(temp.newFolder("guard-events"))
            repeat(30) { logger.debug(Category.ENGINE, "noise-$it") }
            val timer = diagnostics.scheduling(300_000L)
            diagnostics.scheduled(timer, true, state)
            now += 18_000_000L
            diagnostics.screenOn(state, scheduled = true, destroyed = false)
            diagnostics.executed(state)
            val saved = logger.history().entries().filter { it.category == Category.ENGINE }.toList()
            assertEquals(listOf("forward-guard-timeout", "forward-guard-screen-on", "forward-guard-scheduled"), saved.map { it.message })
            saved.forEach { assertTrue(it.detail!!, it.detail.endsWith("deadline=7123756789")) }
            logger.setVerbosity(LogVerbosity.BASIC)
            diagnostics.event("basic", state)
            logger.setVerbosity(LogVerbosity.OFF)
            diagnostics.event("off", state)
            assertEquals(saved, logger.history().entries().filter { it.category == Category.ENGINE }.toList())
        } finally {
            logger.reset()
        }
    }

    @Test
    fun callbackObservationDoesNotWaitForBlockedAudioStop() {
        val stopEntered = CountDownLatch(1)
        val releaseStop = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val driver = object : SilentAudioDriver {
            override fun start() = true
            override fun stop() {
                stopEntered.countDown()
                check(releaseStop.await(5, TimeUnit.SECONDS))
            }
        }
        val guard = ForwardFreezeGuard(driver)
        val events = mutableListOf<String>()
        val diagnostics = FreezeGuardDiagnostics({ 301_000L }, { 301_000L }, write = { event, _ -> events += event })
        try {
            guard.onRequestActivity(true, true, false, 1_000L)
            val stopping = executor.submit { guard.sync(true, true, false, 301_000L) }
            assertTrue(stopEntered.await(2, TimeUnit.SECONDS))
            val observing = executor.submit {
                diagnostics.executed(guard.diagnosticSnapshot())
            }
            observing.get(2, TimeUnit.SECONDS)
            assertEquals(listOf("forward-guard-timeout"), events)
            assertFalse(stopping.isDone)
            releaseStop.countDown()
            stopping.get(2, TimeUnit.SECONDS)
            assertFalse(guard.isActive)
        } finally {
            releaseStop.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }
}
