package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** RIFF little-endian integer PCM16. Check chunk sizes before reading or allocating. */
internal object OnlineWav {
    fun decode(bytes: ByteArray, volume: Float, checkActive: () -> Unit): ByteArray {
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(i: Int) = String(bytes, i, 4, Charsets.US_ASCII)
        require(bytes.size >= 44 && tag(0) == "RIFF" && tag(8) == "WAVE") { "需要 RIFF/WAVE" }
        val limit = 8L + (data.getInt(4).toLong() and 0xffffffffL)
        require(limit in 44..bytes.size.toLong()) { "WAV 长度无效" }
        var offset = 12
        var channels = 0
        var rate = 0
        var start = -1
        var size = 0
        while (offset + 8L <= limit) {
            val name = tag(offset)
            val length = data.getInt(offset + 4).toLong() and 0xffffffffL
            val body = offset + 8
            val next = body + length + (length and 1L)
            require(next <= limit) { "WAV 块不完整" }
            when (name) {
                "fmt " -> {
                    require(channels == 0 && length >= 16 && data.getShort(body).toInt() == 1 &&
                        data.getShort(body + 14).toInt() == 16) { "仅支持 PCM16 WAV" }
                    channels = data.getShort(body + 2).toInt()
                    rate = data.getInt(body + 4)
                    require(channels in 1..2 && rate in 8000..192000 &&
                        data.getShort(body + 12).toInt() == channels * 2) { "WAV 采样信息无效" }
                }
                "data" -> {
                    require(start < 0) { "WAV 出现多个音频块" }
                    start = body
                    size = length.toInt()
                }
            }
            offset = next.toInt()
        }
        require(channels > 0 && start >= 0 && size > 0 && size % (channels * 2) == 0) { "缺少完整 PCM 帧" }
        val frames = size / (channels * 2)
        val out = ByteBuffer.allocate(AudioBudget.normalizedBytes(frames.toLong(), rate)).order(ByteOrder.LITTLE_ENDIAN)
        fun mono(frame: Int): Int {
            val i = start + frame * channels * 2
            val left = data.getShort(i).toInt()
            return if (channels == 1) left else (left + data.getShort(i + 2)) / 2
        }
        repeat(out.capacity() / 2) { i ->
            if (i % 4096 == 0) checkActive()
            val position = i.toLong() * rate
            val a = (position / 24000).toInt()
            val weight = (position % 24000) / 24000f
            val value = mono(a) * (1 - weight) + mono(minOf(a + 1, frames - 1)) * weight
            out.putShort((value * volume).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        return out.array()
    }
}
