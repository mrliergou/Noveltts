package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.SynthesisParameters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Pure Kotlin 24 kHz mono PCM16 time-scale / pitch processor (WSOLA + linear resampling).
 * Used for online engines that ignore numeric rate/pitch parameters so app playback,
 * Android system TTS, and HTTP forwarding behave consistently.
 */
internal object PcmSpeedProcessor {
    private const val WINDOW = 480   // 20 ms at 24 kHz
    private const val OVERLAP = 240  // 10 ms half-window
    private const val SEARCH = 192   // 8 ms pitch-period search tolerance

    private val hann = FloatArray(WINDOW) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (WINDOW - 1)))).toFloat()
    }

    fun process(
        pcm: ByteArray,
        rate: Float,
        pitch: Float = 1f,
        checkActive: () -> Unit = {},
    ): ByteArray {
        val safeRate = SynthesisParameters.rate(rate)
        val safePitch = SynthesisParameters.pitch(pitch)
        if (pcm.size < 4 || (abs(safeRate - 1f) < 0.01f && abs(safePitch - 1f) < 0.01f)) return pcm
        val sampleCount = pcm.size / 2
        val samples = ShortArray(sampleCount)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)

        val stretchRatio = (safeRate / safePitch).coerceIn(0.125f, 8f)
        val stretched = if (abs(stretchRatio - 1f) < 0.01f) {
            samples
        } else {
            timeStretch(samples, stretchRatio, checkActive)
        }
        val finalSamples = if (abs(safePitch - 1f) < 0.01f) {
            stretched
        } else {
            resample(stretched, safePitch, checkActive)
        }
        val outBytes = finalSamples.size.toLong() * 2L
        AudioBudget.check(0, outBytes, AudioBudget.NORMALIZED_PCM, "变速后 PCM")
        val out = ByteBuffer.allocate(finalSamples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        out.asShortBuffer().put(finalSamples)
        return out.array()
    }

    private fun timeStretch(input: ShortArray, speed: Float, checkActive: () -> Unit): ShortArray {
        val targetLength = (input.size / speed).roundToInt().coerceAtLeast(1)
        AudioBudget.check(0, targetLength.toLong() * 2L, AudioBudget.NORMALIZED_PCM, "变速后 PCM")
        if (input.size < WINDOW + OVERLAP) {
            return resample(input, speed, checkActive)
        }
        val output = FloatArray(targetLength)
        val weight = FloatArray(targetLength)

        var outPos = 0
        var inPos = 0.0
        var prevBestIn = 0
        var steps = 0
        while (outPos < targetLength) {
            if (steps++ % 32 == 0) checkActive()
            val nominalIn = inPos.roundToInt().coerceIn(0, input.size - WINDOW)
            val bestIn = if (outPos == 0) {
                nominalIn
            } else {
                findBestOffset(input, prevBestIn + OVERLAP, nominalIn)
            }
            val copyLen = minOf(WINDOW, targetLength - outPos, input.size - bestIn)
            for (i in 0 until copyLen) {
                val w = hann[i]
                output[outPos + i] += input[bestIn + i] * w
                weight[outPos + i] += w
            }
            prevBestIn = bestIn
            outPos += OVERLAP
            inPos += OVERLAP * speed.toDouble()
            if (inPos >= input.size - WINDOW && outPos < targetLength) {
                val tailStart = (input.size - WINDOW).coerceAtLeast(0)
                val remaining = minOf(WINDOW, targetLength - outPos, input.size - tailStart)
                for (i in 0 until remaining) {
                    val w = hann[i]
                    output[outPos + i] += input[tailStart + i] * w
                    weight[outPos + i] += w
                }
                break
            }
        }
        return ShortArray(targetLength) { i ->
            val w = weight[i]
            val value = if (w > 1e-4f) output[i] / w else 0f
            value.roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun findBestOffset(
        input: ShortArray,
        naturalRefStart: Int,
        nominalIn: Int,
    ): Int {
        val minIn = (nominalIn - SEARCH).coerceAtLeast(0)
        val maxIn = (nominalIn + SEARCH).coerceAtMost(input.size - WINDOW)
        if (minIn >= maxIn) return nominalIn

        val compareLen = minOf(OVERLAP, input.size - naturalRefStart)
        if (compareLen <= 8) return nominalIn

        var bestOffset = nominalIn
        var bestScore = Double.NEGATIVE_INFINITY
        // Stride by 2 samples in correlation search for lower CPU cost while preserving pitch lock.
        var candidate = minIn
        while (candidate <= maxIn) {
            var dot = 0.0
            var energy = 1.0
            var i = 0
            while (i < compareLen) {
                val ref = input[naturalRefStart + i].toDouble()
                val sample = input[candidate + i].toDouble()
                dot += ref * sample
                energy += sample * sample
                i += 2
            }
            val score = dot / kotlin.math.sqrt(energy)
            if (score > bestScore) {
                bestScore = score
                bestOffset = candidate
            }
            candidate += 2
        }
        return bestOffset
    }

    private fun resample(input: ShortArray, ratio: Float, checkActive: () -> Unit): ShortArray {
        val outLen = (input.size / ratio).roundToInt().coerceAtLeast(1)
        AudioBudget.check(0, outLen.toLong() * 2L, AudioBudget.NORMALIZED_PCM, "变调后 PCM")
        val out = ShortArray(outLen)
        val maxIndex = input.size - 1
        for (i in 0 until outLen) {
            if (i % 4096 == 0) checkActive()
            val pos = i.toDouble() * ratio
            val a = pos.toInt().coerceIn(0, maxIndex)
            val b = (a + 1).coerceAtMost(maxIndex)
            val frac = (pos - a).toFloat()
            val value = input[a] * (1f - frac) + input[b] * frac
            out[i] = value.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
