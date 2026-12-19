package app.noveltts.engine

import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendSchedulerAndRetryTest {
    private open class Listener : SynthesisListener {
        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {}
        override fun onComplete() {}
        override fun onError(code: Int, message: String?) {}
    }

    @Test
    fun backendSchedulerBoundsQueuePrioritizesForegroundAndIsolatesOwners() {
        val scheduler = BackendScheduler()
        val started = CountDownLatch(2)
        val cancelled = AtomicInteger()
        val cancelDone = CountDownLatch(2)
        val errors = Collections.synchronizedList(mutableListOf<Int>())
        val owner = Any()
        val other = Any()
        val listener = object : Listener() {
            override fun onError(code: Int, message: String?) { errors += code }
        }
        val handles = (0 until 10).map { index ->
            scheduler.submit(if (index < 2) owner else other, SynthesisRequest("test"), listener) {
                started.countDown()
                object : SynthesisHandle { override fun cancel() { cancelled.incrementAndGet(); cancelDone.countDown() } }
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        scheduler.submit(other, SynthesisRequest("full"), listener) { error("Full task started") }
        assertTrue(errors.contains(SynthesisError.BUSY))
        scheduler.cancelOwner(owner)
        assertTrue(cancelDone.await(2, TimeUnit.SECONDS))
        assertEquals(2, cancelled.get())
        handles.drop(2).forEach { it.cancel() }

        val prioScheduler = BackendScheduler(1, 3)
        val first = AtomicReference<SynthesisListener>()
        val prioStarted = CountDownLatch(1)
        val prioNext = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        fun queue(name: String, prefetch: Boolean) = prioScheduler.submit(owner, SynthesisRequest(name, prefetch = prefetch), Listener()) { cb ->
            order += name
            if (name == "first") { first.set(cb); prioStarted.countDown() } else prioNext.countDown()
            object : SynthesisHandle { override fun cancel() {} }
        }
        queue("first", false)
        assertTrue(prioStarted.await(2, TimeUnit.SECONDS))
        queue("prefetch", true)
        queue("foreground", false)
        first.get().onComplete()
        assertTrue(prioNext.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("first", "foreground"), order.toList())
        prioScheduler.cancelOwner(owner)
    }

    @Test
    fun cancellationDuringStartRestoresCapacityAfterLateHandleOrException() {
        for (throws in listOf(false, true)) {
            val scheduler = BackendScheduler(1, 1)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val cancelled = AtomicInteger()
            val lateCancel = CountDownLatch(1)
            val task = scheduler.submit(this, SynthesisRequest("starting"), object : Listener() {
                override fun onError(code: Int, message: String?) {
                    if (code == SynthesisError.CANCELLED) cancelled.incrementAndGet()
                }
            }) {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                if (throws) error("start failed")
                object : SynthesisHandle { override fun cancel() { lateCancel.countDown() } }
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            BackendScheduler.cancelAfterTimeout(task)
            val held = CountDownLatch(1)
            val done = CountDownLatch(1)
            val busy = AtomicInteger()
            val listener = object : Listener() {
                override fun onError(code: Int, message: String?) {
                    if (code == SynthesisError.BUSY) busy.incrementAndGet()
                }
            }
            val next = scheduler.submit(this, SynthesisRequest("second"), listener) {
                held.countDown()
                object : SynthesisHandle { override fun cancel() {} }
            }
            scheduler.submit(this, SynthesisRequest("over budget"), listener) { error("unexpected start") }
            assertEquals(1, busy.get())
            release.countDown()
            assertTrue(held.await(2, TimeUnit.SECONDS))
            if (!throws) assertTrue(lateCancel.await(2, TimeUnit.SECONDS))
            // The cleanup worker releases its reservation immediately after cancel returns.
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            do {
                val before = busy.get()
                scheduler.submit(this, SynthesisRequest("queued"), listener) { cb ->
                    cb.onComplete()
                    done.countDown()
                    object : SynthesisHandle { override fun cancel() {} }
                }
                if (busy.get() == before) break
                Thread.sleep(5)
            } while (System.nanoTime() < until)
            next.cancel()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(1, cancelled.get())
        }
    }

    @Test
    fun expiredBackendTaskNeverStartsAndReleasesSlot() {
        val scheduler = BackendScheduler(1, 2)
        val failed = CountDownLatch(1)
        val next = CountDownLatch(1)
        val entered = AtomicInteger()
        scheduler.submit(this, SynthesisRequest("expired", deadlineNanos = System.nanoTime() - 1), object : Listener() {
            override fun onError(code: Int, message: String?) {
                if (code == SynthesisError.SYNTHESIS_FAILED) failed.countDown()
            }
        }) {
            entered.incrementAndGet()
            error("expired request reached provider")
        }
        scheduler.submit(this, SynthesisRequest("next"), Listener()) { sink ->
            sink.onComplete()
            next.countDown()
            object : SynthesisHandle { override fun cancel() {} }
        }
        assertTrue(failed.await(2, TimeUnit.SECONDS))
        assertTrue(next.await(2, TimeUnit.SECONDS))
        assertEquals(0, entered.get())
    }

    @Test
    fun retryPolicyClassifiesTransientFatalAndStandbyEligibility() {
        assertTrue(isTransient(SynthesisError.NETWORK_FAILED))
        assertTrue(isTransient(SynthesisError.SYNTHESIS_FAILED))
        assertTrue(isTransient(408) && isTransient(500) && isTransient(503))
        assertFalse(isTransient(429))
        assertTrue(isFatal(429) && isFatal(401) && isFatal(403))
        assertTrue(isFatal(SynthesisError.LICENSE_REQUIRED) && isFatal(SynthesisError.BAD_REQUEST) && isFatal(SynthesisError.CANCELLED))

        val policy = RetryPolicy(maxAttemptsPerVoice = 2)
        assertTrue(policy.shouldRetry(SynthesisError.NETWORK_FAILED, 0))
        assertTrue(policy.shouldRetry(SynthesisError.NETWORK_FAILED, 1))
        assertFalse(policy.shouldRetry(SynthesisError.NETWORK_FAILED, 2))
        assertFalse(policy.shouldRetry(SynthesisError.UNSUPPORTED_AUDIO, 0))
        assertTrue(policy.allowsStandby(SynthesisError.UNSUPPORTED_AUDIO))
        assertFalse(policy.allowsStandby(SynthesisError.LICENSE_REQUIRED))
        assertFalse(RetryPolicy(allowStandbyVoice = false).allowsStandby(SynthesisError.NETWORK_FAILED))
        assertEquals(1, RetryPolicy(maxAttemptsPerVoice = 0).attemptsPerVoice)
    }
}
