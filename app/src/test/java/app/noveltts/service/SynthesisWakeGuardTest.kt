package app.noveltts.service

import app.noveltts.engine.ElapsedClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SynthesisWakeGuardTest {

    @Test
    fun wakeLockGateRefreshesLeaseAndReleasesOnlyWhenActiveCountDropsToZero() {
        val acquiredTimeouts = mutableListOf<Long>()
        var releaseCount = 0
        val gate = WakeLockGate(
            acquireLock = { timeoutMs -> acquiredTimeouts += timeoutMs },
            releaseLock = { releaseCount += 1 },
            timeoutMs = 123_456L,
        )

        val first = gate.acquire()
        assertEquals(1, gate.activeCount())
        assertEquals(listOf(123_456L), acquiredTimeouts)
        assertEquals(0, releaseCount)

        val second = gate.acquire()
        assertEquals(2, gate.activeCount())
        assertEquals(listOf(123_456L, 123_456L), acquiredTimeouts)
        assertEquals(0, releaseCount)

        first.close()
        first.close()
        assertEquals(1, gate.activeCount())
        assertEquals(0, releaseCount)

        second.close()
        assertEquals(0, gate.activeCount())
        assertEquals(1, releaseCount)

        second.close()
        assertEquals(0, gate.activeCount())
        assertEquals(1, releaseCount)

        val third = gate.acquire()
        assertEquals(1, gate.activeCount())
        assertEquals(3, acquiredTimeouts.size)
        third.close()
        assertEquals(0, gate.activeCount())
        assertEquals(2, releaseCount)
    }

    @Test
    fun elapsedClockIsMonotonicInJvmTests() {
        val startNanos = ElapsedClock.nanos()
        val startMillis = ElapsedClock.millis()
        Thread.sleep(5)
        val endNanos = ElapsedClock.nanos()
        val endMillis = ElapsedClock.millis()
        assertTrue(endNanos >= startNanos)
        assertTrue(endMillis >= startMillis)
    }
}
