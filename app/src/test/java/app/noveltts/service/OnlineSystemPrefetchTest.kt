package app.noveltts.service

import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.MultiSegmentSynthesizer
import app.noveltts.engine.PlannedSegment
import app.noveltts.engine.RetryPolicy
import app.noveltts.engine.api.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real plan/spool/pump path with controlled backend and platform backpressure, without network. */
class OnlineSystemPrefetchTest {
    @get:Rule val temp = TemporaryFolder()
    private val voice = VoiceDescriptor("voice", "p", "p", "fake", "v", "v", "v", "zh-CN",
        -1, true, 24000, 1f, 1f, 1f, "", false, true, null)
    private val segments = listOf("一。", "二。", "三。", "四。").mapIndexed { index, text ->
        PlannedSegment(PipelineSegment(text, true, "voice", id = "s$index",
            roleId = if (index < 2) "a" else "role$index"), voice)
    }
    private val firstPcm = ByteArray(96_000) { 1 }

    private class Sink(private val blockFirst: Boolean = true, private val blockAtBytes: Int = 0) : SynthesisSink {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val audio = ByteArrayOutputStream()
        val events = CopyOnWriteArrayList<String>()
        val threads = mutableSetOf<Thread>()
        override val maxBufferSize = 1024
        override fun start(sampleRate: Int, format: Int, channels: Int): Int {
            threads += Thread.currentThread(); events += "start"; return 0
        }
        override fun audio(bytes: ByteArray, offset: Int, length: Int): Int {
            threads += Thread.currentThread()
            if (audio.size() == blockAtBytes && blockFirst) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "Test playback was not released" }
            }
            check(length in 1..maxBufferSize)
            audio.write(bytes, offset, length)
            return 0
        }
        override fun error(code: Int) { threads += Thread.currentThread(); events += "error" }
        override fun done() { threads += Thread.currentThread(); events += "done" }
        override fun hasFinished() = "done" in events
    }

    private fun consumer(pump: SynthesisCallbackPump, sink: Sink, failure: AtomicReference<Throwable?>): Thread =
        Thread { try { pump.drain(sink) } catch (error: Throwable) { failure.set(error) } }.apply { start() }

    @Test fun prefetchOverlapsBackpressureAndKeepsBoundedOrderOnConsumerThread() {
        val requests = CopyOnWriteArrayList<SynthesisRequest>()
        val second = CountDownLatch(1)
        val third = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                requests += request
                val pcm = if (request.text.contains("一")) firstPcm else byteArrayOf(if (request.text == "三。") 2 else 3, 0)
                listener.onStart(24000, 2, 1); listener.onAudio(pcm, 0, pcm.size); listener.onComplete()
                if (request.text == "三。") second.countDown()
                if (request.text == "四。") third.countDown()
                object : SynthesisHandle { override fun cancel() {} }
            })
        val pump = SynthesisCallbackPump()
        val sink = Sink()
        val failure = AtomicReference<Throwable?>()
        pump.attach(synth.synthesize(segments, 1f, 1f, 1f, pump, lookahead = true))
        val thread = consumer(pump, sink, failure)
        try {
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS))
            assertTrue(second.await(5, TimeUnit.SECONDS))
            assertFalse(third.await(150, TimeUnit.MILLISECONDS))
            sink.release.countDown(); thread.join(5000)
            assertFalse(thread.isAlive); assertNull(failure.get())
            assertEquals(listOf("一。\n二。", "三。", "四。"), requests.map { it.text })
            assertEquals(listOf(false, true, true), requests.map { it.prefetch })
            assertArrayEquals(firstPcm + byteArrayOf(2, 0, 3, 0), sink.audio.toByteArray())
            assertEquals(listOf("start", "done"), sink.events.toList())
            assertEquals(setOf(thread), sink.threads)
        } finally { pump.stop(); sink.release.countDown(); thread.join(5000); synth.shutdown() }
    }

    @Test fun stopCancelsInflightPrefetchRejectsLateAudioAndAllowsNextRequest() {
        val pending = AtomicReference<SynthesisListener?>()
        val requested = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val requests = CopyOnWriteArrayList<String>()
        val root = temp.newFolder()
        val synth = MultiSegmentSynthesizer(spoolDir = root, silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                requests += request.text
                if (request.text == "三。" && pending.compareAndSet(null, listener)) {
                    requested.countDown()
                } else {
                    val pcm = if (request.text.contains("一")) firstPcm else byteArrayOf(2, 0)
                    listener.onStart(24000, 2, 1); listener.onAudio(pcm, 0, pcm.size); listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() { cancelled.countDown() } }
            })
        val pump = SynthesisCallbackPump()
        val sink = Sink()
        val failure = AtomicReference<Throwable?>()
        pump.attach(synth.synthesize(segments, 1f, 1f, 1f, pump, lookahead = true))
        val thread = consumer(pump, sink, failure)
        try {
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS)); assertTrue(requested.await(5, TimeUnit.SECONDS))
            pump.stop(); assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            pending.get()!!.apply { onStart(24000, 2, 1); onAudio(byteArrayOf(9, 0), 0, 2); onComplete() }
            sink.release.countDown(); thread.join(5000)
            assertFalse(thread.isAlive); assertNull(failure.get())
            assertEquals(listOf("start"), sink.events.toList())
            assertEquals(listOf("一。\n二。", "三。"), requests.toList())
            val next = SynthesisCallbackPump()
            val nextSink = Sink(false)
            next.attach(synth.synthesize(segments.drop(2), 1f, 1f, 1f, next, lookahead = true))
            next.drain(nextSink)
            assertArrayEquals(byteArrayOf(2, 0, 2, 0), nextSink.audio.toByteArray())
            assertEquals(listOf("start", "done"), nextSink.events.toList())
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { pump.stop(); sink.release.countDown(); thread.join(5000); synth.shutdown() }
    }

    @Test fun prefetchedFailureDoesNotDiscardPreviouslyQueuedAudio() {
        val failed = CountDownLatch(1)
        val reported = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), silenceBetweenSegmentsMs = 0,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 1, allowStandbyVoice = false),
            engineCall = { _, request, listener ->
                if (request.text == "三。") {
                    listener.onError(SynthesisError.NETWORK_FAILED, "controlled failure"); failed.countDown()
                } else {
                    listener.onStart(24000, 2, 1); listener.onAudio(firstPcm, 0, firstPcm.size); listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() {} }
            })
        val pump = SynthesisCallbackPump()
        val sink = Sink(blockAtBytes = 65_536)
        val failure = AtomicReference<Throwable?>()
        val listener = object : SynthesisListener by pump {
            override fun onError(code: Int, message: String?) {
                pump.onError(code, message)
                reported.countDown()
            }
        }
        pump.attach(synth.synthesize(segments, 1f, 1f, 1f, listener, lookahead = true))
        val thread = consumer(pump, sink, failure)
        try {
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS)); assertTrue(failed.await(5, TimeUnit.SECONDS))
            assertTrue(reported.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("start"), sink.events.toList())
            sink.release.countDown(); thread.join(5000)
            assertFalse(thread.isAlive); assertNull(failure.get())
            assertArrayEquals(firstPcm, sink.audio.toByteArray())
            assertEquals(listOf("start", "error", "done"), sink.events.toList())
        } finally { pump.stop(); sink.release.countDown(); thread.join(5000); synth.shutdown() }
    }
}
