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
        val cancelledOnce = CountDownLatch(1)
        val timeoutSynth = MultiSegmentSynthesizer(spoolDir = timeoutRoot, timeoutMillis = { _, _ -> 80L }, engineCall = { _, _, listener ->
            object : SynthesisHandle {
                override fun cancel() {
                    timeoutCancels.incrementAndGet()
                    cancelledOnce.countDown()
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
            assertTrue(cancelledOnce.await(2, TimeUnit.SECONDS))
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
    fun stalledTimerCannotStrandFirstPcmOrStreamGap() {
        val edge = primary.copy(engineCode = "edgetts", isOnline = true)
        val release = CountDownLatch(1)
        val occupied = CountDownLatch(1)
        val cancels = CountDownLatch(2)
        val calls = CopyOnWriteArrayList<String>()
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), cacheEnabled = false,
            timeoutMillis = { _, _ -> 250L }, engineCall = { _, request, sink ->
                calls += request.text
                if (request.text != "silent") {
                    sink.onStart(24_000, 2, 1)
                    sink.onAudio(byteArrayOf(1, 0), 0, 2)
                    if (request.text == "next") sink.onComplete()
                }
                object : SynthesisHandle {
                    override fun cancel() {
                        sink.onAudio(byteArrayOf(2, 0), 0, 2)
                        sink.onComplete()
                        cancels.countDown()
                    }
                }
            })
        try {
            // Block just the timer, independently of the provider cancellation implementation.
            val field = MultiSegmentSynthesizer::class.java.getDeclaredField("deadlines").apply { isAccessible = true }
            (field.get(synth) as java.util.concurrent.ExecutorService).execute {
                occupied.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            assertTrue(occupied.await(2, TimeUnit.SECONDS))
            for (text in listOf("silent", "gap", "next")) {
                val out = Recorder()
                synth.synthesize(listOf(PlannedSegment(PipelineSegment(text, false, edge.systemName), edge)), 1f, 1f, 1f, out,
                    requestId = "diagnostic-$text")
                assertTrue(out.done.await(2, TimeUnit.SECONDS))
                assertEquals(if (text == "next") 0 else SynthesisError.SYNTHESIS_FAILED, out.error)
                assertEquals(if (text == "silent") 0 else 2, out.pcm.size())
            }
            assertTrue(cancels.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("silent", "gap", "next"), calls.toList())
            val events = DiagnosticsLog.entries().filter { it.message.contains("spool-deadline") }
            val gap = events.single { it.message.contains("diagnostic-gap") }.detail.orEmpty()
            assertTrue(gap, gap.contains("pcm-bytes=2") && gap.contains("tail-ms=") && gap.contains("late-ms="))
            val silent = events.single { it.message.contains("diagnostic-silent") }.detail.orEmpty()
            assertTrue(silent, silent.contains("pcm-bytes=0") && !silent.contains("tail-ms="))
        } finally {
            release.countDown()
            synth.shutdown()
        }
    }

    @Test
    fun twoSlowProviderCancellationsDoNotBlockNextScheduledRequest() {
        val scheduler = BackendScheduler()
        val blocked = CountDownLatch(2)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(2)
        val edge = primary.copy(engineCode = "edgetts", isOnline = true)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), cacheEnabled = false,
            timeoutMillis = { len, _ -> if (len == 1) 250L else 3_000L },
            engineCall = { _, request, sink -> scheduler.submit(this, request, sink) { cb ->
                if (request.text == "next") {
                    cb.onStart(24_000, 2, 1)
                    cb.onAudio(byteArrayOf(1, 0), 0, 2)
                    cb.onComplete()
                }
                object : SynthesisHandle {
                    override fun cancel() {
                        if (request.text == "next") return
                        blocked.countDown()
                        release.await(8, TimeUnit.SECONDS)
                        cb.onComplete()
                        completed.countDown()
                    }
                }
            } })
        fun submit(text: String) = Recorder().also { out ->
            synth.synthesize(listOf(PlannedSegment(PipelineSegment(text, false, edge.systemName), edge)), 1f, 1f, 1f, out)
        }
        try {
            for (text in listOf("a", "b")) {
                val silent = submit(text)
                assertTrue(silent.done.await(2, TimeUnit.SECONDS))
                assertEquals(SynthesisError.SYNTHESIS_FAILED, silent.error)
            }
            assertTrue(blocked.await(2, TimeUnit.SECONDS))
            val next = submit("next")
            assertTrue(next.done.await(2, TimeUnit.SECONDS))
            assertEquals(0, next.error)
            assertArrayEquals(byteArrayOf(1, 0), next.pcm.toByteArray())
        } finally {
            release.countDown()
            synth.shutdown()
        }
        assertTrue(completed.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun handleReturnedAfterTimeoutCannotBlockPlanInCancel() {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), timeoutMillis = { _, _ -> 100L },
            engineCall = { _, request, sink ->
                // Force the timeout before the handle exists without relying on thread scheduling.
                while (System.nanoTime() < request.deadlineNanos!!) Thread.sleep(5)
                sink.onComplete()
                object : SynthesisHandle {
                    override fun cancel() {
                        blocked.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }
            })
        try {
            val out = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("late", false, primary.systemName), primary)),
                1f, 1f, 1f, out)
            assertTrue(blocked.await(2, TimeUnit.SECONDS))
            assertTrue(out.done.await(1, TimeUnit.SECONDS))
            assertEquals(SynthesisError.SYNTHESIS_FAILED, out.error)
        } finally {
            release.countDown()
            synth.shutdown()
        }
    }

    @Test
    fun expiredQueueEntryAndRetryDoNotRestartHttpBudget() {
        val calls = CopyOnWriteArrayList<String>()
        val pending = LinkedBlockingQueue<SynthesisListener>()
        val budgets = LinkedBlockingQueue<Long>()
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), retryPolicy = RetryPolicy(3),
            engineCall = { _, request, listener ->
                calls += request.text
                if (request.text == "head") pending.put(listener) else {
                    budgets.put(request.deadlineNanos!!)
                    listener.onError(SynthesisError.NETWORK_FAILED, "offline")
                }
                object : SynthesisHandle { override fun cancel() {} }
            })
        fun submit(text: String, deadline: Long?) = Recorder().also { out ->
            synth.synthesize(listOf(PlannedSegment(PipelineSegment(text, false, primary.systemName), primary)),
                1f, 1f, 1f, out, requestDeadlineNanos = deadline)
        }
        try {
            val head = submit("head", null)
            val first = pending.poll(2, TimeUnit.SECONDS)!!
            val expired = submit("expired", System.nanoTime() + 20_000_000L)
            assertTrue(!expired.done.await(50, TimeUnit.MILLISECONDS))
            first.onStart(24_000, 2, 1)
            first.onAudio(byteArrayOf(1, 0), 0, 2)
            first.onComplete()
            assertTrue(head.done.await(2, TimeUnit.SECONDS))
            assertTrue(expired.done.await(2, TimeUnit.SECONDS))
            assertEquals(SynthesisError.SYNTHESIS_FAILED, expired.error)
            val cap = System.nanoTime() + 200_000_000L
            val short = submit("short", cap)
            assertTrue(short.done.await(2, TimeUnit.SECONDS))
            assertEquals(cap, budgets.remove())
            assertEquals(listOf("head", "short"), calls.toList())
        } finally { synth.shutdown() }
    }

    @Test
    fun cancelledQueuedRequestNeverReachesEngineAfterSilentHeadIsStopped() {
        val edge = primary.copy(engineCode = "edgetts", isOnline = true)
        val calls = CopyOnWriteArrayList<String>()
        val pending = LinkedBlockingQueue<SynthesisListener>()
        val cancelled = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), engineCall = { _, request, listener ->
            calls += request.text
            if (request.text == "head") pending.add(listener) else {
                listener.onStart(24_000, 2, 1)
                listener.onAudio(byteArrayOf(2, 0), 0, 2)
                listener.onComplete()
            }
            object : SynthesisHandle { override fun cancel() { cancelled.countDown() } }
        })
        fun submit(text: String, out: Recorder) = synth.synthesize(
            listOf(PlannedSegment(PipelineSegment(text, false, edge.systemName), edge)), 1f, 1f, 1f, out,
        )
        try {
            val first = Recorder()
            val head = submit("head", first)
            val late = pending.poll(5, TimeUnit.SECONDS)!!
            val skipped = Recorder()
            submit("queued", skipped).cancel()
            val next = Recorder()
            submit("next", next)
            assertEquals(listOf("head"), calls.toList())
            head.cancel()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            late.onStart(24_000, 2, 1)
            late.onAudio(byteArrayOf(1, 0), 0, 2)
            late.onComplete()
            assertTrue(next.done.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("head", "next"), calls.toList())
            assertEquals(0, first.pcm.size() + skipped.pcm.size())
            assertEquals(0, next.error)
            assertArrayEquals(byteArrayOf(2, 0), next.pcm.toByteArray())
        } finally {
            synth.shutdown()
        }
    }

    @Test
    fun silentStreamingPrefetchTimesOutAfterFirstSegmentAndReleasesPlan() {
        val edge = primary.copy(engineCode = "edgetts", isOnline = true)
        val cancelled = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder(), silenceBetweenSegmentsMs = 0,
            timeoutMillis = { length, _ -> if (length == 2) 200L else 5_000L },
            engineCall = { _, request, listener ->
                if (request.text != "bb") {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0), 0, 2)
                    listener.onComplete()
                }
                object : SynthesisHandle {
                    override fun cancel() { if (request.text == "bb") cancelled.countDown() }
                }
            },
        )
        val segments = listOf("a", "bb").map { text ->
            PlannedSegment(PipelineSegment(text, false, edge.systemName, id = text, roleId = text), edge)
        }
        try {
            val out = Recorder()
            synth.synthesize(segments, 1f, 1f, 1f, out, lookahead = true)
            assertTrue(out.done.await(5, TimeUnit.SECONDS))
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(1, 0), out.pcm.toByteArray())
            assertEquals(SynthesisError.SYNTHESIS_FAILED, out.error)
            val next = Recorder()
            synth.synthesize(segments.take(1), 1f, 1f, 1f, next)
            assertTrue(next.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, next.error)
            assertArrayEquals(byteArrayOf(1, 0), next.pcm.toByteArray())
        } finally {
            synth.shutdown()
        }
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

    @Test
    fun retrySetsPreferFreshConnectionAndWakeLeaseReleasesAcrossOutcomes() {
        val freshFlags = CopyOnWriteArrayList<Boolean>()
        val acquires = AtomicInteger()
        val releases = AtomicInteger()
        val activeLeases = AtomicInteger()
        val leaseSeenActive = CopyOnWriteArrayList<Boolean>()
        val hangStarted = CountDownLatch(1)
        val hangCancelled = CountDownLatch(1)
        val allReleased = CountDownLatch(3)
        val wakeLease: () -> AutoCloseable = {
            acquires.incrementAndGet()
            activeLeases.incrementAndGet()
            var closed = false
            AutoCloseable {
                if (!closed) {
                    closed = true
                    activeLeases.decrementAndGet()
                    releases.incrementAndGet()
                    allReleased.countDown()
                }
            }
        }
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder(),
            cacheEnabled = false,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2),
            silenceBetweenSegmentsMs = 0,
            wakeLease = wakeLease,
            engineCall = { _, request, listener ->
                freshFlags += request.preferFreshConnection
                leaseSeenActive += (activeLeases.get() > 0)
                when (request.text) {
                    "retry" -> {
                        if (!request.preferFreshConnection) {
                            listener.onError(SynthesisError.NETWORK_FAILED, "stale socket")
                        } else {
                            listener.onStart(24_000, 2, 1)
                            listener.onAudio(byteArrayOf(3, 0), 0, 2)
                            listener.onComplete()
                        }
                    }
                    "fail" -> listener.onError(SynthesisError.BAD_REQUEST, "terminal")
                    else -> hangStarted.countDown()
                }
                object : SynthesisHandle {
                    override fun cancel() {
                        if (request.text == "hang") hangCancelled.countDown()
                    }
                }
            },
        )
        try {
            val retryOut = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("retry", false, primary.systemName), primary)), 1f, 1f, 1f, retryOut)
            assertTrue(retryOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, retryOut.error)
            assertEquals(listOf(false, true), freshFlags.toList())

            val failOut = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("fail", false, primary.systemName), primary)), 1f, 1f, 1f, failOut)
            assertTrue(failOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(SynthesisError.BAD_REQUEST, failOut.error)

            val cancelOut = Recorder()
            val handle = synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("hang", false, primary.systemName), primary)),
                1f, 1f, 1f, cancelOut,
            )
            assertTrue(hangStarted.await(5, TimeUnit.SECONDS))
            handle.cancel()
            assertTrue(hangCancelled.await(5, TimeUnit.SECONDS))
            assertTrue(allReleased.await(5, TimeUnit.SECONDS))
            assertEquals(3, acquires.get())
            assertEquals(3, releases.get())
            assertEquals(0, activeLeases.get())
            assertTrue(leaseSeenActive.all { it })
        } finally {
            synth.shutdown()
        }
    }
}
