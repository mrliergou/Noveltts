package app.noveltts.engine

import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import app.noveltts.engine.api.remainingTimeoutMillis
import app.noveltts.engine.api.synthesisTimeoutMillis
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiSegmentSynthesizerTest {
    @get:Rule val temp = TemporaryFolder()

    private fun voice(id: String) = VoiceDescriptor(
        "noveltts:p:f:$id", "p", "p", "fake", id, id, id, "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null,
    )

    private val primary = voice("character")
    private val defaultVoice = voice("default")
    private val another = voice("another")

    private class Recorder : SynthesisListener, SegmentPlaybackListener {
        val done = CountDownLatch(1)
        val first = CountDownLatch(1)
        val pcm = ByteArrayOutputStream()
        val completed = CopyOnWriteArrayList<Int>()
        var error: Int = 0
        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { this.pcm.write(pcm, offset, length); first.countDown() }
        override fun onComplete() { done.countDown() }
        override fun onError(code: Int, message: String?) { error = code; done.countDown() }
        override fun onPlaybackStart(index: Int) {}
        override fun onPlaybackComplete(index: Int) { completed += index }
    }

    @Test
    fun bookStandbyFallbacksAndTerminalErrorsRespectBoundaries() {
        fun runFallback(failure: Int, failDefault: Boolean = false, book: Boolean = true, includeAnother: Boolean = false): Pair<List<String>, Recorder> {
            val calls = CopyOnWriteArrayList<String>()
            val synth = MultiSegmentSynthesizer(
                spoolDir = temp.newFolder(), cacheEnabled = false, retryPolicy = RetryPolicy(maxAttemptsPerVoice = 1), silenceBetweenSegmentsMs = 0,
                engineCall = { v, _, listener ->
                    calls += v.systemName
                    if (v == primary || (v == defaultVoice && failDefault)) listener.onError(failure, "injected")
                    else { listener.onStart(24000, 2, 1); listener.onAudio(byteArrayOf(1, 0), 0, 2); listener.onComplete() }
                    object : SynthesisHandle { override fun cancel() {} }
                },
            )
            val seg = PlannedSegment(
                PipelineSegment("你好", true, primary.systemName, id = "p", requestedVoiceId = primary.systemName),
                primary, standbyVoice = if (book) defaultVoice else null, useDefaultStandby = book,
            )
            val otherSeg = PlannedSegment(PipelineSegment("你好", true, another.systemName, id = "a"), another, standbyVoice = if (book) defaultVoice else null, useDefaultStandby = book)
            val recorder = Recorder()
            try {
                synth.synthesize(listOf(seg) + if (includeAnother) listOf(otherSeg) else emptyList(), 1f, 1f, 1f, recorder)
                assertTrue(recorder.done.await(5, TimeUnit.SECONDS))
                return calls.toList() to recorder
            } finally {
                synth.shutdown()
            }
        }

        val (bookCalls, bookResult) = runFallback(SynthesisError.NETWORK_FAILED, includeAnother = true)
        assertEquals(listOf(primary.systemName, defaultVoice.systemName, another.systemName), bookCalls)
        assertEquals(0, bookResult.error)

        val (legacyCalls, legacyResult) = runFallback(SynthesisError.NETWORK_FAILED, book = false, includeAnother = true)
        assertEquals(listOf(primary.systemName, another.systemName, another.systemName), legacyCalls)
        assertEquals(0, legacyResult.error)

        for (fatalCode in listOf(SynthesisError.LICENSE_REQUIRED, SynthesisError.BAD_REQUEST, SynthesisError.RESOURCE_LIMIT, 401, 403, 429)) {
            val (calls, res) = runFallback(fatalCode)
            assertEquals(listOf(primary.systemName), calls)
            assertEquals(fatalCode, res.error)
        }
    }

    @Test
    fun emptyAudioExceptionsSpoolOverflowAndDeadlinesCleanUpSpoolFiles() {
        for (lookahead in listOf(false, true)) {
            val root = temp.newFolder()
            val synth = MultiSegmentSynthesizer(
                spoolDir = root, silenceBetweenSegmentsMs = 0, retryPolicy = RetryPolicy(3),
                engineCall = { _, request, listener ->
                    if (request.text == ".") listener.onError(SynthesisError.NO_AUDIO, "empty")
                    else { listener.onStart(24_000, 2, 1); listener.onAudio(byteArrayOf(1, 0), 0, 2); listener.onComplete() }
                    object : SynthesisHandle { override fun cancel() {} }
                },
            )
            try {
                val recorder = Recorder()
                synth.synthesize(
                    listOf(".", "speech").map { PlannedSegment(PipelineSegment(it, false, primary.systemName), primary) },
                    1f, 1f, 1f, recorder, onPlayback = recorder, lookahead = lookahead,
                )
                assertTrue(recorder.done.await(5, TimeUnit.SECONDS))
                assertEquals(0, recorder.error)
                assertEquals(listOf(0, 1), recorder.completed.toList())
                assertEquals(2, recorder.pcm.size())
                assertTrue(root.listFiles().orEmpty().isEmpty())
            } finally {
                synth.shutdown()
            }
        }

        // Synchronous exception & OOM close spool cleanly
        for (throwable in listOf<Throwable>(IOException("boom"), OutOfMemoryError("oom"))) {
            val root = temp.newFolder()
            val synth = MultiSegmentSynthesizer(spoolDir = root, retryPolicy = RetryPolicy(3), engineCall = { _, _, listener ->
                listener.onStart(24_000, 2, 1)
                throw throwable
            })
            try {
                val recorder = Recorder()
                synth.synthesize(listOf(PlannedSegment(PipelineSegment("test", false, primary.systemName), primary)), 1f, 1f, 1f, recorder)
                assertTrue(recorder.done.await(5, TimeUnit.SECONDS))
                assertTrue(recorder.error != 0)
                assertTrue(root.listFiles().orEmpty().isEmpty())
            } finally {
                synth.shutdown()
            }
        }

        // Spool overflow cancels upstream without retry
        val overflowRoot = temp.newFolder()
        val cancels = AtomicInteger()
        val overflowSynth = MultiSegmentSynthesizer(spoolDir = overflowRoot, retryPolicy = RetryPolicy(5), engineCall = { _, _, listener ->
            listener.onStart(24000, 2, 1)
            val block = ByteArray(64 * 1024)
            repeat(257) { listener.onAudio(block, 0, block.size) }
            listener.onComplete()
            object : SynthesisHandle { override fun cancel() { cancels.incrementAndGet() } }
        })
        try {
            val recorder = Recorder()
            overflowSynth.synthesize(listOf(PlannedSegment(PipelineSegment("test", false, primary.systemName), primary)), 1f, 1f, 1f, recorder)
            assertTrue(recorder.done.await(5, TimeUnit.SECONDS))
            assertEquals(SynthesisError.RESOURCE_LIMIT, recorder.error)
            assertTrue(cancels.get() > 0)
            assertTrue(overflowRoot.listFiles().orEmpty().isEmpty())
        } finally {
            overflowSynth.shutdown()
        }

        // Timeout cancels once and ignores late callbacks
        val timeoutRoot = temp.newFolder()
        val timeoutCancels = AtomicInteger()
        val timeoutSynth = MultiSegmentSynthesizer(spoolDir = timeoutRoot, timeoutMillis = { _, _ -> 80L }, engineCall = { _, _, listener ->
            object : SynthesisHandle {
                override fun cancel() {
                    timeoutCancels.incrementAndGet()
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0), 0, 2)
                    listener.onComplete()
                }
            }
        })
        try {
            val recorder = Recorder()
            timeoutSynth.synthesize(listOf(PlannedSegment(PipelineSegment("test", false, primary.systemName), primary)), 1f, 1f, 1f, recorder)
            assertTrue(recorder.done.await(5, TimeUnit.SECONDS))
            assertEquals(SynthesisError.SYNTHESIS_FAILED, recorder.error)
            assertEquals(1, timeoutCancels.get())
            assertEquals(0, recorder.pcm.size())
        } finally {
            timeoutSynth.shutdown()
        }

        assertEquals(170_000L, synthesisTimeoutMillis(1_000, 60_000L))
        assertEquals(100L, SynthesisRequest("test", deadlineNanos = 1_000_000_000L).remainingTimeoutMillis(900_000_000L))
        assertNull(SynthesisRequest("test").remainingTimeoutMillis())
    }

    @Test
    fun growingSpoolStreamingAndLongSegmentRunsMaintainOrderAndCleanUp() {
        val mimoVoice = VoiceDescriptor(
            "voice", "p", "p", "mimo-tts", "v", "v", "v", "zh-CN",
            -1, true, 24000, 1f, 1f, 1f, "", false, true, null,
            connection = OnlineConnection("https://api.xiaomimimo.com", "mimo-key", "/v1/chat/completions", model = "mimo-v2.5-tts"),
            accountStamp = "fixture",
        )
        val pending = LinkedBlockingQueue<SynthesisListener>()
        val calls = AtomicInteger()
        val cancelled = CountDownLatch(2)
        val streamRoot = temp.newFolder()
        val streamSynth = MultiSegmentSynthesizer(spoolDir = streamRoot, silenceBetweenSegmentsMs = 0, engineCall = { _, _, listener ->
            val n = calls.incrementAndGet()
            listener.onStart(24000, 2, 1)
            if (n <= 2) { listener.onAudio(byteArrayOf(1, 0), 0, 2); pending.put(listener) }
            else { listener.onAudio(byteArrayOf(2, 0), 0, 2); listener.onComplete() }
            object : SynthesisHandle { override fun cancel() { cancelled.countDown() } }
        })
        try {
            val segs = (0..2).map { PlannedSegment(PipelineSegment("t$it", false, mimoVoice.systemName, id = "s$it", roleId = "r$it"), mimoVoice) }
            val out = Recorder()
            val handle = streamSynth.synthesize(segs, 1f, 1f, 1f, out, lookahead = true)
            val c1 = pending.poll(5, TimeUnit.SECONDS)!!
            val c2 = pending.poll(5, TimeUnit.SECONDS)!!
            assertTrue(out.first.await(5, TimeUnit.SECONDS))
            handle.cancel()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            c1.onComplete(); c2.onComplete()
            val replay = Recorder()
            streamSynth.synthesize(segs.take(1), 1f, 1f, 1f, replay)
            assertTrue(replay.done.await(5, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(2, 0), replay.pcm.toByteArray())
            assertTrue(streamRoot.listFiles().orEmpty().isEmpty())
        } finally {
            streamSynth.shutdown()
        }

        // 500 segments run in order and replay from cache without recursion
        val longDir = Files.createTempDirectory("long-speech").toFile()
        val longCalls = AtomicInteger()
        val longSynth = MultiSegmentSynthesizer(
            spoolDir = longDir.resolve("spool"), cacheDir = longDir.resolve("cache"), silenceBetweenSegmentsMs = 0,
            engineCall = { _, req, listener ->
                longCalls.incrementAndGet()
                listener.onStart(24000, 2, 1)
                listener.onAudio(byteArrayOf(req.text.toInt().toByte(), 0), 0, 2)
                listener.onComplete()
                object : SynthesisHandle { override fun cancel() {} }
            },
        )
        try {
            val segments = (0 until 500).map { PlannedSegment(PipelineSegment(it.toString(), false, primary.systemName, id = "s$it"), primary) }
            repeat(2) {
                val rec = Recorder()
                longSynth.synthesize(segments, 1f, 1f, 1f, rec)
                assertTrue(rec.done.await(20, TimeUnit.SECONDS))
                assertEquals(0, rec.error)
                assertEquals(1000, rec.pcm.size())
            }
            assertEquals(500, longCalls.get())
        } finally {
            longSynth.shutdown()
            longDir.deleteRecursively()
        }

        // Edge TTS uses incremental growing spool AND commits completed audio to cache
        val edgeVoice = VoiceDescriptor(
            "noveltts:p:edgetts:yunxi", "p", "p", "edgetts", "yunxi", "yunxi", "云希", "zh-CN",
            0, true, 24000, 1f, 1f, 1f, "", false, true, null,
        )
        val edgeDir = Files.createTempDirectory("edge-stream-cache").toFile()
        val edgeCalls = AtomicInteger()
        val edgeRelease = CountDownLatch(1)
        val edgeSynth = MultiSegmentSynthesizer(
            spoolDir = edgeDir.resolve("spool"), cacheDir = edgeDir.resolve("cache"), silenceBetweenSegmentsMs = 0,
            engineCall = { _, _, listener ->
                edgeCalls.incrementAndGet()
                val worker = Thread {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(7, 0), 0, 2)
                    edgeRelease.await(5, TimeUnit.SECONDS)
                    listener.onAudio(byteArrayOf(8, 0), 0, 2)
                    listener.onComplete()
                }.apply { isDaemon = true; start() }
                object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
            },
        )
        try {
            val seg = listOf(PlannedSegment(PipelineSegment("你好", false, edgeVoice.systemName, id = "e0"), edgeVoice))
            val firstRec = Recorder()
            edgeSynth.synthesize(seg, 1f, 1f, 1f, firstRec)
            // First PCM must arrive BEFORE engine finishes
            assertTrue(firstRec.first.await(5, TimeUnit.SECONDS))
            edgeRelease.countDown()
            assertTrue(firstRec.done.await(5, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(7, 0, 8, 0), firstRec.pcm.toByteArray())

            val cachedRec = Recorder()
            edgeSynth.synthesize(seg, 1f, 1f, 1f, cachedRec)
            assertTrue(cachedRec.done.await(5, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(7, 0, 8, 0), cachedRec.pcm.toByteArray())
            assertEquals(1, edgeCalls.get())
        } finally {
            edgeSynth.shutdown()
            edgeDir.deleteRecursively()
        }

        // Regression: streamGrowing must never truncate final PCM chunks when onComplete() races with read loop
        val tailDir = Files.createTempDirectory("edge-stream-tail").toFile()
        val tailSynth = MultiSegmentSynthesizer(
            spoolDir = tailDir.resolve("spool"), silenceBetweenSegmentsMs = 0,
            engineCall = { _, _, listener ->
                val worker = Thread {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(ByteArray(4096) { 1 }, 0, 4096)
                    Thread.sleep(2)
                    listener.onAudio(ByteArray(4096) { 2 }, 0, 4096)
                    listener.onAudio(byteArrayOf(9, 10, 11, 12), 0, 4)
                    listener.onComplete()
                }.apply { isDaemon = true; start() }
                object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
            },
        )
        try {
            val seg = listOf(PlannedSegment(PipelineSegment("尾音测试", false, edgeVoice.systemName, id = "t0"), edgeVoice))
            repeat(10) {
                val rec = Recorder()
                tailSynth.synthesize(seg, 1f, 1f, 1f, rec)
                assertTrue(rec.done.await(5, TimeUnit.SECONDS))
                assertEquals(0, rec.error)
                val out = rec.pcm.toByteArray()
                assertEquals(8196, out.size)
                assertArrayEquals(byteArrayOf(9, 10, 11, 12), out.copyOfRange(out.size - 4, out.size))
            }
        } finally {
            tailSynth.shutdown()
            tailDir.deleteRecursively()
        }
    }
}
