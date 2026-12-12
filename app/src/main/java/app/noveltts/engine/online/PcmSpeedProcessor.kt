package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.PcmAudio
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
    private const val EMIT_BATCH_SAMPLES = 2048 // ~4 KiB (~85 ms) coalesced chunks to avoid 10 ms syscall storms

    private val hann = FloatArray(WINDOW) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (WINDOW - 1)))).toFloat()
    }

    /** Continuous WSOLA: retain the search window and overlap across transport chunks. */
    class Stream(private val speed: Float, private val gain: Float, private val checkActive: () -> Unit,
        private val emit: (ByteArray) -> Unit) {
        private var input = ShortArray(4096)
        private var size = 0
        private var base = 0
        private var total = 0
        private var emitted = 0
        private var nominal = 0.0
        private var previous = 0
        private val output = FloatArray(WINDOW)
        private val weights = FloatArray(WINDOW)
        private val emitBuffer = ShortArray(EMIT_BATCH_SAMPLES)
        private var emitBuffered = 0
        private var ended = false

        fun append(pcm: ByteArray) {
            check(!ended)
            require(pcm.size % 2 == 0)
            checkActive()
            AudioBudget.check(total.toLong() * 2, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "流式 PCM")
            val count = pcm.size / 2
            total += count
            if (abs(speed - 1f) < 0.01f) {
                AudioBudget.check(emitted.toLong() * 2, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "变速后 PCM")
                emitted += count
                if (pcm.isNotEmpty()) emit(PcmAudio.applyGain(pcm, gain))
                return
            }
            if (size + count > input.size) input = input.copyOf(maxOf(size + count, input.size * 2))
            ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(input, size, count)
            size += count
            while (total >= WINDOW + OVERLAP && nominal.roundToInt() + SEARCH + WINDOW <= total &&
                emitted + emitBuffered + OVERLAP <= (total / speed).roundToInt()) {
                step(OVERLAP)
            }
            // Flush first chunk immediately to preserve low time-to-first-audio; coalesce subsequent chunks to ~4 KiB.
            if (emitted == 0 && emitBuffered > 0) flushBuffered()
            // Keep the correlation reference, next search range, and final tail.
            val keep = minOf(previous + OVERLAP, nominal.roundToInt() - SEARCH, total - WINDOW).coerceAtLeast(base)
            val drop = keep - base
            if (drop >= 4096) {
                input.copyInto(input, 0, drop, size)
                size -= drop
                base = keep
            }
        }

        fun finish() {
            check(!ended)
            ended = true
            checkActive()
            if (total == 0 || abs(speed - 1f) < 0.01f) return
            if (total < WINDOW + OVERLAP) {
                send(resample(input.copyOf(size), speed, checkActive))
                return
            }
            val target = (total / speed).roundToInt().coerceAtLeast(1)
            while (emitted + emitBuffered < target) step(minOf(OVERLAP, target - (emitted + emitBuffered)))
            flushBuffered()
        }

        private fun step(count: Int) {
            checkActive()
            val center = nominal.roundToInt().coerceIn(base, total - WINDOW)
            val best = if (emitted + emitBuffered == 0) center else base +
                findBestOffset(input, previous + OVERLAP - base, center - base, size)
            for (i in 0 until WINDOW) {
                output[i] += input[best - base + i] * hann[i]
                weights[i] += hann[i]
            }
            for (i in 0 until count) {
                emitBuffer[emitBuffered++] = (if (weights[i] > 1e-4f) output[i] / weights[i] else 0f)
                    .roundToInt().coerceIn(-32768, 32767).toShort()
                if (emitBuffered >= EMIT_BATCH_SAMPLES) flushBuffered()
            }
            output.copyInto(output, 0, OVERLAP, WINDOW)
            weights.copyInto(weights, 0, OVERLAP, WINDOW)
            output.fill(0f, OVERLAP)
            weights.fill(0f, OVERLAP)
            previous = best
            nominal += OVERLAP * speed.toDouble()
        }

        private fun flushBuffered() {
            if (emitBuffered <= 0) return
            val batch = emitBuffer.copyOf(emitBuffered)
            emitBuffered = 0
            send(batch)
        }

        private fun send(samples: ShortArray) {
            AudioBudget.check(emitted.toLong() * 2, samples.size.toLong() * 2, AudioBudget.NORMALIZED_PCM, "变速后 PCM")
            emitted += samples.size
            if (samples.isNotEmpty()) emit(PcmAudio.shortsToBytes(samples, gain))
        }
    }

    fun process(
        pcm: ByteArray,
        rate: Float,
        pitch: Float = 1f,
        checkActive: () -> Unit = {},
    ): ByteArray {
        if (pcm.size < 4 || (abs(rate - 1f) < 0.01f && abs(pitch - 1f) < 0.01f)) return pcm
        val samples = PcmAudio.bytesToShorts(pcm)

        val stretchRatio = (rate / pitch).coerceIn(0.125f, 8f)
        val stretched = if (abs(stretchRatio - 1f) < 0.01f) {
            samples
        } else {
            timeStretch(samples, stretchRatio, checkActive)
        }
        val finalSamples = if (abs(pitch - 1f) < 0.01f) {
            stretched
        } else {
            resample(stretched, pitch, checkActive)
        }
        val outBytes = finalSamples.size.toLong() * 2L
        AudioBudget.check(0, outBytes, AudioBudget.NORMALIZED_PCM, "变速后 PCM")
        return PcmAudio.shortsToBytes(finalSamples)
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
                while (outPos < targetLength) {
                    val remaining = minOf(WINDOW, targetLength - outPos, input.size - tailStart)
                    for (i in 0 until remaining) {
                        val w = hann[i]
                        output[outPos + i] += input[tailStart + i] * w
                        weight[outPos + i] += w
                    }
                    outPos += OVERLAP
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
        size: Int = input.size,
    ): Int {
        val minIn = (nominalIn - SEARCH).coerceAtLeast(0)
        val maxIn = (nominalIn + SEARCH).coerceAtMost(size - WINDOW)
        if (minIn >= maxIn) return nominalIn

        val compareLen = minOf(OVERLAP, size - naturalRefStart)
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
