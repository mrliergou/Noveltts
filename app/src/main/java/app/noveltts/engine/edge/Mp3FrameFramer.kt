package app.noveltts.engine.edge

/**
 * Pure-Kotlin MPEG Audio Layer III frame splitter for incremental streaming MP3 decode.
 * Skips optional ID3v2 headers and splits arbitrary byte chunks into complete MP3 frames.
 */
internal class Mp3FrameFramer {
    data class FrameInfo(
        val sampleRate: Int,
        val channels: Int,
        val frameSize: Int,
        val durationUs: Long,
    )

    private var buffer = ByteArray(4096)
    private var size = 0
    private var skippedId3 = false

    fun feed(
        chunk: ByteArray,
        offset: Int = 0,
        length: Int = chunk.size - offset,
        onFrame: (info: FrameInfo, data: ByteArray, frameOffset: Int, frameLength: Int) -> Unit,
    ) {
        if (length <= 0) return
        ensureCapacity(size + length)
        System.arraycopy(chunk, offset, buffer, size, length)
        size += length

        var pos = 0
        if (!skippedId3) {
            if (size < 10) return
            if (buffer[0] == 0x49.toByte() && buffer[1] == 0x44.toByte() && buffer[2] == 0x33.toByte()) {
                val flags = buffer[5].toInt() and 0xFF
                val tagSize = ((buffer[6].toInt() and 0x7F) shl 21) or
                    ((buffer[7].toInt() and 0x7F) shl 14) or
                    ((buffer[8].toInt() and 0x7F) shl 7) or
                    (buffer[9].toInt() and 0x7F)
                val totalTag = 10 + tagSize + if ((flags and 0x10) != 0) 10 else 0
                if (size < totalTag) return
                pos = totalTag
            }
            skippedId3 = true
        }

        while (pos + 4 <= size) {
            val info = parseHeader(buffer, pos)
            if (info == null) {
                pos++
                continue
            }
            if (pos + info.frameSize > size) break
            onFrame(info, buffer, pos, info.frameSize)
            pos += info.frameSize
        }

        if (pos > 0) {
            val remaining = size - pos
            if (remaining > 0) System.arraycopy(buffer, pos, buffer, 0, remaining)
            size = remaining
        }
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var next = buffer.size * 2
        while (next < required) next *= 2
        buffer = buffer.copyOf(next)
    }

    companion object {
        private val BITRATES_MPEG1_L3 = intArrayOf(
            0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0,
        )
        private val BITRATES_MPEG2_L3 = intArrayOf(
            0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0,
        )
        private val SAMPLE_RATES_MPEG1 = intArrayOf(44_100, 48_000, 32_000, 0)
        private val SAMPLE_RATES_MPEG2 = intArrayOf(22_050, 24_000, 16_000, 0)
        private val SAMPLE_RATES_MPEG25 = intArrayOf(11_025, 12_000, 8_000, 0)

        fun parseHeader(data: ByteArray, offset: Int): FrameInfo? {
            if (offset + 4 > data.size) return null
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            val b2 = data[offset + 2].toInt() and 0xFF
            val b3 = data[offset + 3].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null
            val versionBits = (b1 ushr 3) and 0x03
            val layerBits = (b1 ushr 1) and 0x03
            if (versionBits == 1 || layerBits != 1) return null
            val bitrateIndex = (b2 ushr 4) and 0x0F
            val sampleRateIndex = (b2 ushr 2) and 0x03
            if (bitrateIndex == 0 || bitrateIndex == 15 || sampleRateIndex == 3) return null
            val mpeg1 = versionBits == 3
            val bitrateKbps = if (mpeg1) BITRATES_MPEG1_L3[bitrateIndex] else BITRATES_MPEG2_L3[bitrateIndex]
            val sampleRate = when (versionBits) {
                3 -> SAMPLE_RATES_MPEG1[sampleRateIndex]
                2 -> SAMPLE_RATES_MPEG2[sampleRateIndex]
                0 -> SAMPLE_RATES_MPEG25[sampleRateIndex]
                else -> 0
            }
            if (bitrateKbps <= 0 || sampleRate <= 0) return null
            val padding = (b2 ushr 1) and 0x01
            val channels = if (((b3 ushr 6) and 0x03) == 3) 1 else 2
            val multiplier = if (mpeg1) 144 else 72
            val frameSize = (multiplier * bitrateKbps * 1000) / sampleRate + padding
            if (frameSize < 24 || frameSize > 4096) return null
            val samplesPerFrame = if (mpeg1) 1152L else 576L
            val durationUs = samplesPerFrame * 1_000_000L / sampleRate
            return FrameInfo(sampleRate, channels, frameSize, durationUs)
        }
    }
}
