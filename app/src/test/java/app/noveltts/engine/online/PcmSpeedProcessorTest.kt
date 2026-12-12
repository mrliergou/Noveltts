package app.noveltts.engine.online

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmSpeedProcessorTest {
    private fun sinePcm(seconds: Double = 0.5, freqHz: Double = 220.0): ByteArray {
        val sampleRate = 24_000
        val count = (sampleRate * seconds).toInt()
        val buf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val v = (sin(2.0 * PI * freqHz * i / sampleRate) * 16000.0).toInt().toShort()
            buf.putShort(v)
        }
        return buf.array()
    }

    @Test fun unityRateAndPitchReturnSameArray() {
        val input = sinePcm(0.2)
        assertSame(input, PcmSpeedProcessor.process(input, 1f, 1f))
    }

    @Test fun fasterAndSlowerRatesScaleDurationProportionalToRate() {
        val input = sinePcm(0.6)
        val fast = PcmSpeedProcessor.process(input, 2f, 1f)
        val slow = PcmSpeedProcessor.process(input, 0.5f, 1f)
        assertEquals(input.size / 2, fast.size)
        assertEquals(input.size * 2, slow.size)
        assertTrue(hasSignal(fast))
        assertTrue(hasSignal(slow))
        // Regression: slow time-stretch tail must not end in zero-filled silence
        assertTrue(hasSignal(slow.copyOfRange(slow.size - 1920, slow.size)))
    }

    @Test fun pitchChangeKeepsDurationAndRemainsAudible() {
        val input = sinePcm(0.4)
        val higher = PcmSpeedProcessor.process(input, 1f, 1.25f)
        assertTrue(abs(higher.size - input.size) <= 64)
        assertTrue(hasSignal(higher))
    }

    @Test fun veryShortInputDoesNotFail() {
        val tiny = ByteArray(12) { it.toByte() }
        val scaled = PcmSpeedProcessor.process(tiny, 1.5f, 1f)
        assertTrue(scaled.isNotEmpty())
        assertEquals(0, scaled.size % 2)
    }

    @Test fun cancellationPropagatesOutOfProcessor() {
        val input = sinePcm(0.5)
        val cancelled = java.io.IOException("cancelled")
        val thrown = runCatching { PcmSpeedProcessor.process(input, 1.5f, 1f) { throw cancelled } }.exceptionOrNull()
        assertSame(cancelled, thrown)
    }

    private fun hasSignal(pcm: ByteArray): Boolean {
        val shorts = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        return shorts.any { abs(it.toInt()) > 1000 }
    }
}
