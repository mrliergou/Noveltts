package app.noveltts.engine

import app.noveltts.data.config.ReadingSnapshot
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.PipelineSegment
import app.noveltts.domain.RuleSet
import app.noveltts.domain.SynthesisPlanBuilder
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SynthesizerPrefetchAndBatchTest {
    @get:Rule val temp = TemporaryFolder()

    private val offlineVoice = VoiceDescriptor(
        "voice", "pack", "pack", "fake", "voice", "voice", "voice", "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null,
    )

    private val onlineVoice = VoiceDescriptor(
        "voice", "service", "service", "mimo-tts", "v", "v", "v", "zh-CN",
        -1, true, 24000, 1f, 1f, 1f, "", false, true, null,
        connection = OnlineConnection("https://example.com", "api-key", "/speech"),
    )

    @Test
    fun lookaheadPrefetchesOneSegmentAheadDefersErrorsAndCachesCleanly() {
        val dir = Files.createTempDirectory("prefetch-speech").toFile()
        val calls = CopyOnWriteArrayList<Int>()
        val called = (0 until 5).map { CountDownLatch(1) }
        val failing = HashSet<Int>()
        val synth = MultiSegmentSynthesizer(
            spoolDir = dir.resolve("spool"), cacheDir = dir.resolve("cache"),
            retryPolicy = RetryPolicy(maxAttemptsPerVoice = 1), silenceBetweenSegmentsMs = 0,
            engineCall = { _, request, listener ->
                val idx = request.text.toInt()
                calls += idx
                if (idx in failing) listener.onError(SynthesisError.NETWORK_FAILED, "fail")
                else { listener.onStart(24000, 2, 1); listener.onAudio(byteArrayOf(idx.toByte(), 0), 0, 2); listener.onComplete() }
                called[idx].countDown()
                object : SynthesisHandle { override fun cancel() {} }
            },
        )
        try {
            val playing = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val events = CopyOnWriteArrayList<String>()
            val listener = object : SynthesisListener, SegmentPlaybackListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                    val idx = pcm[offset].toInt()
                    if (idx == 0) { playing.countDown(); release.await(5, TimeUnit.SECONDS) }
                    events += "audio$idx"
                }
                override fun onComplete() { events += "done"; finished.countDown() }
                override fun onError(code: Int, message: String?) { events += "error"; finished.countDown() }
                override fun onPlaybackStart(index: Int) { events += "start$index" }
                override fun onPlaybackComplete(index: Int) { events += "complete$index" }
            }
            val segments = (0 until 4).map { PlannedSegment(PipelineSegment(it.toString(), false, "voice", id = "s$it"), offlineVoice) }
            synth.synthesize(segments, 1f, 1f, 1f, listener, onPlayback = listener, lookahead = true)
            assertTrue(playing.await(5, TimeUnit.SECONDS))
            assertTrue(called[1].await(5, TimeUnit.SECONDS))
            assertFalse(called[2].await(200, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertEquals("done", events.last())
            assertEquals(listOf(0, 1, 2, 3), calls.toList())
            assertTrue(File(dir, "spool").listFiles().orEmpty().isEmpty())
        } finally {
            synth.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlineBatchesMergeCompatibleSentencesPreservePreviewAndRespectBoundaries() {
        fun seg(text: String, id: String = text) = PlannedSegment(PipelineSegment(text, false, onlineVoice.systemName, id = id), onlineVoice)
        val sentences = listOf("甲".repeat(15) + "。", "乙".repeat(15) + "！", "丙".repeat(22) + "？")
        val plan = SynthesisPlanBuilder.build("“${sentences.joinToString("")}”", BuiltInRoleSettings().withVoices("voice", "voice"), RuleSet(), RuleSet(), true, listOf(onlineVoice))
        val requests = CopyOnWriteArrayList<SynthesisRequest>()
        val events = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(1)
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), engineCall = { _, req, listener ->
            requests += req
            listener.onStart(24000, 2, 1); listener.onAudio(byteArrayOf(1, 0), 0, 2); listener.onComplete()
            object : SynthesisHandle { override fun cancel() {} }
        })
        try {
            val cb = object : SynthesisListener, SegmentPlaybackListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { events += "audio" }
                override fun onComplete() { events += "done"; done.countDown() }
                override fun onError(code: Int, message: String?) { events += "error:$code"; done.countDown() }
                override fun onPlaybackStart(index: Int) { error("Expected range") }
                override fun onPlaybackRangeStart(firstIndex: Int, lastIndex: Int) { events += "start:$firstIndex-$lastIndex" }
                override fun onPlaybackComplete(index: Int) { events += "end:$index" }
            }
            synth.synthesize(plan.segments, 1.5f, 1f, .5f, cb, onPlayback = cb, lookahead = true)
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(sentences.joinToString("\n"), requests.single().text)
            assertEquals(listOf("start:0-2", "audio", "end:2", "done"), events.toList())
        } finally {
            synth.shutdown()
        }

        val base = seg("一。", "first")
        for (changed in listOf(
            base.copy(segment = base.segment.copy(roleId = "other")),
            base.copy(segment = base.segment.copy(isDialogue = true)),
            base.copy(segment = base.segment.copy(speechRate = 1.2f)),
            base.copy(voice = onlineVoice.copy(style = "happy")),
            base.copy(useDefaultStandby = true),
        )) {
            assertEquals(2, OnlineSynthesisBatches.build(listOf(base, changed)).size)
        }

        val original = listOf(seg("第一句。", "0"), seg("第二句！", "1"), seg("第三句？", "2"))
        val restored = ReadingSnapshot.decode(ReadingSnapshot.encode(original), listOf(onlineVoice), "voice", "voice")
        assertEquals("第二句！\n第三句？", OnlineSynthesisBatches.build(restored.drop(1)).single().planned.segment.text)
    }
}
