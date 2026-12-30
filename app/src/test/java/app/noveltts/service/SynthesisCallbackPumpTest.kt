package app.noveltts.service

import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.SynthesisHandle
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SynthesisCallbackPumpTest {
    private open class Sink(override val maxBufferSize: Int = 8192) : SynthesisSink {
        val calls = mutableListOf<String>()
        val audio = ByteArrayOutputStream()
        val threads = mutableSetOf<Thread>()
        override fun start(sampleRate: Int, format: Int, channels: Int): Int { threads += Thread.currentThread(); calls += "start"; return 0 }
        override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
            assertTrue(length in 1..maxBufferSize)
            threads += Thread.currentThread(); audio.write(bytes, offset, length); return 0
        }
        override fun error(code: Int) { threads += Thread.currentThread(); calls += "error:$code" }
        override fun done() { threads += Thread.currentThread(); calls += "done" }
        override fun hasFinished() = "done" in calls
    }
    @Test fun mixedPrebufferMarksSpeechOnlyAfterItsBytesAreAccepted() {
        val id = "mixed-speech"
        val pump = SynthesisCallbackPump(requestId = id)
        pump.onStart(24000, 2, 1)
        pump.onNonSpeechAudio(byteArrayOf(1, 2, 3, 4), 0, 4)
        pump.onAudio(byteArrayOf(5, 6), 0, 2)
        pump.onComplete()
        fun events() = DiagnosticsLog.entries().filter { it.message.contains(id) }
        val sink = object : Sink(2) {
            override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                assertFalse(events().any { it.message.endsWith("system-first-speech") })
                if (offset == 2) assertTrue(events().any { it.message.endsWith("system-first-delivery") })
                return super.audio(bytes, offset, length)
            }
        }
        pump.drain(sink)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), sink.audio.toByteArray())
        assertEquals(1, events().count { it.message.endsWith("system-first-speech") })
        assertEquals(1, events().count { it.message.endsWith("system-first-delivery") })
    }

    @Test fun rejectionAfterEffectDoesNotCountAsSpeechOrDuplicatePlatformStop() {
        val id = "rejected-speech"
        val pump = SynthesisCallbackPump(prebufferBytes = 0, requestId = id)
        pump.onStart(24000, 2, 1)
        pump.onNonSpeechAudio(byteArrayOf(1, 2), 0, 2)
        pump.onAudio(byteArrayOf(3, 4), 0, 2)
        pump.onComplete()
        pump.drain(object : Sink() {
            override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                if (bytes[0].toInt() == 1) return 0
                pump.stop()
                return -1
            }
        })
        val events = DiagnosticsLog.entries().filter { it.message.contains(id) }
        assertTrue(events.none { it.message.endsWith("system-first-speech") })
        assertEquals("reason=platform-stop", events.single { it.message.endsWith("停止") }.detail)
    }

    @Test fun errorBeforeStartAlwaysTerminates() {
        val pump = SynthesisCallbackPump()
        val sink = Sink()
        pump.onError(-8, "offline")
        pump.drain(sink)
        assertEquals(listOf("error:-3", "done"), sink.calls)
    }
    @Test fun emptyRequestStartsAndCompletes() {
        val pump = SynthesisCallbackPump()
        val sink = Sink()
        pump.onComplete(); pump.drain(sink)
        assertEquals(listOf("start", "done"), sink.calls)
    }
    @Test fun longSilenceIsBoundedAndAllCallbacksRunOnConsumer() {
        val pump = SynthesisCallbackPump()
        val sink = Sink(1024)
        val expected = ByteArray(96_000) { (it % 251).toByte() }
        val failure = AtomicReference<Throwable?>()
        val producer = Thread {
            try { pump.onStart(24_000, 2, 1); pump.onAudio(expected, 0, expected.size); pump.onComplete() }
            catch (error: Throwable) { failure.set(error) }
        }
        producer.start(); pump.drain(sink); producer.join(2000)
        assertFalse(producer.isAlive); assertNull(failure.get())
        assertArrayEquals(expected, sink.audio.toByteArray())
        assertEquals(setOf(Thread.currentThread()), sink.threads)
        assertEquals(listOf("start", "done"), sink.calls)
    }
    @Test fun platformRejectionDoesNotOverwriteStopWithError() {
        val pump = SynthesisCallbackPump()
        val cancelled = AtomicInteger()
        pump.attach(object : SynthesisHandle { override fun cancel() { cancelled.incrementAndGet(); pump.onError(-6, "cancelled") } })
        pump.onStart(24_000, 2, 1); pump.onAudio(byteArrayOf(0, 0), 0, 2); pump.onComplete()
        val sink = object : Sink() { override fun audio(bytes: ByteArray, offset: Int, length: Int) = -1 }
        pump.drain(sink)
        assertEquals(listOf("start"), sink.calls); assertEquals(1, cancelled.get())
    }
    @Test fun notificationStopIsAnErrorAndCancelsLateHandle() {
        val pump = SynthesisCallbackPump()
        val cancelled = AtomicInteger()
        pump.fail(-4)
        pump.attach(object : SynthesisHandle { override fun cancel() { cancelled.incrementAndGet() } })
        val sink = Sink(); pump.drain(sink)
        assertEquals(listOf("error:-4", "done"), sink.calls); assertEquals(1, cancelled.get())
    }
    @Test fun platformStopProducesNoFurtherCallback() {
        val pump = SynthesisCallbackPump()
        pump.stop(); pump.onError(-6, null); pump.onComplete()
        val sink = Sink(); pump.drain(sink)
        assertTrue(sink.calls.isEmpty())
    }
    @Test fun platformStopDuringFinalBufferDoesNotCompleteOrDeliverMoreAudio() {
        for (failed in listOf(false, true)) {
            val pump = SynthesisCallbackPump(prebufferMaxWaitMs = 60_000)
            val started = CountDownLatch(1)
            val sink = object : Sink() {
                override fun start(sampleRate: Int, format: Int, channels: Int): Int {
                    started.countDown()
                    return super.start(sampleRate, format, channels)
                }
                override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                    pump.stop()
                    return super.audio(bytes, offset, length)
                }
            }
            pump.onStart(24_000, 2, 1)
            pump.onAudio(byteArrayOf(1, 0), 0, 2)
            // Wait until the consumer has buffered the short tail and is polling for the terminal event.
            val consumer = Thread { pump.drain(sink) }
            consumer.start()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val limit = System.nanoTime() + 2_000_000_000L
            while (consumer.state != Thread.State.TIMED_WAITING && System.nanoTime() < limit) Thread.sleep(1)
            if (failed) pump.onError(-8, "next batch failed") else pump.onComplete()
            consumer.join(2_000)
            assertFalse(consumer.isAlive)
            assertEquals(2, sink.audio.size())
            assertEquals(listOf("start"), sink.calls)
        }
    }
    @Test fun notificationStopDuringCompletionKeepsItsErrorInsteadOfReportingSuccess() {
        val pump = SynthesisCallbackPump()
        pump.onComplete()
        val sink = object : Sink() {
            override fun start(sampleRate: Int, format: Int, channels: Int): Int {
                pump.fail(-4, "notification-stop")
                return super.start(sampleRate, format, channels)
            }
        }
        pump.drain(sink)
        assertEquals(listOf("start", "error:-4", "done"), sink.calls)
    }
    @Test fun platformStopWhileCheckingForCompletionSuppressesStaleTerminalCallbacks() {
        for (failed in listOf(false, true)) {
            val pump = SynthesisCallbackPump()
            if (failed) pump.onError(-8, "offline") else pump.onComplete()
            val sink = object : Sink() {
                override fun hasFinished(): Boolean { pump.stop(); return false }
            }
            pump.drain(sink)
            assertEquals(if (failed) emptyList<String>() else listOf("start"), sink.calls)
        }
    }
    @Test fun notificationStopDuringSplitAudioDiscardsTheRestAndReportsError() {
        val pump = SynthesisCallbackPump(prebufferBytes = 0)
        pump.onStart(24_000, 2, 1)
        pump.onAudio(byteArrayOf(1, 0, 2, 0), 0, 4)
        pump.onComplete()
        val sink = object : Sink(2) {
            override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                pump.fail(-4, "notification-stop")
                return super.audio(bytes, offset, length)
            }
        }
        pump.drain(sink)
        assertArrayEquals(byteArrayOf(1, 0), sink.audio.toByteArray())
        assertEquals(listOf("start", "error:-4", "done"), sink.calls)
    }
    @Test fun completionClaimRejectsNotificationAndPlatformStopsDuringDoneAndAfterDrain() {
        for (during in listOf(true, false)) for (platform in listOf(false, true)) {
            val id = "done-$during-$platform"
            val pump = SynthesisCallbackPump(requestId = id)
            val cancellations = AtomicInteger()
            pump.attach(object : SynthesisHandle { override fun cancel() { cancellations.incrementAndGet() } })
            pump.onComplete()
            fun lateStop() = if (platform) pump.stop() else pump.fail(-4, "notification-stop")
            val sink = object : Sink() {
                override fun done() {
                    if (during) lateStop()
                    super.done()
                }
            }
            pump.drain(sink)
            if (!during) lateStop()
            assertEquals(listOf("start", "done"), sink.calls)
            assertEquals(id, 0, cancellations.get())
            assertTrue(id, DiagnosticsLog.entries().none { it.message.startsWith("系统请求 $id ") })
        }
    }
    @Test fun alreadyFinishedPlatformCallbackAlsoClosesTheRequest() {
        val id = "already-finished"
        val pump = SynthesisCallbackPump(requestId = id)
        pump.onComplete()
        val sink = object : Sink() { override fun hasFinished() = true }
        pump.drain(sink)
        pump.fail(-4, "notification-stop")
        pump.stop()
        assertEquals(listOf("start"), sink.calls)
        assertTrue(DiagnosticsLog.entries().none { it.message.startsWith("系统请求 $id ") })
    }
    @Test fun platformStopDuringErrorStillSuppressesDoneAndLateFailureCannotReplaceTheError() {
        for (platform in listOf(true, false)) {
            val id = "report-error-$platform"
            val pump = SynthesisCallbackPump(requestId = id)
            pump.onError(-8, "offline")
            val sink = object : Sink() {
                override fun error(code: Int) {
                    super.error(code)
                    if (platform) pump.stop() else pump.fail(-4, "notification-stop")
                }
            }
            pump.drain(sink)
            assertEquals(if (platform) listOf("error:-3") else listOf("error:-3", "done"), sink.calls)
            assertTrue(DiagnosticsLog.entries().none { it.message == "系统请求 $id 终止" })
        }
    }
    @Test fun longestCallbackRetainsItsOwnResultEvenIfALaterCallIsRejected() {
        val stats = SystemAudioCallbackStats()
        assertEquals("max-callback-ms=0 callbacks=0", stats.summary())
        stats.record(5_000_000L, 0)
        stats.record(33_795_000_000L, 0)
        stats.record(200_000L, -1)
        assertEquals("max-callback-ms=33795 callbacks=3 max-callback-no=2 max-result=0 last-callback-ms=0 last-result=-1", stats.summary())
        val rejected = SystemAudioCallbackStats()
        rejected.record(33_795_000_000L, -1)
        assertEquals("max-callback-ms=33795 callbacks=1 max-callback-no=1 max-result=-1 last-callback-ms=33795 last-result=-1", rejected.summary())
    }
    @Test fun synthesisFailureDrainsAcceptedAudioBeforeReportingError() {
        val pump = SynthesisCallbackPump()
        val expected = byteArrayOf(1, 0, 2, 0)
        pump.onStart(24000, 2, 1); pump.onAudio(expected, 0, expected.size)
        pump.onError(-8, "next batch failed")
        pump.onAudio(byteArrayOf(9, 0), 0, 2); pump.onComplete()
        val sink = Sink(); pump.drain(sink)
        assertArrayEquals(expected, sink.audio.toByteArray())
        assertEquals(listOf("start", "error:-3", "done"), sink.calls)
    }
    @Test fun stopOverridesAnOrderedFailureAndDiscardsQueuedAudio() {
        val pump = SynthesisCallbackPump()
        pump.onStart(24000, 2, 1); pump.onAudio(byteArrayOf(1, 0), 0, 2)
        pump.onError(-8, "next batch failed"); pump.stop()
        val sink = Sink(); pump.drain(sink)
        assertTrue(sink.calls.isEmpty()); assertEquals(0, sink.audio.size())
    }
    @Test fun explicitFailureOverridesAnOrderedFailureImmediately() {
        val pump = SynthesisCallbackPump()
        pump.onStart(24000, 2, 1); pump.onAudio(byteArrayOf(1, 0), 0, 2)
        pump.onError(-8, "next batch failed"); pump.fail(-4)
        val sink = Sink(); pump.drain(sink)
        assertEquals(listOf("error:-4", "done"), sink.calls); assertEquals(0, sink.audio.size())
    }
    @Test fun invalidatedAccountDoesNotDrainPreviouslyAcceptedAudio() {
        listOf(401, 403).forEach { code ->
            val pump = SynthesisCallbackPump()
            pump.onStart(24000, 2, 1); pump.onAudio(byteArrayOf(1, 0), 0, 2)
            pump.onError(code, "authorization invalidated")
            val sink = Sink(); pump.drain(sink)
            assertEquals(listOf("error:-3", "done"), sink.calls); assertEquals(0, sink.audio.size())
        }
    }
    @Test fun idleTimeoutTerminatesButSlowPlatformPlaybackDoesNot() {
        val idle = SynthesisCallbackPump(1)
        val idleSink = Sink(); idle.drain(idleSink)
        assertEquals(listOf("error:-7", "done"), idleSink.calls)
        val pump = SynthesisCallbackPump(1)
        pump.onStart(24_000, 2, 1); pump.onAudio(byteArrayOf(0, 0), 0, 2); pump.onComplete()
        val slow = object : Sink() {
            override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
                Thread.sleep(30)
                return super.audio(bytes, offset, length)
            }
        }
        pump.drain(slow)
        assertEquals(listOf("start", "done"), slow.calls)
    }
}
