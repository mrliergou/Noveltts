package app.noveltts.engine.edge

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.PcmAudio
import app.noveltts.engine.ElapsedClock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** 使用平台 MediaCodec 把 MP3 流增量解码为 24 kHz 单声道 PCM16，并保持跨帧重采样相位连续。 */
internal object Mp3PcmDecoder {
    private const val IDLE_WAIT_US = 1_000L

    /** Incremental MediaCodec MP3 decoder that emits normalized 24 kHz mono PCM16 chunks as frames arrive. */
    class Stream(
        private val gain: Float,
        deadlineNanos: Long?,
        private val cancelled: () -> Boolean,
        private val onPcm: (ByteArray) -> Unit,
    ) : AutoCloseable {
        private val framer = Mp3FrameFramer()
        private val bufferInfo = MediaCodec.BufferInfo()
        private val deadline = deadlineNanos ?: (ElapsedClock.nanos() + TimeUnit.SECONDS.toNanos(180))
        private var codec: MediaCodec? = null
        private var sampleRate = PcmAudio.TARGET_SAMPLE_RATE
        private var channels = 1
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var presentationTimeUs = 0L
        private var totalRawBytes = 0L
        private var totalOutputBytes = 0L
        private var closed = false

        // Continuous cross-frame resampler state for non-24 kHz MP3 streams
        private var totalSourceFrames = 0L
        private var outIndex = 0L
        private var hasPrevSample = false
        private var prevSample = 0f

        val emittedBytes: Long get() = totalOutputBytes

        fun feed(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size - offset) {
            checkActive()
            framer.feed(chunk, offset, length) { info, data, frameOffset, frameLength ->
                checkActive()
                val activeCodec = ensureCodec(info)
                queueFrame(activeCodec, data, frameOffset, frameLength, info.durationUs)
                drainOutputs(activeCodec, waitForEos = false)
            }
        }

        fun finish() {
            val activeCodec = codec ?: return
            checkActive()
            while (true) {
                checkActive()
                val inputIndex = activeCodec.dequeueInputBuffer(0L)
                if (inputIndex >= 0) {
                    activeCodec.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drainOutputs(activeCodec, waitForEos = false, idleWaitUs = IDLE_WAIT_US)
            }
            drainOutputs(activeCodec, waitForEos = true, idleWaitUs = IDLE_WAIT_US)
            flushResamplerTail()
        }

        override fun close() {
            if (closed) return
            closed = true
            val activeCodec = codec
            codec = null
            if (activeCodec != null) {
                runCatching { activeCodec.stop() }
                runCatching { activeCodec.release() }
            }
        }

        private fun ensureCodec(info: Mp3FrameFramer.FrameInfo): MediaCodec {
            codec?.let { return it }
            sampleRate = info.sampleRate
            channels = info.channels
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, info.sampleRate, info.channels)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
            try {
                created.configure(format, null, null, 0)
                created.start()
            } catch (error: Throwable) {
                runCatching { created.release() }
                throw error
            }
            codec = created
            return created
        }

        private fun queueFrame(activeCodec: MediaCodec, data: ByteArray, offset: Int, length: Int, durationUs: Long) {
            while (true) {
                checkActive()
                val inputIndex = activeCodec.dequeueInputBuffer(0L)
                if (inputIndex >= 0) {
                    val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                        ?: throw IOException("MediaCodec 未提供输入缓冲区")
                    inputBuffer.clear()
                    inputBuffer.put(data, offset, length)
                    activeCodec.queueInputBuffer(inputIndex, 0, length, presentationTimeUs, 0)
                    presentationTimeUs += durationUs
                    return
                }
                drainOutputs(activeCodec, waitForEos = false, idleWaitUs = IDLE_WAIT_US)
            }
        }

        private fun drainOutputs(activeCodec: MediaCodec, waitForEos: Boolean, idleWaitUs: Long = 0L) {
            while (true) {
                checkActive()
                val outputIndex = activeCodec.dequeueOutputBuffer(bufferInfo, idleWaitUs)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = activeCodec.outputFormat
                        val newRate = output.intOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        if (newRate != sampleRate) {
                            // Flush any pending tail at the previous sample rate and reset resampler state before switching rates.
                            flushResamplerTail()
                            sampleRate = newRate
                            totalSourceFrames = 0L
                            outIndex = 0L
                            hasPrevSample = false
                            prevSample = 0f
                        }
                        channels = output.intOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        encoding = output.intOrDefault(MediaFormat.KEY_PCM_ENCODING, encoding)
                    }
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!waitForEos) return
                    }
                    outputIndex >= 0 -> {
                        val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        var rawChunk: ByteArray? = null
                        try {
                            if (bufferInfo.size > 0) {
                                val outputBuffer = activeCodec.getOutputBuffer(outputIndex)
                                if (outputBuffer != null) {
                                    outputBuffer.position(bufferInfo.offset)
                                    outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                    AudioBudget.check(totalRawBytes, bufferInfo.size.toLong(), AudioBudget.RAW_PCM, "解码 PCM")
                                    rawChunk = ByteArray(bufferInfo.size).also { outputBuffer.get(it) }
                                    totalRawBytes += rawChunk.size
                                }
                            }
                        } finally {
                            activeCodec.releaseOutputBuffer(outputIndex, false)
                        }
                        if (rawChunk != null) emitNormalizedChunk(rawChunk)
                        if (eos) return
                    }
                    else -> if (!waitForEos) return
                }
            }
        }

        private fun emitNormalizedChunk(data: ByteArray) {
            val bytesPerSample = when (encoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> 4
                AudioFormat.ENCODING_PCM_16BIT -> 2
                else -> throw IOException("不支持的解码输出格式：$encoding")
            }
            require(channels in 1..32 && sampleRate in 1..384_000) { "解码后的音频参数无效" }
            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE && channels == 1 && encoding == AudioFormat.ENCODING_PCM_16BIT) {
                val normalized = PcmAudio.applyGain(data, gain)
                emitPcm(normalized)
                return
            }
            val frameBytes = channels * bytesPerSample
            val sourceFrames = data.size / frameBytes
            if (sourceFrames <= 0) return
            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val mono = FloatArray(sourceFrames) { frame ->
                var mixed = 0f
                val base = frame * frameBytes
                for (channel in 0 until channels) {
                    val offset = base + channel * bytesPerSample
                    mixed += if (bytesPerSample == 2) {
                        buffer.getShort(offset).toFloat()
                    } else {
                        buffer.getFloat(offset).coerceIn(-1f, 1f) * 32767f
                    }
                }
                mixed / channels
            }
            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE) {
                val out = ByteBuffer.allocate(sourceFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (sample in mono) {
                    out.putShort((sample * gain).roundToInt().coerceIn(-32768, 32767).toShort())
                }
                emitPcm(out.array())
                return
            }
            val chunkStartFrame = totalSourceFrames
            totalSourceFrames += sourceFrames
            val lastGlobalFrame = totalSourceFrames - 1
            var outShorts = ShortArray(
                (((sourceFrames.toLong() * PcmAudio.TARGET_SAMPLE_RATE) / sampleRate) + 4L).toInt().coerceAtLeast(16)
            )
            var outCount = 0
            while (true) {
                val position = outIndex * sampleRate.toLong()
                val left = position / PcmAudio.TARGET_SAMPLE_RATE
                val right = left + 1
                if (right > lastGlobalFrame) break
                val weight = (position % PcmAudio.TARGET_SAMPLE_RATE) / PcmAudio.TARGET_SAMPLE_RATE.toFloat()
                val leftSample = if (left < chunkStartFrame) prevSample else mono[(left - chunkStartFrame).toInt()]
                val rightSample = mono[(right - chunkStartFrame).toInt()]
                val value = leftSample * (1f - weight) + rightSample * weight
                if (outCount == outShorts.size) outShorts = outShorts.copyOf(outShorts.size * 2)
                outShorts[outCount++] = (value * gain).roundToInt().coerceIn(-32768, 32767).toShort()
                outIndex++
            }
            prevSample = mono[sourceFrames - 1]
            hasPrevSample = true
            if (outCount > 0) {
                val out = ByteBuffer.allocate(outCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until outCount) out.putShort(outShorts[i])
                emitPcm(out.array())
            }
        }

        private fun flushResamplerTail() {
            if (sampleRate == PcmAudio.TARGET_SAMPLE_RATE || !hasPrevSample) return
            val targetOutFrames = AudioBudget.normalizedBytes(totalSourceFrames, sampleRate) / 2L
            val remaining = (targetOutFrames - outIndex).toInt()
            if (remaining <= 0) return
            val out = ByteBuffer.allocate(remaining * 2).order(ByteOrder.LITTLE_ENDIAN)
            val clamped = (prevSample * gain).roundToInt().coerceIn(-32768, 32767).toShort()
            repeat(remaining) {
                out.putShort(clamped)
                outIndex++
            }
            emitPcm(out.array())
        }

        private fun emitPcm(pcm: ByteArray) {
            if (pcm.isEmpty()) return
            AudioBudget.check(totalOutputBytes, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "单段 PCM")
            totalOutputBytes += pcm.size
            onPcm(pcm)
        }

        private fun checkActive() {
            if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("已取消解码")
            if (ElapsedClock.nanos() > deadline) throw IOException("解码超时")
        }
    }

    private fun MediaFormat.intOrDefault(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback
}
