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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun edgeVoice(code: String = "edgetts") = VoiceDescriptor(
        systemName = "noveltts:p:$code:zh-CN-YunxiNeural",
        packId = "p",
        packName = "Edge",
        engineCode = code,
        voiceCode = "zh-CN-YunxiNeural",
        param = "zh-CN-YunxiNeural",
        displayName = "云希",
        localeTag = "zh-CN",
        gender = 1,
        isOnline = true,
        sampleRate = 24_000,
        defaultSpeed = 1f,
        defaultPitch = 1f,
        defaultVolume = 1f,
        description = "",
        licenseRequired = false,
        usable = true,
        modelDirectory = null,
    )

    private val primary = voice("character")
    private val defaultVoice = voice("default")
    private val another = voice("another")

    private class Recorder : SynthesisListener, SegmentPlaybackListener {
        val done = CountDownLatch(1)
        val first = CountDownLatch(1)
        val pcm = ByteArrayOutputStream()
        val completed = CopyOnWriteArrayList<Int>()
        val starts = AtomicInteger()
        val completions = AtomicInteger()
        val errors = AtomicInteger()
        val selectedVoices = CopyOnWriteArrayList<String>()
        val playbackStarts = AtomicInteger()
        @Volatile var onAudioCallback: (() -> Unit)? = null
        var error: Int = 0
        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) { starts.incrementAndGet() }
        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
            this.pcm.write(pcm, offset, length)
            first.countDown()
            onAudioCallback?.invoke()
        }
        override fun onComplete() { completions.incrementAndGet(); done.countDown() }
        override fun onError(code: Int, message: String?) { error = code; errors.incrementAndGet(); done.countDown() }
        override fun onVoiceSelected(index: Int, voice: VoiceDescriptor, fallbackReason: String?) {
            selectedVoices += voice.systemName
        }
        override fun onPlaybackStart(index: Int) { playbackStarts.incrementAndGet() }
        override fun onPlaybackComplete(index: Int) { completed += index }
    }

    private fun edgeResumeEvents(requestId: String) = DiagnosticsLog.entries().filter {
        it.message.contains("请求 $requestId ·") && it.message.contains(" · edge-resume-")
    }

    private fun awaitEdgeResumeEvents(requestId: String, count: Int, timeoutMs: Long = 5_000): List<LogEntry> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val events = edgeResumeEvents(requestId)
            if (events.size >= count || System.nanoTime() >= deadline) return events
            Thread.sleep(10)
        }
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
    fun httpReadyCacheCanFinishDuringUnrelatedStallWithoutStartingAnotherProvider() {
        val dir = temp.newFolder()
        val calls = CopyOnWriteArrayList<String>()
        val pending = LinkedBlockingQueue<SynthesisListener>()
        fun sound(listener: SynthesisListener, value: Int) {
            listener.onStart(24_000, 2, 1)
            listener.onAudio(byteArrayOf(value.toByte(), 0), 0, 2)
            listener.onComplete()
        }
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), cacheDir = dir,
            silenceBetweenSegmentsMs = 1, engineCall = { _, request, listener ->
                calls += request.text
                if (request.text == "slow") pending.put(listener) else sound(listener, calls.size)
                object : SynthesisHandle { override fun cancel() {} }
            })
        fun submit(vararg texts: String, rate: Float = 1f): Recorder = Recorder().also { out ->
            synth.synthesize(texts.map { PlannedSegment(PipelineSegment(it, false, primary.systemName), primary) },
                rate, 1f, 1f, out, incrementalDelivery = false, allowHttpCacheBypass = true,
                requestDeadlineNanos = ElapsedClock.nanos() + TimeUnit.SECONDS.toNanos(10))
        }
        try {
            val prefix = "prefix0123456789"
            val ready = prefix + "A"
            val different = prefix + "B"
            val seed = submit(ready, "end")
            assertTrue(seed.done.await(3, TimeUnit.SECONDS))
            val slow = submit("slow")
            val held = pending.poll(3, TimeUnit.SECONDS)!!
            val follow = submit("slow")
            val partial = submit(ready, different)
            val otherRate = submit(ready, rate = 1.5f)
            val cached = submit(ready, "end")
            assertTrue("fully cached request queued behind upstream", cached.done.await(1, TimeUnit.SECONDS))
            assertArrayEquals(seed.pcm.toByteArray(), cached.pcm.toByteArray())
            assertEquals(52, cached.pcm.size())
            assertFalse(slow.done.await(1, TimeUnit.MILLISECONDS))
            assertEquals(0, partial.pcm.size())
            assertEquals(0, otherRate.pcm.size())
            assertEquals(listOf(ready, "end", "slow"), calls.toList())
            sound(held, 3)
            for (result in listOf(slow, follow, partial, otherRate)) {
                assertTrue(result.done.await(3, TimeUnit.SECONDS))
                assertEquals(0, result.error)
            }
            assertArrayEquals(slow.pcm.toByteArray(), follow.pcm.toByteArray())
            assertEquals(4, partial.pcm.toByteArray()[50].toInt())
            assertEquals(5, otherRate.pcm.toByteArray().first().toInt())
            assertEquals(listOf(ready, "end", "slow", different, ready), calls.toList())
            assertTrue(dir.listFiles().orEmpty().none { app.noveltts.data.cache.ActiveAudioFiles.isProtected(it) })
        } finally { synth.shutdown() }
    }

    @Test
    fun httpCacheCancellationAndRevocationReleaseAllLeasesAndNeverResubmit() {
        val dir = temp.newFolder()
        val valid = AtomicBoolean(true)
        val paid = primary.copy(connection = OnlineConnection(origin = "https://example.invalid", auth = "bearer",
            path = "/tts", method = "POST", fields = emptyMap(), format = "pcm", model = "test", bodyEncoding = "json"))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val calls = AtomicInteger()
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), cacheDir = dir, silenceBetweenSegmentsMs = 0,
            accountCheck = { valid.get() }, engineCall = { _, request, listener ->
                calls.incrementAndGet()
                if (request.text == "slow") started.countDown() else {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0), 0, 2)
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() {} }
            })
        fun submit(out: Recorder, vararg texts: String, progress: SegmentProgressListener? = null) =
            synth.synthesize(texts.map { PlannedSegment(PipelineSegment(it, false, paid.systemName), paid) },
                1f, 1f, 1f, out, onProgress = progress, incrementalDelivery = false,
                allowHttpCacheBypass = true, requestDeadlineNanos = ElapsedClock.nanos() + TimeUnit.SECONDS.toNanos(15))
        try {
            val seed = Recorder()
            submit(seed, "left", "right")
            assertTrue(seed.done.await(3, TimeUnit.SECONDS))
            val head = submit(Recorder(), "slow")
            assertTrue(started.await(3, TimeUnit.SECONDS))
            val cancelled = Recorder()
            val hit = submit(cancelled, "left", "right") { _, _, _ ->
                reading.countDown()
                release.await(3, TimeUnit.SECONDS)
            }
            assertTrue(reading.await(3, TimeUnit.SECONDS))
            assertEquals(2, dir.listFiles().orEmpty().count { app.noveltts.data.cache.ActiveAudioFiles.isProtected(it) })
            hit.cancel()
            release.countDown()
            val revoked = Recorder()
            submit(revoked, "left", "right") { _, _, _ -> valid.set(false) }
            assertTrue(revoked.done.await(3, TimeUnit.SECONDS))
            assertEquals(401, revoked.error)
            assertEquals(0, revoked.pcm.size())
            valid.set(true)
            val retry = Recorder()
            submit(retry, "right")
            assertTrue(retry.done.await(3, TimeUnit.SECONDS))
            assertEquals(0, retry.error)
            assertEquals(0, cancelled.starts.get())
            assertEquals(0, cancelled.pcm.size())
            assertEquals(0, cancelled.completions.get())
            assertEquals(3, calls.get())
            assertTrue(dir.listFiles().orEmpty().none { app.noveltts.data.cache.ActiveAudioFiles.isProtected(it) })
            head.cancel()
        } finally {
            release.countDown()
            synth.shutdown()
        }
    }

    @Test
    fun systemEdgeRetriesOnlyShortenEligibleFreshWaitBeforeAudio() {
        val calls = CopyOnWriteArrayList<SynthesisRequest>()
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), retryPolicy = RetryPolicy(2),
            engineCall = { _, request, listener ->
                calls += request
                if (request.attemptNumber == 1) listener.onError(SynthesisError.NETWORK_FAILED, "reset")
                else {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0), 0, 2)
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() {} }
            })
        fun run(voice: VoiceDescriptor, system: Boolean): List<Boolean> {
            calls.clear()
            val out = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("test", false, voice.systemName), voice)),
                1f, 1f, 1f, out, systemTts = system)
            assertTrue(out.done.await(3, TimeUnit.SECONDS))
            if (voice.requiresAccount) {
                assertEquals(SynthesisError.NETWORK_FAILED, out.error)
            } else {
                assertEquals(listOf(1, 2), calls.map { it.attemptNumber })
                assertEquals(listOf(false, true), calls.map { it.preferFreshConnection })
                assertArrayEquals(byteArrayOf(1, 0), out.pcm.toByteArray())
            }
            return calls.map { it.shortEdgeFirstFrame }
        }
        try {
            assertEquals(listOf(true, false), run(edgeVoice(), true))
            assertEquals(listOf(false, false), run(edgeVoice(), false))
            assertEquals(listOf(false, false), run(primary, true))
            val account = OnlineConnection(origin = "https://example.invalid", auth = "bearer",
                path = "/tts", method = "POST", fields = emptyMap(), format = "pcm", model = "test", bodyEncoding = "json")
            assertEquals(listOf(false), run(edgeVoice().copy(connection = account), true))
        } finally { synth.shutdown() }
    }

    @Test
    fun httpDoesNotWaitForImpossibleBackoffOrStartAnotherAttempt() {
        val calls = AtomicInteger()
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), retryPolicy = RetryPolicy(2),
            engineCall = { _, _, listener ->
                calls.incrementAndGet()
                listener.onError(SynthesisError.NETWORK_FAILED, "reset")
                object : SynthesisHandle { override fun cancel() {} }
            })
        try {
            val out = Recorder()
            val edge = edgeVoice()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("test", false, edge.systemName), edge)),
                1f, 1f, 1f, out, incrementalDelivery = false,
                requestDeadlineNanos = ElapsedClock.nanos() + TimeUnit.MILLISECONDS.toNanos(240))
            assertTrue(out.done.await(3, TimeUnit.SECONDS))
            assertEquals(SynthesisError.RETRY_BUDGET_EXHAUSTED, out.error)
            assertEquals(1, calls.get())
        } finally { synth.shutdown() }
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

    @Test
    fun edgeCompatibleEnginesStreamIncrementallyAndShareEdgeHealthBucket() {
        for (code in listOf("mstrans", "clipchamp")) {
            val voice = VoiceDescriptor(
                systemName = "noveltts:p:$code:zh-CN-XiaoxiaoNeural",
                packId = "p",
                packName = "P",
                engineCode = code,
                voiceCode = "zh-CN-XiaoxiaoNeural",
                param = "zh-CN-XiaoxiaoNeural",
                displayName = "晓晓",
                localeTag = "zh-CN",
                gender = 0,
                isOnline = true,
                sampleRate = 24_000,
                defaultSpeed = 1f,
                defaultPitch = 1f,
                defaultVolume = 1f,
                description = "",
                licenseRequired = false,
                usable = true,
                modelDirectory = null,
            )
            val firstChunkDelivered = CountDownLatch(1)
            val releaseComplete = CountDownLatch(1)
            val done = CountDownLatch(1)
            val synth = MultiSegmentSynthesizer(
                spoolDir = temp.newFolder("spool-$code"),
                silenceBetweenSegmentsMs = 0,
                engineCall = { _, _, listener ->
                    val worker = Thread {
                        listener.onStart(24_000, 2, 1)
                        listener.onAudio(byteArrayOf(1, 0, 2, 0), 0, 4)
                        releaseComplete.await(5, TimeUnit.SECONDS)
                        listener.onAudio(byteArrayOf(3, 0, 4, 0), 0, 4)
                        listener.onComplete()
                    }.apply { start() }
                    object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
                },
            )
            try {
                synth.synthesize(
                    listOf(PlannedSegment(PipelineSegment("流式测试", false, voice.systemName), voice)),
                    1f, 1f, 1f,
                    object : SynthesisListener {
                        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = Unit
                        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                            if (length > 0) firstChunkDelivered.countDown()
                        }
                        override fun onComplete() { done.countDown() }
                        override fun onError(code: Int, message: String?) { done.countDown() }
                    },
                )
                // Audio must reach consumer BEFORE producer finishes (growing-spool streaming).
                assertTrue("$code should deliver incrementally", firstChunkDelivered.await(5, TimeUnit.SECONDS))
                assertEquals(1L, releaseComplete.count)
                releaseComplete.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
            } finally {
                releaseComplete.countDown()
                synth.shutdown()
            }

            EngineHealth.record(code, 0)
            assertEquals(0, EngineHealth.state.value["edgetts"]?.code)
            assertNull(EngineHealth.state.value[code])
        }
    }

    @Test
    fun authenticatedOnlineVoicesUseControlledPersistentCacheAndHonorGates() {
        val baseConnection = app.noveltts.data.voicepack.OnlineConnection(
            origin = "https://api.xiaomimimo.com",
            auth = "bearer",
            path = "/v1/chat/completions",
            method = "POST",
            fields = mapOf("b" to 2, "a" to "x"),
            format = "pcm",
            model = "mimo-v2-tts",
            bodyEncoding = "json",
        )
        fun mimoVoice(
            stamp: String = "pool-stamp-1",
            usable: Boolean = true,
            draftPreview: Boolean = false,
            instruction: String = "温柔一点",
            connection: app.noveltts.data.voicepack.OnlineConnection = baseConnection,
            revision: String = "rev-1",
        ) = VoiceDescriptor(
            systemName = "noveltts:svc-mimo:mimo-tts:default",
            packId = "svc-mimo",
            packName = "小米 MiMo",
            engineCode = "mimo-tts",
            voiceCode = "default",
            param = "default",
            displayName = "MiMo 默认 · 小米 MiMo",
            localeTag = "zh-CN",
            gender = 0,
            isOnline = true,
            sampleRate = 24_000,
            defaultSpeed = 1f,
            defaultPitch = 1f,
            defaultVolume = 1f,
            description = "",
            licenseRequired = false,
            usable = usable,
            modelDirectory = null,
            contentRevision = revision,
            connection = connection,
            accountStamp = stamp,
            providerVoiceId = "default",
            serviceId = "svc-mimo",
            speechInstruction = instruction,
            draftPreview = draftPreview,
        )

        // 协议与凭据隔离：字段键序不同应产出同一指纹；任一关键维度变化须产生不同修订键且不含明文。
        val reorderedFields = baseConnection.copy(fields = mapOf("a" to "x", "b" to 2))
        val revBase = EngineManager.cacheRevisionFor(mimoVoice(), null)
        assertEquals(revBase, EngineManager.cacheRevisionFor(mimoVoice(connection = reorderedFields), null))
        assertFalse(revBase.contains("pool-stamp-1"))
        assertFalse(revBase.contains("温柔一点"))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(stamp = "pool-stamp-2"), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(instruction = "激昂一点"), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(revision = "rev-2"), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(connection = baseConnection.copy(model = "mimo-v3")), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(connection = baseConnection.copy(origin = "https://other.example")), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(connection = baseConnection.copy(path = "/v2/tts")), null))
        assertTrue(revBase != EngineManager.cacheRevisionFor(mimoVoice(connection = baseConnection.copy(fields = mapOf("a" to "y", "b" to 2))), null))

        val cacheDir = temp.newFolder("auth-cache")
        val calls = AtomicInteger(0)
        val accountValid = AtomicBoolean(true)
        val failMidStream = AtomicBoolean(false)
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("auth-spool"),
            cacheDir = cacheDir,
            cacheEnabled = true,
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, _, listener ->
                calls.incrementAndGet()
                listener.onStart(24_000, 2, 1)
                listener.onAudio(ByteArray(8 * 1024) { 7 }, 0, 8 * 1024)
                if (failMidStream.get()) {
                    listener.onError(SynthesisError.NETWORK_FAILED, "中途断流")
                } else {
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() = Unit }
            },
            accountCheck = { accountValid.get() },
        )
        try {
            val v = mimoVoice()
            // 1. 中途断流的残缺音频不得入缓存
            failMidStream.set(true)
            val failed = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)), 1f, 1f, 1f, failed)
            assertTrue(failed.done.await(5, TimeUnit.SECONDS))
            assertEquals(SynthesisError.NETWORK_FAILED, failed.error)
            assertEquals(1, calls.get())

            // 2. 完整合成写入缓存，第二次相同请求零上游调用直接命中
            failMidStream.set(false)
            val first = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)), 1f, 1f, 1f, first)
            assertTrue(first.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, first.error)
            assertEquals(2, calls.get())

            val second = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)), 1f, 1f, 1f, second)
            assertTrue(second.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, second.error)
            assertEquals(2, calls.get())

            // 3. 草稿试听必须绕过缓存
            val draft = mimoVoice(draftPreview = true)
            val draftOut = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, draft.systemName), draft)), 1f, 1f, 1f, draftOut)
            assertTrue(draftOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(3, calls.get())

            // 4. 不可用或账号变更后绝不命中历史缓存
            val disabledOut = Recorder()
            val unusableVoice = mimoVoice(usable = false)
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, unusableVoice.systemName), unusableVoice)), 1f, 1f, 1f, disabledOut)
            assertTrue(disabledOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(4, calls.get())

            accountValid.set(false)
            val revokedOut = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)), 1f, 1f, 1f, revokedOut)
            assertTrue(revokedOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(401, revokedOut.error)
            assertEquals(5, calls.get())

            // 5. 缓存流式回放期间触发凭据变更立即 401 中断
            accountValid.set(true)
            val midRevoke = CountDownLatch(1)
            val midErr = AtomicInteger(0)
            synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)),
                1f, 1f, 1f,
                object : SynthesisListener {
                    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = Unit
                    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                        accountValid.set(false)
                        app.noveltts.data.voicepack.VoicePackEvents.invalidate()
                    }
                    override fun onComplete() { midRevoke.countDown() }
                    override fun onError(code: Int, message: String?) { midErr.set(code); midRevoke.countDown() }
                },
            )
            assertTrue(midRevoke.await(5, TimeUnit.SECONDS))
            assertEquals(401, midErr.get())
            assertEquals(5, calls.get())

            // 6. 关闭全局缓存开关后，即使命中同键缓存也不读缓存、重新走上游
            accountValid.set(true)
            synth.configureCache(enabled = false, maxMb = 32)
            val bypassedOut = Recorder()
            synth.synthesize(listOf(PlannedSegment(PipelineSegment("断流句子", false, v.systemName), v)), 1f, 1f, 1f, bypassedOut)
            assertTrue(bypassedOut.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, bypassedOut.error)
            assertEquals(6, calls.get())
        } finally {
            synth.shutdown()
        }
    }

    @Test
    fun nonIncrementalDeliveryRetriesMidStreamFailureWithFreshConnection() {
        val edgeVoice = VoiceDescriptor(
            systemName = "noveltts:p:edgetts:zh-CN-YunxiNeural",
            packId = "p",
            packName = "Edge",
            engineCode = "edgetts",
            voiceCode = "zh-CN-YunxiNeural",
            param = "zh-CN-YunxiNeural",
            displayName = "云希",
            localeTag = "zh-CN",
            gender = 1,
            isOnline = true,
            sampleRate = 24_000,
            defaultSpeed = 1f,
            defaultPitch = 1f,
            defaultVolume = 1f,
            description = "",
            licenseRequired = false,
            usable = true,
            modelDirectory = null,
        )
        val freshFlags = CopyOnWriteArrayList<Boolean>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("http-spool"),
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                freshFlags += request.preferFreshConnection
                listener.onStart(24_000, 2, 1)
                if (freshFlags.size == 1) {
                    // 首块已产出，但流中途断连：HTTP 整段缓冲模式尚未向客户端写字节，应原地换新连重试。
                    listener.onAudio(byteArrayOf(1, 0, 2, 0), 0, 4)
                    listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                } else {
                    listener.onAudio(byteArrayOf(9, 0, 8, 0, 7, 0, 6, 0), 0, 8)
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() = Unit }
            },
        )
        try {
            val out = Recorder()
            synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("转发整句缓冲重试", false, edgeVoice.systemName), edgeVoice)),
                1f, 1f, 1f,
                out,
                incrementalDelivery = false,
            )
            assertTrue(out.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, out.error)
            assertEquals(listOf(false, true), freshFlags.toList())
            assertEquals(8, out.pcm.size())
        } finally {
            synth.shutdown()
        }
    }

    @Test
    fun httpBufferedUnauthenticatedEdgeShortensOnlyWhenSameVoiceRetryRemains() {
        val edgeVoice = VoiceDescriptor(
            systemName = "noveltts:p:edgetts:zh-CN-YunxiNeural",
            packId = "p", packName = "Edge", engineCode = "edgetts",
            voiceCode = "zh-CN-YunxiNeural", param = "zh-CN-YunxiNeural", displayName = "云希",
            localeTag = "zh-CN", gender = 1, isOnline = true, sampleRate = 24_000,
            defaultSpeed = 1f, defaultPitch = 1f, defaultVolume = 1f, description = "",
            licenseRequired = false, usable = true, modelDirectory = null,
        )
        val shortLimits = CopyOnWriteArrayList<Boolean>()
        val freshFlags = CopyOnWriteArrayList<Boolean>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("http-edge-first-frame"),
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                shortLimits += request.shortEdgeFirstFrame
                freshFlags += request.preferFreshConnection
                if (freshFlags.size == 1) listener.onError(SynthesisError.NETWORK_FAILED, "injected")
                else {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0), 0, 2)
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() = Unit }
            },
        )
        try {
            val out = Recorder()
            synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("HTTP 转发", false, edgeVoice.systemName), edgeVoice)),
                1f, 1f, 1f, out,
                requestDeadlineNanos = ElapsedClock.nanos() + TimeUnit.SECONDS.toNanos(30),
                incrementalDelivery = false,
            )
            assertTrue(out.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, out.error)
            assertEquals(listOf(true, false), shortLimits.toList())
            assertEquals(listOf(false, true), freshFlags.toList())
        } finally {
            synth.shutdown()
        }
    }

    @Test
    fun edgeCompatibleIncrementalStreamResumesAfterDeliveredPrefixWithoutReplay() {
        // 跨越 4 KiB 读取块，确保续传偏移计算不受分块边界影响。
        val prefix = ByteArray(5_000) { (it % 251).toByte() }
        val suffix = byteArrayOf(4, 0, 5, 0, 6, 0)
        val full = prefix + suffix
        for (code in listOf("edgetts", "mstrans", "clipchamp")) {
            val edge = edgeVoice(code)
            val body = "Edge 续传正文-$code-不应写日志"
            val requestId = "edge-resume-success-$code"
            val calls = AtomicInteger()
            val voices = CopyOnWriteArrayList<String>()
            val fresh = CopyOnWriteArrayList<Boolean>()
            val shortFlags = CopyOnWriteArrayList<Boolean>()
            val prefixDelivered = CountDownLatch(1)
            val workers = CopyOnWriteArrayList<Thread>()
            val resumeSpoolDir = temp.newFolder("edge-resume-$code")
            val synth = MultiSegmentSynthesizer(
                spoolDir = resumeSpoolDir,
                cacheEnabled = false,
                retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2, allowStandbyVoice = false),
                silenceBetweenSegmentsMs = 0,
                engineCall = { voice, request, listener ->
                    val call = calls.incrementAndGet()
                    voices += voice.systemName
                    fresh += request.preferFreshConnection
                    shortFlags += request.shortEdgeFirstFrame
                    val worker = Thread {
                        listener.onStart(24_000, 2, 1)
                        if (call == 1) {
                            listener.onAudio(prefix, 0, prefix.size)
                            prefixDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                        } else {
                            listener.onAudio(prefix, 0, prefix.size)
                            listener.onAudio(suffix, 0, suffix.size)
                            listener.onComplete()
                        }
                    }.apply { isDaemon = true; start() }
                    workers += worker
                    object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
                },
            )
            try {
                val out = Recorder()
                out.onAudioCallback = { prefixDelivered.countDown() }
                synth.synthesize(
                    listOf(PlannedSegment(PipelineSegment(body, false, edge.systemName, id = "edge-$code"), edge)),
                    1f, 1f, 1f, out,
                    onPlayback = out,
                    requestId = requestId,
                )
                assertTrue(out.done.await(5, TimeUnit.SECONDS))
                assertEquals(0, out.error)
                assertEquals(1, out.completions.get())
                assertEquals(0, out.errors.get())
                assertEquals(1, out.starts.get())
                assertEquals(listOf(edge.systemName), out.selectedVoices.toList())
                assertEquals(1, out.playbackStarts.get())
                assertEquals(listOf(edge.systemName, edge.systemName), voices.toList())
                assertEquals(listOf(false, true), fresh.toList())
                assertEquals(listOf(false, false), shortFlags.toList())
                assertArrayEquals(full, out.pcm.toByteArray())

                val events = edgeResumeEvents(requestId)
                val start = events.single { it.message.endsWith(" · edge-resume-start") }
                assertEquals(
                    "attempt=2 resume-from-bytes=5000 delivered-bytes=5000 code=-8 reason=network-failed",
                    start.detail,
                )
                val success = events.single { it.message.endsWith(" · edge-resume-success") }
                assertEquals("attempt=2 skipped-bytes=5000 appended-bytes=6", success.detail)
                assertEquals(2, events.size)
                assertTrue(
                    DiagnosticsLog.entries()
                        .filter { it.message.contains("请求 $requestId ·") }
                        .none { it.message.contains(body) || it.detail.orEmpty().contains(body) },
                )
            } finally {
                prefixDelivered.countDown()
                workers.forEach { it.interrupt() }
                synth.shutdown()
            }
            assertTrue("续传结束后 spool 目录应清空", resumeSpoolDir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun edgeGrowingResumeAccumulatesOffsetsAcrossTwoResumes() {
        val edge = edgeVoice()
        val prefix = byteArrayOf(1, 0, 2, 0)
        val middle = byteArrayOf(3, 0, 4, 0)
        val suffix = byteArrayOf(5, 0, 6, 0)
        val full = prefix + middle + suffix
        val body = "Edge 连续续传正文-不应写日志"
        val requestId = "edge-resume-double"
        val calls = AtomicInteger()
        val fresh = CopyOnWriteArrayList<Boolean>()
        val prefixDelivered = CountDownLatch(1)
        val middleDelivered = CountDownLatch(1)
        val workers = CopyOnWriteArrayList<Thread>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("edge-resume-double"),
            cacheEnabled = false,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                val call = calls.incrementAndGet()
                fresh += request.preferFreshConnection
                val worker = Thread {
                    listener.onStart(24_000, 2, 1)
                    when (call) {
                        1 -> {
                            listener.onAudio(prefix, 0, prefix.size)
                            prefixDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                        }
                        2 -> {
                            listener.onAudio(prefix, 0, prefix.size)
                            listener.onAudio(middle, 0, middle.size)
                            middleDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流再次中途停顿超时")
                        }
                        else -> {
                            listener.onAudio(prefix, 0, prefix.size)
                            listener.onAudio(middle, 0, middle.size)
                            listener.onAudio(suffix, 0, suffix.size)
                            listener.onComplete()
                        }
                    }
                }.apply { isDaemon = true; start() }
                workers += worker
                object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
            },
        )
        try {
            val out = Recorder()
            out.onAudioCallback = {
                val delivered = out.pcm.size()
                if (delivered >= prefix.size) prefixDelivered.countDown()
                if (delivered >= prefix.size + middle.size) middleDelivered.countDown()
            }
            synth.synthesize(
                listOf(PlannedSegment(PipelineSegment(body, false, edge.systemName, id = "edge-double"), edge)),
                1f, 1f, 1f, out,
                requestId = requestId,
            )
            assertTrue(out.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, out.error)
            assertEquals(1, out.completions.get())
            assertEquals(0, out.errors.get())
            assertEquals(3, calls.get())
            assertEquals(listOf(false, true, true), fresh.toList())
            assertArrayEquals(full, out.pcm.toByteArray())

            val events = edgeResumeEvents(requestId)
            assertEquals(
                listOf("edge-resume-start", "edge-resume-start", "edge-resume-success"),
                events.map { it.message.substringAfterLast(" · ") },
            )
            assertEquals(
                "attempt=2 resume-from-bytes=4 delivered-bytes=4 code=-8 reason=network-failed",
                events[0].detail,
            )
            assertEquals(
                "attempt=3 resume-from-bytes=8 delivered-bytes=8 code=-8 reason=network-failed",
                events[1].detail,
            )
            assertEquals("attempt=3 skipped-bytes=8 appended-bytes=4", events[2].detail)
            assertTrue(
                DiagnosticsLog.entries()
                    .filter { it.message.contains("请求 $requestId ·") }
                    .none { it.message.contains(body) || it.detail.orEmpty().contains(body) },
            )
        } finally {
            prefixDelivered.countDown()
            middleDelivered.countDown()
            workers.forEach { it.interrupt() }
            synth.shutdown()
        }
    }

    @Test
    fun edgeGrowingResumeFailureBeforeDeliveredOffsetFailsOnceWithoutStandby() {
        val prefix = byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)
        for (completeShort in listOf(false, true)) {
            val edge = edgeVoice()
            val body = "Edge 续传失败正文-$completeShort-不应写日志"
            val requestId = "edge-resume-fail-$completeShort"
            val calls = CopyOnWriteArrayList<String>()
            val prefixDelivered = CountDownLatch(1)
            val workers = CopyOnWriteArrayList<Thread>()
            val synth = MultiSegmentSynthesizer(
                spoolDir = temp.newFolder("edge-resume-fail-$completeShort"),
                cacheEnabled = false,
                retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2, allowStandbyVoice = true),
                silenceBetweenSegmentsMs = 0,
                engineCall = { voice, _, listener ->
                    calls += voice.systemName
                    val call = calls.size
                    val worker = Thread {
                        listener.onStart(24_000, 2, 1)
                        if (call == 1) {
                            listener.onAudio(prefix, 0, prefix.size)
                            prefixDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                        } else {
                            listener.onAudio(prefix, 0, 2)
                            if (completeShort) listener.onComplete()
                            else listener.onError(SynthesisError.NETWORK_FAILED, "续传在偏移前结束")
                        }
                    }.apply { isDaemon = true; start() }
                    workers += worker
                    object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
                },
            )
            try {
                val out = Recorder()
                out.onAudioCallback = { prefixDelivered.countDown() }
                synth.synthesize(
                    listOf(
                        PlannedSegment(
                            PipelineSegment(body, false, edge.systemName, id = "edge-fail-$completeShort"),
                            edge,
                            standbyVoice = another,
                            useDefaultStandby = true,
                        ),
                    ),
                    1f, 1f, 1f, out,
                    requestId = requestId,
                )
                assertTrue(out.done.await(5, TimeUnit.SECONDS))
                assertEquals(
                    if (completeShort) SynthesisError.SYNTHESIS_FAILED else SynthesisError.NETWORK_FAILED,
                    out.error,
                )
                assertEquals(1, out.errors.get())
                assertEquals(0, out.completions.get())
                assertEquals(1, out.starts.get())
                assertEquals(listOf(edge.systemName, edge.systemName), calls.toList())
                assertArrayEquals(prefix, out.pcm.toByteArray())

                val events = edgeResumeEvents(requestId)
                val start = events.single { it.message.endsWith(" · edge-resume-start") }
                assertEquals(
                    "attempt=2 resume-from-bytes=8 delivered-bytes=8 code=-8 reason=network-failed",
                    start.detail,
                )
                val fail = events.single { it.message.endsWith(" · edge-resume-fail") }
                val expectedCode = if (completeShort) SynthesisError.SYNTHESIS_FAILED else SynthesisError.NETWORK_FAILED
                val expectedReason = if (completeShort) "short-audio" else "network-failed"
                assertEquals(
                    "attempt=2 delivered-bytes=8 code=$expectedCode reason=$expectedReason",
                    fail.detail,
                )
                assertEquals(2, events.size)
                assertTrue(
                    DiagnosticsLog.entries()
                        .filter { it.message.contains("请求 $requestId ·") }
                        .none { it.message.contains(body) || it.detail.orEmpty().contains(body) },
                )
            } finally {
                prefixDelivered.countDown()
                workers.forEach { it.interrupt() }
                synth.shutdown()
            }
        }
    }

    @Test
    fun edgeGrowingResumeRespectsRetryPolicyFatalErrorsAndEdgeCompatibility() {
        fun runCase(
            voice: VoiceDescriptor,
            policy: RetryPolicy,
            secondCode: Int? = null,
        ): Pair<List<String>, Recorder> {
            val prefix = byteArrayOf(1, 0, 2, 0)
            val calls = CopyOnWriteArrayList<String>()
            val prefixDelivered = CountDownLatch(1)
            val workers = CopyOnWriteArrayList<Thread>()
            val synth = MultiSegmentSynthesizer(
                spoolDir = temp.newFolder(),
                cacheEnabled = false,
                retryPolicy = policy,
                silenceBetweenSegmentsMs = 0,
                engineCall = { calledVoice, _, listener ->
                    calls += calledVoice.systemName
                    val call = calls.size
                    val worker = Thread {
                        listener.onStart(24_000, 2, 1)
                        if (call == 1) {
                            listener.onAudio(prefix, 0, prefix.size)
                            prefixDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                        } else if (secondCode != null) {
                            listener.onError(secondCode, "second attempt fatal")
                        } else {
                            listener.onAudio(prefix, 0, prefix.size)
                            listener.onComplete()
                        }
                    }.apply { isDaemon = true; start() }
                    workers += worker
                    object : SynthesisHandle { override fun cancel() { worker.interrupt() } }
                },
            )
            try {
                val out = Recorder()
                out.onAudioCallback = { prefixDelivered.countDown() }
                synth.synthesize(
                    listOf(PlannedSegment(PipelineSegment("Edge 策略", false, voice.systemName, id = "edge-policy"), voice)),
                    1f, 1f, 1f, out,
                )
                assertTrue(out.done.await(5, TimeUnit.SECONDS))
                return calls.toList() to out
            } finally {
                prefixDelivered.countDown()
                workers.forEach { it.interrupt() }
                synth.shutdown()
            }
        }

        val edge = edgeVoice()
        val (noRetryCalls, noRetryOut) = runCase(edge, RetryPolicy(maxAttemptsPerVoice = 1, allowStandbyVoice = true))
        assertEquals(listOf(edge.systemName), noRetryCalls)
        assertEquals(SynthesisError.NETWORK_FAILED, noRetryOut.error)
        assertEquals(1, noRetryOut.errors.get())

        val (transientOffCalls, transientOffOut) = runCase(
            edge,
            RetryPolicy(maxAttemptsPerVoice = 2, retryTransientErrors = false, allowStandbyVoice = true),
        )
        assertEquals(listOf(edge.systemName), transientOffCalls)
        assertEquals(SynthesisError.NETWORK_FAILED, transientOffOut.error)
        assertEquals(1, transientOffOut.errors.get())

        for (fatalCode in listOf(401, 403)) {
            val (fatalCalls, fatalOut) = runCase(
                edge,
                RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = true),
                secondCode = fatalCode,
            )
            assertEquals(listOf(edge.systemName, edge.systemName), fatalCalls)
            assertEquals(fatalCode, fatalOut.error)
            assertEquals(1, fatalOut.errors.get())
            assertEquals(0, fatalOut.completions.get())
        }

        val streamingNonEdge = primary.copy(
            engineCode = "huoshan",
            isOnline = true,
            connection = app.noveltts.data.voicepack.OnlinePack.huoshan,
        )
        val (nonEdgeCalls, nonEdgeOut) = runCase(
            streamingNonEdge,
            RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = false),
        )
        assertEquals(listOf(streamingNonEdge.systemName), nonEdgeCalls)
        assertEquals(SynthesisError.NETWORK_FAILED, nonEdgeOut.error)
        assertEquals(1, nonEdgeOut.errors.get())
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), nonEdgeOut.pcm.toByteArray())
    }

    @Test
    fun cancellingDuringEdgeGrowingResumeStopsWithoutTerminalError() {
        val edge = edgeVoice()
        val prefix = byteArrayOf(1, 0, 2, 0)
        val prefixDelivered = CountDownLatch(1)
        val resumeStarted = CountDownLatch(1)
        val releaseResume = CountDownLatch(1)
        val calls = AtomicInteger()
        val voices = CopyOnWriteArrayList<String>()
        val fresh = CopyOnWriteArrayList<Boolean>()
        val workers = CopyOnWriteArrayList<Thread>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("edge-resume-cancel"),
            cacheEnabled = false,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            engineCall = { voice, request, listener ->
                val call = calls.incrementAndGet()
                voices += voice.systemName
                fresh += request.preferFreshConnection
                val worker = Thread {
                    listener.onStart(24_000, 2, 1)
                    if (call == 1) {
                        listener.onAudio(prefix, 0, prefix.size)
                        prefixDelivered.await(5, TimeUnit.SECONDS)
                        listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                    } else {
                        listener.onAudio(prefix, 0, prefix.size)
                        resumeStarted.countDown()
                        try {
                            releaseResume.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                        }
                    }
                }.apply { isDaemon = true; start() }
                workers += worker
                object : SynthesisHandle {
                    override fun cancel() {
                        releaseResume.countDown()
                        worker.interrupt()
                    }
                }
            },
        )
        try {
            val out = Recorder()
            out.onAudioCallback = { prefixDelivered.countDown() }
            val handle = synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("Edge 取消续传", false, edge.systemName, id = "edge-cancel"), edge)),
                1f, 1f, 1f, out,
                requestId = "edge-resume-cancel",
            )
            assertTrue(resumeStarted.await(5, TimeUnit.SECONDS))
            val started = awaitEdgeResumeEvents("edge-resume-cancel", 1)
            assertEquals(1, started.size)
            handle.cancel()
            assertFalse(out.done.await(300, TimeUnit.MILLISECONDS))
            assertEquals(0, out.error)
            assertEquals(0, out.completions.get())
            assertEquals(0, out.errors.get())
            assertEquals(2, calls.get())
            assertEquals(listOf(edge.systemName, edge.systemName), voices.toList())
            assertEquals(listOf(false, true), fresh.toList())
            assertArrayEquals(prefix, out.pcm.toByteArray())
            val events = edgeResumeEvents("edge-resume-cancel")
            assertEquals(
                listOf("edge-resume-start"),
                events.map { it.message.substringAfterLast(" · ") },
            )
            assertEquals(
                "attempt=2 resume-from-bytes=4 delivered-bytes=4 code=-8 reason=network-failed",
                events.single().detail,
            )
        } finally {
            prefixDelivered.countDown()
            releaseResume.countDown()
            workers.forEach { it.interrupt() }
            synth.shutdown()
        }
    }

    @Test
    fun edgeGrowingResumeHonorsOriginalRequestDeadline() {
        val edge = edgeVoice()
        val prefix = byteArrayOf(1, 0, 2, 0)
        val prefixDelivered = CountDownLatch(1)
        val resumeStarted = CountDownLatch(1)
        val releaseResume = CountDownLatch(1)
        val calls = AtomicInteger()
        val deadlines = CopyOnWriteArrayList<Long>()
        val workers = CopyOnWriteArrayList<Thread>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("edge-resume-deadline"),
            cacheEnabled = false,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            timeoutMillis = { _, _ -> 60_000L },
            engineCall = { _, request, listener ->
                deadlines += request.deadlineNanos!!
                val call = calls.incrementAndGet()
                val worker = Thread {
                    listener.onStart(24_000, 2, 1)
                    if (call == 1) {
                        listener.onAudio(prefix, 0, prefix.size)
                        prefixDelivered.await(5, TimeUnit.SECONDS)
                        listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                    } else {
                        listener.onAudio(prefix, 0, prefix.size)
                        resumeStarted.countDown()
                        try {
                            releaseResume.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                        }
                    }
                }.apply { isDaemon = true; start() }
                workers += worker
                object : SynthesisHandle {
                    override fun cancel() {
                        releaseResume.countDown()
                        worker.interrupt()
                    }
                }
            },
        )
        val deadline = ElapsedClock.nanos() + TimeUnit.SECONDS.toNanos(2)
        try {
            val out = Recorder()
            out.onAudioCallback = { prefixDelivered.countDown() }
            synth.synthesize(
                listOf(PlannedSegment(PipelineSegment("Edge 截止续传", false, edge.systemName, id = "edge-deadline"), edge)),
                1f, 1f, 1f, out,
                requestId = "edge-resume-deadline",
                requestDeadlineNanos = deadline,
            )
            assertTrue(resumeStarted.await(5, TimeUnit.SECONDS))
            assertTrue(out.done.await(5, TimeUnit.SECONDS))
            assertEquals(SynthesisError.SYNTHESIS_FAILED, out.error)
            assertEquals(1, out.errors.get())
            assertEquals(0, out.completions.get())
            assertEquals(2, calls.get())
            assertEquals(listOf(deadline, deadline), deadlines.toList())
            assertArrayEquals(prefix, out.pcm.toByteArray())
            val events = edgeResumeEvents("edge-resume-deadline")
            assertEquals(
                listOf("edge-resume-start", "edge-resume-fail"),
                events.map { it.message.substringAfterLast(" · ") },
            )
            assertEquals(
                "attempt=2 resume-from-bytes=4 delivered-bytes=4 code=-8 reason=network-failed",
                events.first().detail,
            )
            assertEquals("attempt=2 delivered-bytes=4 code=-4 reason=timeout", events.last().detail)
        } finally {
            prefixDelivered.countDown()
            releaseResume.countDown()
            workers.forEach { it.interrupt() }
            synth.shutdown()
        }
    }

    @Test
    fun edgeGrowingResumeSkipsCacheWhileNormalIncrementalStreamingStillCaches() {
        val edge = edgeVoice()
        val prefix = byteArrayOf(7, 0, 8, 0)
        val suffix = byteArrayOf(9, 0, 10, 0)
        val full = prefix + suffix
        val normal = byteArrayOf(11, 0, 12, 0)
        val resumeBody = "Edge 缓存续传正文-不应写日志"
        val root = temp.newFolder("edge-resume-cache")
        val resumeCalls = AtomicInteger()
        val normalCalls = AtomicInteger()
        val prefixDelivered = CountDownLatch(1)
        val workers = CopyOnWriteArrayList<Thread>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = root.resolve("spool"),
            cacheDir = root.resolve("cache"),
            cacheEnabled = true,
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 2, allowStandbyVoice = false),
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                if (request.text == "normal") {
                    normalCalls.incrementAndGet()
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(normal, 0, normal.size)
                    listener.onComplete()
                } else {
                    val call = resumeCalls.incrementAndGet()
                    if (call == 1) {
                        val worker = Thread {
                            listener.onStart(24_000, 2, 1)
                            listener.onAudio(prefix, 0, prefix.size)
                            prefixDelivered.await(5, TimeUnit.SECONDS)
                            listener.onError(SynthesisError.NETWORK_FAILED, "Edge 音频流中途停顿超时")
                        }.apply { isDaemon = true; start() }
                        workers += worker
                    } else {
                        listener.onStart(24_000, 2, 1)
                        listener.onAudio(prefix, 0, prefix.size)
                        listener.onAudio(suffix, 0, suffix.size)
                        listener.onComplete()
                    }
                }
                object : SynthesisHandle { override fun cancel() = Unit }
            },
        )
        try {
            val resumeSegment = listOf(
                PlannedSegment(PipelineSegment(resumeBody, false, edge.systemName, id = "edge-cache-resume"), edge),
            )
            val first = Recorder()
            first.onAudioCallback = { prefixDelivered.countDown() }
            synth.synthesize(resumeSegment, 1f, 1f, 1f, first, requestId = "edge-resume-cache-first")
            assertTrue(first.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, first.error)
            assertArrayEquals(full, first.pcm.toByteArray())
            assertEquals(2, resumeCalls.get())

            val firstEvents = edgeResumeEvents("edge-resume-cache-first")
            val firstStart = firstEvents.single { it.message.endsWith(" · edge-resume-start") }
            assertEquals(
                "attempt=2 resume-from-bytes=4 delivered-bytes=4 code=-8 reason=network-failed",
                firstStart.detail,
            )
            val firstSuccess = firstEvents.single { it.message.endsWith(" · edge-resume-success") }
            assertEquals("attempt=2 skipped-bytes=4 appended-bytes=4", firstSuccess.detail)
            val firstCacheSkip = firstEvents.single { it.message.endsWith(" · edge-resume-cache-skip") }
            assertEquals("attempt=2 delivered-bytes=8 reason=resumed", firstCacheSkip.detail)
            assertEquals(3, firstEvents.size)

            val second = Recorder()
            synth.synthesize(resumeSegment, 1f, 1f, 1f, second, requestId = "edge-resume-cache-second")
            assertTrue(second.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, second.error)
            assertArrayEquals(full, second.pcm.toByteArray())
            assertEquals(3, resumeCalls.get())

            val secondEvents = edgeResumeEvents("edge-resume-cache-second")
            assertTrue("第二次请求直接成功，不应记录续传事件", secondEvents.isEmpty())
            val resumeRequestEvents = DiagnosticsLog.entries().filter {
                it.message.contains("请求 edge-resume-cache-first ·") ||
                    it.message.contains("请求 edge-resume-cache-second ·")
            }
            assertTrue(
                resumeRequestEvents.none {
                    it.message.contains(resumeBody) || it.detail.orEmpty().contains(resumeBody)
                },
            )

            val normalSegment = listOf(
                PlannedSegment(PipelineSegment("normal", false, edge.systemName, id = "edge-cache-normal"), edge),
            )
            val normalFirst = Recorder()
            synth.synthesize(normalSegment, 1f, 1f, 1f, normalFirst, requestId = "edge-normal-cache-first")
            assertTrue(normalFirst.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, normalFirst.error)
            assertArrayEquals(normal, normalFirst.pcm.toByteArray())
            assertEquals(1, normalCalls.get())

            val normalSecond = Recorder()
            synth.synthesize(normalSegment, 1f, 1f, 1f, normalSecond, requestId = "edge-normal-cache-second")
            assertTrue(normalSecond.done.await(5, TimeUnit.SECONDS))
            assertEquals(0, normalSecond.error)
            assertArrayEquals(normal, normalSecond.pcm.toByteArray())
            assertEquals(1, normalCalls.get())

            val normalEvents = edgeResumeEvents("edge-normal-cache-first") +
                edgeResumeEvents("edge-normal-cache-second")
            assertTrue("正常流式与普通缓存命中不应记录续传事件", normalEvents.isEmpty())
        } finally {
            prefixDelivered.countDown()
            workers.forEach { it.interrupt() }
            synth.shutdown()
        }
    }

    @Test
    fun cancellingDuringPrefetchWaitDoesNotReportPlanThreadError() {
        val seg1Started = CountDownLatch(1)
        val seg2Entered = CountDownLatch(1)
        val releaseSeg1 = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(
            spoolDir = temp.newFolder("cancel-prefetch"),
            silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                if (request.text == "第一段") {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(1, 0, 2, 0), 0, 4)
                    seg1Started.countDown()
                    releaseSeg1.await(5, TimeUnit.SECONDS)
                    listener.onComplete()
                    object : SynthesisHandle { override fun cancel() { releaseSeg1.countDown() } }
                } else {
                    seg2Entered.countDown()
                    object : SynthesisHandle {
                        override fun cancel() {
                            listener.onError(SynthesisError.CANCELLED, "cancelled")
                        }
                    }
                }
            },
        )
        try {
            val out = Recorder()
            val handle = synth.synthesize(
                listOf(
                    PlannedSegment(PipelineSegment("第一段", false, primary.systemName), primary),
                    PlannedSegment(PipelineSegment("第二段", false, primary.systemName), primary),
                ),
                1f, 1f, 1f,
                out,
                lookahead = true,
            )
            assertTrue(seg1Started.await(5, TimeUnit.SECONDS))
            releaseSeg1.countDown()
            assertTrue(seg2Entered.await(5, TimeUnit.SECONDS))
            handle.cancel()
            // 取消路径不得向 listener 报告计划线程异常，也不得阻塞。
            assertFalse(out.done.await(300, TimeUnit.MILLISECONDS))
            assertEquals(0, out.error)
        } finally {
            synth.shutdown()
        }
    }
}
