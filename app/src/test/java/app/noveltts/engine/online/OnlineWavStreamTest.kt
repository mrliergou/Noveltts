package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.ResourceLimitException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class OnlineWavStreamTest {
    private fun makeWav(
        sampleRate: Int,
        channels: Int,
        frames: Int,
        unknownSizes: Boolean = false,
        extraChunk: Pair<String, ByteArray>? = null,
    ): ByteArray {
        val pcm = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val left = (sin(2.0 * PI * 440.0 * i / sampleRate) * 16000.0).roundToInt().toShort()
            pcm.putShort(left)
            if (channels == 2) {
                val right = (sin(2.0 * PI * 880.0 * i / sampleRate) * 12000.0).roundToInt().toShort()
                pcm.putShort(right)
            }
        }
        val pcmBytes = pcm.array()
        val extraSize = extraChunk?.let { 8 + it.second.size + (it.second.size and 1) } ?: 0
        val riffPayload = if (unknownSizes) -1 else (36 + extraSize + pcmBytes.size)
        val dataSize = if (unknownSizes) -1 else pcmBytes.size
        val out = ByteBuffer.allocate(44 + extraSize + pcmBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(riffPayload)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1)
        out.putShort(channels.toShort())
        out.putInt(sampleRate)
        out.putInt(sampleRate * channels * 2)
        out.putShort((channels * 2).toShort())
        out.putShort(16)
        if (extraChunk != null) {
            out.put(extraChunk.first.toByteArray(Charsets.US_ASCII))
            out.putInt(extraChunk.second.size)
            out.put(extraChunk.second)
            if (extraChunk.second.size % 2 == 1) out.put(0)
        }
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(dataSize)
        out.put(pcmBytes)
        return out.array()
    }

    private fun decodeStreamed(wav: ByteArray, chunkSize: Int, volume: Float = 1f): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        var emittedBeforeFinish = false
        val stream = OnlineWav.Stream(volume, {}) { chunk ->
            out.write(chunk)
        }
        var offset = 0
        while (offset < wav.size) {
            val end = minOf(wav.size, offset + chunkSize)
            stream.feed(wav, offset, end - offset)
            if (end < wav.size && out.size() > 0) emittedBeforeFinish = true
            offset = end
        }
        stream.finish()
        return out.toByteArray() to emittedBeforeFinish
    }

    @Test
    fun chunkedStreamMatchesWholeDecodeBitForBitAcrossSampleRatesAndChannels() {
        val configs = listOf(
            Triple(16_000, 1, 800),
            Triple(24_000, 1, 1024),
            Triple(44_100, 2, 1200),
        )
        for ((rate, ch, frames) in configs) {
            val wav = makeWav(rate, ch, frames)
            val whole = OnlineWav.decode(wav, 0.85f) {}
            assertTrue("empty output for $rate/$ch", whole.isNotEmpty())
            for (chunkSize in listOf(1, 13, 127, 1024)) {
                val (streamed, early) = decodeStreamed(wav, chunkSize, 0.85f)
                assertArrayEquals("rate=$rate ch=$ch chunk=$chunkSize", whole, streamed)
                assertTrue("must emit before finish for rate=$rate chunk=$chunkSize", early)
            }
        }
    }

    @Test
    fun supportsExtraChunksAndUnknownStreamingLengths() {
        val withList = makeWav(16_000, 1, 400, extraChunk = "LIST" to "INFOodd".toByteArray())
        val withFact = makeWav(24_000, 1, 400, extraChunk = "fact" to ByteArray(4))
        val unknown = makeWav(24_000, 1, 512, unknownSizes = true)

        assertArrayEquals(OnlineWav.decode(withList, 1f) {}, decodeStreamed(withList, 17).first)
        assertArrayEquals(OnlineWav.decode(withFact, 1f) {}, decodeStreamed(withFact, 19).first)

        val expectedUnknown = OnlineWav.decode(makeWav(24_000, 1, 512), 1f) {}
        val (streamedUnknown, early) = decodeStreamed(unknown, 64)
        assertArrayEquals(expectedUnknown, streamedUnknown)
        assertTrue(early)
    }

    @Test
    fun rejectsCorruptTruncatedAndOversizedWavStreams() {
        assertThrows(IllegalArgumentException::class.java) {
            decodeStreamed("<html>not wav</html>".toByteArray(), 8)
        }
        val valid = makeWav(24_000, 1, 200)
        // Truncated data compared to declared data chunk length
        assertThrows(IllegalArgumentException::class.java) {
            decodeStreamed(valid.copyOf(valid.size - 16), 32)
        }
        // Oversized declared data chunk hits AudioBudget before allocation
        val hugeHeader = makeWav(24_000, 1, 16)
        ByteBuffer.wrap(hugeHeader).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, -1)
            putInt(40, (AudioBudget.RAW_PCM + 2).toInt())
        }
        assertThrows(ResourceLimitException::class.java) {
            decodeStreamed(hugeHeader, 44)
        }
    }
}
