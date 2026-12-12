package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.PcmAudio
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** RIFF little-endian integer PCM16 (supports both whole-buffer and chunked streaming decode). */
internal object OnlineWav {
    private const val MAX_FMT_CHUNK = 1024L
    private const val MAX_SKIP_CHUNK = 1_048_576L
    private const val UNKNOWN_SIZE = 0xffffffffL

    fun decode(bytes: ByteArray, volume: Float, checkActive: () -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val stream = Stream(volume, checkActive) { chunk -> out.write(chunk) }
        stream.feed(bytes, 0, bytes.size)
        stream.finish()
        return out.toByteArray()
    }

    /**
     * Incremental RIFF/WAVE PCM16LE parser and continuous 24 kHz mono resampler.
     * Supports extra chunks (LIST/fact), unknown streaming data lengths (0 or 0xFFFFFFFF),
     * 24 kHz mono fast-path, and cross-chunk phase-continuous resampling.
     */
    class Stream(
        private val volume: Float,
        private val checkActive: () -> Unit,
        private val onPcm: (ByteArray) -> Unit,
    ) {
        private enum class State { RIFF_HEADER, CHUNK_HEADER, FMT_BODY, SKIP_BODY, DATA, DONE }

        private var state = State.RIFF_HEADER
        private val headerBuf = ByteArray(12)
        private var headerPos = 0
        private var riffLimit = Long.MAX_VALUE
        private var totalConsumed = 0L

        private var fmtBuf = ByteArray(0)
        private var fmtPos = 0
        private var chunkPad = 0
        private var skipRemaining = 0L

        private var channels = 0
        private var sampleRate = 0
        private var frameBytes = 0

        private var dataLimit = Long.MAX_VALUE
        private var dataBytesRead = 0L
        private val frameTail = ByteArray(4)
        private var frameTailPos = 0

        // Continuous resampler state (exact rational position matching PcmAudio.resampleTo24kPcm16)
        private var totalSourceFrames = 0L
        private var outIndex = 0L
        private var hasPrevSample = false
        private var prevSample = 0f
        private var totalOutputBytes = 0L
        private var finished = false

        fun feed(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size - offset) {
            check(!finished)
            checkActive()
            var pos = offset
            val end = offset + length
            while (pos < end) {
                checkActive()
                when (state) {
                    State.RIFF_HEADER -> {
                        val take = minOf(12 - headerPos, end - pos)
                        chunk.copyInto(headerBuf, headerPos, pos, pos + take)
                        headerPos += take
                        pos += take
                        totalConsumed += take
                        if (headerPos == 12) {
                            require(tag(headerBuf, 0) == "RIFF" && tag(headerBuf, 8) == "WAVE") { "需要 RIFF/WAVE" }
                            val declared = readU32(headerBuf, 4)
                            riffLimit = if (declared == 0L || declared == UNKNOWN_SIZE) {
                                Long.MAX_VALUE
                            } else {
                                require(declared >= 36L) { "WAV 长度无效" }
                                8L + declared
                            }
                            headerPos = 0
                            state = State.CHUNK_HEADER
                        }
                    }

                    State.CHUNK_HEADER -> {
                        if (totalConsumed >= riffLimit) {
                            state = State.DONE
                            return
                        }
                        val take = minOf(8 - headerPos, end - pos)
                        chunk.copyInto(headerBuf, headerPos, pos, pos + take)
                        headerPos += take
                        pos += take
                        totalConsumed += take
                        if (headerPos == 8) {
                            val name = tag(headerBuf, 0)
                            val chunkLen = readU32(headerBuf, 4)
                            headerPos = 0
                            when (name) {
                                "fmt " -> {
                                    require(channels == 0 && chunkLen in 16L..MAX_FMT_CHUNK) { "仅支持 PCM16 WAV" }
                                    require(riffLimit == Long.MAX_VALUE || totalConsumed + chunkLen <= riffLimit) { "WAV 块不完整" }
                                    fmtBuf = ByteArray(chunkLen.toInt())
                                    fmtPos = 0
                                    chunkPad = (chunkLen and 1L).toInt()
                                    state = State.FMT_BODY
                                }

                                "data" -> {
                                    require(channels > 0) { "WAV 缺少 fmt 块" }
                                    val unknownData = chunkLen == 0L || chunkLen == UNKNOWN_SIZE
                                    if (!unknownData) {
                                        require(riffLimit == Long.MAX_VALUE || totalConsumed + chunkLen <= riffLimit) { "WAV 块不完整" }
                                        require(chunkLen % frameBytes == 0L) { "缺少完整 PCM 帧" }
                                        AudioBudget.check(0, chunkLen, AudioBudget.RAW_PCM, "WAV 音频")
                                        dataLimit = chunkLen
                                    } else {
                                        dataLimit = Long.MAX_VALUE
                                    }
                                    state = State.DATA
                                }

                                else -> {
                                    require(chunkLen <= MAX_SKIP_CHUNK) { "WAV 扩展块过大" }
                                    val totalSkip = chunkLen + (chunkLen and 1L)
                                    require(riffLimit == Long.MAX_VALUE || totalConsumed + chunkLen <= riffLimit) { "WAV 块不完整" }
                                    skipRemaining = totalSkip
                                    state = if (skipRemaining == 0L) State.CHUNK_HEADER else State.SKIP_BODY
                                }
                            }
                        }
                    }

                    State.FMT_BODY -> {
                        val take = minOf(fmtBuf.size - fmtPos, end - pos)
                        chunk.copyInto(fmtBuf, fmtPos, pos, pos + take)
                        fmtPos += take
                        pos += take
                        totalConsumed += take
                        if (fmtPos == fmtBuf.size) {
                            val bb = ByteBuffer.wrap(fmtBuf).order(ByteOrder.LITTLE_ENDIAN)
                            val audioFormat = bb.getShort(0).toInt() and 0xffff
                            val ch = bb.getShort(2).toInt() and 0xffff
                            val rate = bb.getInt(4)
                            val blockAlign = bb.getShort(12).toInt() and 0xffff
                            val bits = bb.getShort(14).toInt() and 0xffff
                            require(audioFormat == 1 && bits == 16) { "仅支持 PCM16 WAV" }
                            require(ch in 1..2 && rate in 8000..192000 && blockAlign == ch * 2) { "WAV 采样信息无效" }
                            channels = ch
                            sampleRate = rate
                            frameBytes = blockAlign
                            fmtBuf = ByteArray(0)
                            skipRemaining = chunkPad.toLong()
                            state = if (skipRemaining > 0L) State.SKIP_BODY else State.CHUNK_HEADER
                        }
                    }

                    State.SKIP_BODY -> {
                        val take = minOf(skipRemaining, (end - pos).toLong()).toInt()
                        pos += take
                        totalConsumed += take
                        skipRemaining -= take
                        if (skipRemaining == 0L) state = State.CHUNK_HEADER
                    }

                    State.DATA -> {
                        val remaining = dataLimit - dataBytesRead
                        if (remaining <= 0L) {
                            state = State.DONE
                            return
                        }
                        val take = minOf(remaining, (end - pos).toLong()).toInt()
                        AudioBudget.check(dataBytesRead, take.toLong(), AudioBudget.RAW_PCM, "WAV 音频")
                        processPcmBytes(chunk, pos, take)
                        pos += take
                        totalConsumed += take
                        dataBytesRead += take
                        if (dataLimit != Long.MAX_VALUE && dataBytesRead >= dataLimit) {
                            state = State.DONE
                            return
                        }
                    }

                    State.DONE -> return
                }
            }
        }

        fun finish() {
            check(!finished)
            finished = true
            checkActive()
            require(state == State.DATA || state == State.DONE) { "WAV 头不完整" }
            if (dataLimit != Long.MAX_VALUE) {
                require(dataBytesRead == dataLimit) { "WAV 音频数据不完整" }
            }
            require(frameTailPos == 0 && totalSourceFrames > 0L) { "缺少完整 PCM 帧" }
            if (sampleRate != PcmAudio.TARGET_SAMPLE_RATE || channels != 1) {
                flushResamplerTail()
            }
            require(totalOutputBytes > 0L) { "缺少完整 PCM 帧" }
        }

        private fun processPcmBytes(data: ByteArray, offset: Int, length: Int) {
            var pos = offset
            val end = offset + length

            // Fast path: 24 kHz mono PCM16 with aligned input
            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE && channels == 1) {
                val alignedBytes = frameTailPos + length
                val completeBytes = alignedBytes - (alignedBytes % 2)
                if (completeBytes == 0) {
                    data.copyInto(frameTail, frameTailPos, pos, end)
                    frameTailPos += length
                    return
                }
                val raw = ByteArray(completeBytes)
                var outPos = 0
                if (frameTailPos > 0) {
                    frameTail.copyInto(raw, 0, 0, frameTailPos)
                    outPos = frameTailPos
                    frameTailPos = 0
                }
                val copyLen = completeBytes - outPos
                data.copyInto(raw, outPos, pos, pos + copyLen)
                pos += copyLen
                if (pos < end) {
                    data.copyInto(frameTail, 0, pos, end)
                    frameTailPos = end - pos
                }
                totalSourceFrames += completeBytes / 2
                val normalized = PcmAudio.applyGain(raw, volume)
                emitChunk(normalized)
                return
            }

            // General streaming mono-mix + continuous linear resampler
            val totalAvail = frameTailPos + length
            val frames = totalAvail / frameBytes
            if (frames == 0) {
                data.copyInto(frameTail, frameTailPos, pos, end)
                frameTailPos += length
                return
            }
            val mono = FloatArray(frames)
            var frameIdx = 0
            if (frameTailPos > 0) {
                val need = frameBytes - frameTailPos
                data.copyInto(frameTail, frameTailPos, pos, pos + need)
                pos += need
                frameTailPos = 0
                mono[frameIdx++] = decodeMonoFrame(frameTail, 0)
            }
            while (frameIdx < frames) {
                mono[frameIdx++] = decodeMonoFrame(data, pos)
                pos += frameBytes
            }
            if (pos < end) {
                data.copyInto(frameTail, 0, pos, end)
                frameTailPos = end - pos
            }

            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE) {
                // Stereo 24 kHz -> mono 24 kHz without resampling
                totalSourceFrames += frames
                val out = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (sample in mono) {
                    out.putShort((sample * volume).roundToInt().coerceIn(-32768, 32767).toShort())
                }
                emitChunk(out.array())
                return
            }

            val chunkStartFrame = totalSourceFrames
            totalSourceFrames += frames
            val lastGlobalFrame = totalSourceFrames - 1

            // Produce every output sample whose interpolation bracket [left, left + 1] is already available
            val outShorts = ShortArray(
                (((frames.toLong() * PcmAudio.TARGET_SAMPLE_RATE) / sampleRate) + 4L).toInt().coerceAtLeast(16)
            )
            var outCount = 0
            var expanded = outShorts
            while (true) {
                val position = outIndex * sampleRate.toLong()
                val left = position / PcmAudio.TARGET_SAMPLE_RATE
                val right = left + 1
                if (right > lastGlobalFrame) break
                val weight = (position % PcmAudio.TARGET_SAMPLE_RATE) / PcmAudio.TARGET_SAMPLE_RATE.toFloat()
                val leftSample = if (left < chunkStartFrame) prevSample else mono[(left - chunkStartFrame).toInt()]
                val rightSample = mono[(right - chunkStartFrame).toInt()]
                val value = leftSample * (1f - weight) + rightSample * weight
                if (outCount == expanded.size) expanded = expanded.copyOf(expanded.size * 2)
                expanded[outCount++] = (value * volume).roundToInt().coerceIn(-32768, 32767).toShort()
                outIndex++
            }
            prevSample = mono[frames - 1]
            hasPrevSample = true
            if (outCount > 0) {
                val bb = ByteBuffer.allocate(outCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until outCount) bb.putShort(expanded[i])
                emitChunk(bb.array())
            }
        }

        private fun flushResamplerTail() {
            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE || !hasPrevSample) return
            val targetOutFrames = AudioBudget.normalizedBytes(totalSourceFrames, sampleRate) / 2L
            val remaining = (targetOutFrames - outIndex).toInt()
            if (remaining <= 0) return
            val out = ByteBuffer.allocate(remaining * 2).order(ByteOrder.LITTLE_ENDIAN)
            val clamped = (prevSample * volume).roundToInt().coerceIn(-32768, 32767).toShort()
            repeat(remaining) {
                out.putShort(clamped)
                outIndex++
            }
            emitChunk(out.array())
        }

        private fun decodeMonoFrame(buf: ByteArray, offset: Int): Float {
            val left = ((buf[offset].toInt() and 0xff) or (buf[offset + 1].toInt() shl 8)).toShort().toInt()
            if (channels == 1) return left.toFloat()
            val right = ((buf[offset + 2].toInt() and 0xff) or (buf[offset + 3].toInt() shl 8)).toShort().toInt()
            return (left + right) * 0.5f
        }

        private fun emitChunk(pcm: ByteArray) {
            if (pcm.isEmpty()) return
            AudioBudget.check(totalOutputBytes, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "WAV 归一化 PCM")
            totalOutputBytes += pcm.size
            onPcm(pcm)
        }

        private fun tag(buf: ByteArray, offset: Int): String = String(buf, offset, 4, Charsets.US_ASCII)

        private fun readU32(buf: ByteArray, offset: Int): Long =
            ((buf[offset].toLong() and 0xffL) or
                ((buf[offset + 1].toLong() and 0xffL) shl 8) or
                ((buf[offset + 2].toLong() and 0xffL) shl 16) or
                ((buf[offset + 3].toLong() and 0xffL) shl 24))
    }
}
