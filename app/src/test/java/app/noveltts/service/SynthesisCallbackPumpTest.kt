package app.noveltts.service

import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.SynthesisHandle
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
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
