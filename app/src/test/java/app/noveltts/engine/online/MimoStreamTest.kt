package app.noveltts.engine.online

import app.noveltts.engine.RequestTiming
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.SynthesisError
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.*

class MimoStreamTest {
    private val pcm = ByteArray(24000) { (it * 13).toByte() }
    private fun event(bytes: ByteArray) = "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"${Base64.getEncoder().encodeToString(bytes)}\"}},\"finish_reason\":null}]}\n\n"
    private val finish = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: {\"choices\":[],\"usage\":{\"total_tokens\":123}}\n\ndata: [DONE]\n\n"
    private fun decode(text: String, sink: (ByteArray) -> Unit = {}): Long =
        text.toResponseBody("text/event-stream".toMediaType()).use {
            MimoStream.decode(it, RequestTiming("fixture", "0"), {}, sink)
        }

    @Test fun metadataAudioFinishAndUsageAreDecoded() {
        val out = ByteArrayOutputStream()
        assertEquals(123L, decode(": keepalive\r\n\r\ndata: {\"choices\":[]}\n\n" + event(pcm) + finish) { out.write(it) })
        assertArrayEquals(pcm, out.toByteArray())
    }

    @Test fun missingFinishAndBadAudioFailWithoutSuccess() {
        for (text in listOf(event(pcm), "data: [DONE]\n\n", event(byteArrayOf(1)) + finish,
            "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"???\"}}}]}\n\n" + finish,
            event(pcm) + finish.replace("stop", "length"))) {
            try { decode(text); fail("accepted incomplete stream") } catch (e: MimoSpeech.Failure) {
                assertTrue(e.code in listOf(SynthesisError.UNSUPPORTED_AUDIO, SynthesisError.BAD_REQUEST))
            }
        }
    }

    @Test fun oversizedEventIsRejectedBeforeJsonAllocation() {
        try { decode("data: " + "x".repeat(1024 * 1024 + 1)); fail() }
        catch (_: ResourceLimitException) {}
    }

    private fun speed(pcm: ByteArray, rate: Float, chunk: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val stream = PcmSpeedProcessor.Stream(rate, 1f, {}, out::write)
        for (offset in pcm.indices step chunk) stream.append(pcm.copyOfRange(offset, minOf(pcm.size, offset + chunk)))
        stream.finish()
        return out.toByteArray()
    }

    @Test fun speedOutputIsIndependentOfNetworkChunkBoundaries() {
        for (rate in listOf(0.25f, 0.5f, 0.9f, 1f, 1.3f, 2f, 4f)) {
            val expected = speed(pcm, rate, pcm.size)
            for (chunk in listOf(2, 158, 4096)) assertArrayEquals("rate=$rate chunk=$chunk", expected, speed(pcm, rate, chunk))
            assertEquals((pcm.size / 2 / rate).roundToInt() * 2, expected.size)
        }
    }

    @Test fun shortStreamsAtFastRateNeverEmitBeyondFinalLength() {
        for (count in listOf(20, 719, 720, 800, 1000, 1999)) {
            val bytes = pcm.copyOf(count * 2)
            assertEquals((count / 4f).roundToInt() * 2, speed(bytes, 4f, 100).size)
            assertArrayEquals(speed(bytes, 4f, bytes.size), speed(bytes, 4f, 100))
        }
    }

    @Test fun speedPreservesPitchAndStartsBeforeFinish() {
        val signal = ByteBuffer.allocate(48000).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(24000) { putShort((sin(2 * PI * 220 * it / 24000) * 12000).roundToInt().toShort()) }
        }.array()
        val out = ByteArrayOutputStream()
        val stream = PcmSpeedProcessor.Stream(1.3f, 1f, {}, out::write)
        stream.append(signal.copyOfRange(0, 4096))
        assertTrue(out.size() > 0)
        stream.append(signal.copyOfRange(4096, signal.size)); stream.finish()
        val samples = ShortArray(out.size() / 2)
        ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        val start = 1000; val end = samples.size - 1000
        val crossings = (start + 1 until end).count { samples[it - 1] <= 0 && samples[it] > 0 }
        assertEquals(220.0, crossings * 24000.0 / (end - start), 8.0)
    }
}
