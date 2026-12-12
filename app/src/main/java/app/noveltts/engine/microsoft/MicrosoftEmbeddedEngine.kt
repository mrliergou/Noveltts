package app.noveltts.engine.microsoft

import android.media.AudioFormat
import android.util.Log
import com.microsoft.cognitiveservices.speech.EmbeddedSpeechConfig
import com.microsoft.cognitiveservices.speech.ResultReason
import com.microsoft.cognitiveservices.speech.SpeechSynthesisCancellationDetails
import com.microsoft.cognitiveservices.speech.SpeechSynthesisOutputFormat
import com.microsoft.cognitiveservices.speech.SpeechSynthesizer
import com.microsoft.cognitiveservices.speech.audio.AudioConfig
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.readEmbeddedLicense
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.EngineAdapter
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.BoundedAudioBuffer
import app.noveltts.engine.api.PcmAudio
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.Ssml
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 微软嵌入式离线语音引擎：优先读取语音包自带的 `license.txt`，无包内许可证时回退到设置中的全局许可证。
 */
class MicrosoftEmbeddedEngine(
    private val settings: SettingsStore,
) : EngineAdapter {
    override val engineCode: String = CODE
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "noveltts-embedded").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)

    override fun isAvailable(): Boolean = true

    override fun synthesize(
        descriptor: VoiceDescriptor,
        request: SynthesisRequest,
        listener: SynthesisListener,
    ): SynthesisHandle {
        val cancelled = AtomicBoolean(false)
        val nativeLock = Any()
        var activeSynthesizer: SpeechSynthesizer? = null
        val handle = object : SynthesisHandle {
            override fun cancel() {
                cancelled.set(true)
                synchronized(nativeLock) {
                    runCatching { activeSynthesizer?.StopSpeakingAsync() }
                }
            }
        }

        val modelDirectory = descriptor.modelDirectory
        if (request.text.isBlank()) {
            listener.onError(SynthesisError.BAD_REQUEST, "待合成文本为空")
            return handle
        }
        if (modelDirectory == null || !modelDirectory.isDirectory) {
            DiagnosticsLog.error(Category.ENGINE, "离线语音模型目录不存在", DiagnosticsLog.pathHint(modelDirectory?.absolutePath))
            listener.onError(SynthesisError.BAD_REQUEST, "离线语音模型目录不存在")
            return handle
        }
        val license = readEmbeddedLicense(descriptor.licenseFile) ?: settings.license()
        if (license.isNullOrBlank()) {
            DiagnosticsLog.warn(Category.ENGINE, "离线音色缺少许可证：${descriptor.systemName}")
            listener.onError(
                SynthesisError.LICENSE_REQUIRED,
                "离线音色缺少许可证，请在语音包放入 license.txt 或在设置中填写",
            )
            return handle
        }

        executor.execute {
            var config: EmbeddedSpeechConfig? = null
            var synthesizer: SpeechSynthesizer? = null
            var outputStream: com.microsoft.cognitiveservices.speech.audio.AudioOutputStream? = null
            var outputConfig: AudioConfig? = null
            val pcmBuffer = BoundedAudioBuffer()
            val limitFailure = AtomicReference<ResourceLimitException?>(null)
            try {
                config = EmbeddedSpeechConfig.fromPath(modelDirectory.absolutePath)
                config.setSpeechSynthesisVoice(descriptor.param, license)
                config.setSpeechSynthesisOutputFormat(
                    SpeechSynthesisOutputFormat.Raw24Khz16BitMonoPcm,
                )
                outputStream = com.microsoft.cognitiveservices.speech.audio.AudioOutputStream.createPushStream(
                    object : com.microsoft.cognitiveservices.speech.audio.PushAudioOutputStreamCallback() {
                        override fun write(data: ByteArray): Int {
                            if (cancelled.get() || closed.get() || limitFailure.get() != null) return 0
                            return try { pcmBuffer.write(data) }
                            catch (error: ResourceLimitException) {
                                limitFailure.compareAndSet(null, error)
                                synchronized(nativeLock) { runCatching { activeSynthesizer?.StopSpeakingAsync() } }
                                0
                            }
                        }
                        override fun close() = Unit
                    })
                outputConfig = AudioConfig.fromStreamOutput(outputStream)
                synthesizer = SpeechSynthesizer(config, outputConfig)
                synchronized(nativeLock) {
                    if (cancelled.get()) return@execute
                    activeSynthesizer = synthesizer
                }

                val result = synthesizer.SpeakSsml(buildSsml(descriptor, request))
                try {
                    limitFailure.get()?.let { throw it }
                    if (cancelled.get()) return@execute
                    if (result.reason != ResultReason.SynthesizingAudioCompleted) {
                        val details = runCatching {
                            SpeechSynthesisCancellationDetails.fromResult(result)
                        }.getOrNull()
                        val message = details?.errorDetails
                            ?.takeIf { it.isNotBlank() }
                            ?: details?.reason?.toString()
                            ?: "嵌入式语音合成失败"
                        details?.close()
                        listener.onError(SynthesisError.SYNTHESIS_FAILED, message)
                        return@execute
                    }

                    val raw = pcmBuffer.toByteArray()
                    AudioBudget.check(0, raw.size.toLong(), AudioBudget.NORMALIZED_PCM, "离线 PCM")
                    val pcm = PcmAudio.applyGain(raw, request.volume)
                    if (pcm.isEmpty()) {
                        listener.onError(SynthesisError.NO_AUDIO, "嵌入式语音正常结束但没有音频")
                        return@execute
                    }
                    listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                    var offset = 0
                    while (offset < pcm.size) {
                        if (cancelled.get() || closed.get()) return@execute
                        val length = minOf(CHUNK_BYTES, pcm.size - offset)
                        listener.onAudio(pcm, offset, length)
                        offset += length
                    }
                    if (!cancelled.get()) listener.onComplete()
                } finally {
                    result.close()
                }
            } catch (error: OutOfMemoryError) {
                synchronized(nativeLock) { runCatching { activeSynthesizer?.StopSpeakingAsync() } }
                if (!cancelled.get()) listener.onError(SynthesisError.RESOURCE_LIMIT, "离线音频内存不足")
            } catch (error: ResourceLimitException) {
                synchronized(nativeLock) { runCatching { activeSynthesizer?.StopSpeakingAsync() } }
                if (!cancelled.get()) listener.onError(SynthesisError.RESOURCE_LIMIT, error.message)
            } catch (error: Throwable) {
                DiagnosticsLog.error(Category.ENGINE, "嵌入式语音初始化或合成失败：${descriptor.systemName}", error.message?.take(200))
                if (!cancelled.get()) {
                    Log.w(TAG, "embedded speech failed", error)
                    listener.onError(
                        SynthesisError.SYNTHESIS_FAILED,
                        error.message ?: "离线语音合成失败",
                    )
                }
            } finally {
                synchronized(nativeLock) {
                    activeSynthesizer = null
                    runCatching { synthesizer?.close() }
                }
                runCatching { outputConfig?.close() }
                runCatching { outputStream?.close() }
                runCatching { config?.close() }
            }
        }
        return handle
    }

    override fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        executor.shutdownNow()
    }

    private fun buildSsml(descriptor: VoiceDescriptor, request: SynthesisRequest): String {
        val rate = Ssml.ratePercent(request.rate)
        val pitch = Ssml.pitchPercent(request.pitch, scale = 50f)
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' " +
            "xml:lang='${Ssml.escapeXml(descriptor.localeTag)}'>" +
            "<voice name='${Ssml.escapeXml(descriptor.param)}'>" +
            "<prosody rate='$rate' pitch='$pitch'>${Ssml.escapeXml(request.text)}</prosody>" +
            "</voice></speak>"
    }

    companion object {
        const val CODE = "microsoft"
        private const val TAG = "MicrosoftEmbeddedEngine"
        private const val CHUNK_BYTES = 8 * 1024

        init {
            runCatching { System.loadLibrary("c++_shared") }
        }
    }
}
