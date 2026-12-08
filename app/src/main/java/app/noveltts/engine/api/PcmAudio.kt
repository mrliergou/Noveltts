package app.noveltts.engine.api

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * 统一的 24 kHz 16-bit 小端单声道 PCM 与 WAV 头处理工具。
 */
internal object PcmAudio {
    const val TARGET_SAMPLE_RATE = 24_000
    const val WAV_HEADER_BYTES = 44

    fun wavTotalBytes(pcmBytes: Int): Int {
        require(pcmBytes >= 0) { "PCM 字节数不能为负：$pcmBytes" }
        return WAV_HEADER_BYTES + pcmBytes
    }

    fun wavHeader(
        pcmBytes: Int,
        sampleRateHz: Int = TARGET_SAMPLE_RATE,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        require(pcmBytes >= 0 && sampleRateHz > 0 && channels > 0 && bitsPerSample > 0) {
            "WAV 头参数无效：bytes=$pcmBytes, rate=$sampleRateHz, channels=$channels, bits=$bitsPerSample"
        }
        val blockAlign = channels * bitsPerSample / 8
        val byteRate = sampleRateHz * blockAlign
        val out = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + pcmBytes)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1)
        out.putShort(channels.toShort())
        out.putInt(sampleRateHz)
        out.putInt(byteRate)
        out.putShort(blockAlign.toShort())
        out.putShort(bitsPerSample.toShort())
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(pcmBytes)
        return out.array()
    }

    fun bytesToShorts(pcm: ByteArray): ShortArray {
        val samples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        return samples
    }

    fun shortsToBytes(samples: ShortArray, gain: Float = 1f): ByteArray {
        val out = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        if (gain >= 0.999f && gain <= 1.001f) {
            out.asShortBuffer().put(samples)
        } else {
            for (sample in samples) {
                out.putShort((sample * gain).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        return out.array()
    }

    fun applyGain(pcm: ByteArray, gain: Float): ByteArray {
        if (gain >= 0.999f && gain <= 1.001f) return pcm
        val out = ByteBuffer.allocate(pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        val src = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        repeat(pcm.size / 2) {
            val sample = src.short.toInt()
            out.putShort((sample * gain).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        return out.array()
    }

    /**
     * 将任意采样率单声道采样（范围以 PCM16 幅度 `[-32768f, 32767f]` 表示）线性重采样为 24 kHz PCM16LE。
     */
    inline fun resampleTo24kPcm16(
        sourceFrames: Int,
        sourceRate: Int,
        gain: Float = 1f,
        checkActive: () -> Unit = {},
        sampleAt: (frame: Int) -> Float,
    ): ByteArray {
        val outputBytes = AudioBudget.normalizedBytes(sourceFrames.toLong(), sourceRate)
        val outputFrames = outputBytes / 2
        val out = ByteBuffer.allocate(outputBytes).order(ByteOrder.LITTLE_ENDIAN)
        val maxFrame = sourceFrames - 1
        for (i in 0 until outputFrames) {
            if (i % 4096 == 0) checkActive()
            val value = if (sourceRate == TARGET_SAMPLE_RATE) {
                sampleAt(i)
            } else {
                val position = i.toLong() * sourceRate
                val left = (position / TARGET_SAMPLE_RATE).toInt().coerceAtMost(maxFrame)
                val weight = (position % TARGET_SAMPLE_RATE) / TARGET_SAMPLE_RATE.toFloat()
                sampleAt(left) * (1f - weight) + sampleAt(minOf(left + 1, maxFrame)) * weight
            }
            out.putShort((value * gain).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        return out.array()
    }
}

internal object Ssml {
    fun escapeXml(value: String): String = buildString(value.length) {
        for (char in value) {
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(char)
            }
        }
    }

    fun signed(value: Int): String = if (value >= 0) "+$value" else value.toString()

    fun signedPercent(value: Int): String = "${signed(value)}%"

    fun ratePercent(rate: Float): String = signedPercent(((rate - 1f) * 100f).roundToInt())

    fun pitchPercent(pitch: Float, scale: Float = 100f): String =
        signedPercent(((pitch - 1f) * scale).roundToInt())
}
