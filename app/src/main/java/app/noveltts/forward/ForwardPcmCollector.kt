package app.noveltts.forward

import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisListener
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class ForwardPcmCollector(
    private val maximumBytes: Long = 32L * 1024 * 1024,
    private val pcm: ByteArrayOutputStream = ByteArrayOutputStream(),
    private val context: ForwardRequestContext? = null,
) : SynthesisListener {
    private val done = CountDownLatch(1)
    private val lock = Any()
    private var failure: ForwardHttpException? = null
    private var finished = false

    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {
        // PCM16 is Android format 2; this collector also runs in JVM regressions.
        if (sampleRateHz != 24_000 || audioFormat != 2 || channelCount != 1)
            onError(SynthesisError.UNSUPPORTED_AUDIO, "不支持的 PCM 音频格式")
    }

    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) = synchronized(lock) {
        if (!finished) {
            try {
                AudioBudget.check(this.pcm.size().toLong(), length.toLong(), maximumBytes, "HTTP PCM")
                this.pcm.write(pcm, offset, length)
                if (length > 0 && this.pcm.size() == length) context?.let {
                    DiagnosticsLog.key(Category.SPEECH,
                        "HTTP 请求 ${it.id} 收到首块合成音频", "elapsed=${it.elapsedMs()}ms")
                }
            } catch (error: ResourceLimitException) {
                onError(SynthesisError.RESOURCE_LIMIT, error.message)
            } catch (error: OutOfMemoryError) {
                onError(SynthesisError.RESOURCE_LIMIT, "HTTP 音频内存不足")
            }
        }
        Unit
    }

    override fun onComplete() = synchronized(lock) { finished = true; done.countDown() }

    override fun onError(code: Int, message: String?) = synchronized(lock) {
        if (!finished) {
            val status = when (code) {
                SynthesisError.BAD_REQUEST, SynthesisError.NO_AUDIO -> 400
                SynthesisError.RESOURCE_LIMIT -> 413
                SynthesisError.BUSY -> 503
                SynthesisError.RETRY_BUDGET_EXHAUSTED -> 504
                else -> 500
            }
            val reason = when (code) {
                SynthesisError.NO_AUDIO -> "no_audio"
                SynthesisError.RETRY_BUDGET_EXHAUSTED -> "retry_budget_exhausted"
                else -> "synthesis_failed"
            }
            failure = ForwardHttpException(status, reason, message ?: "语音合成失败")
            finished = true
            done.countDown()
        }
    }

    fun await(context: ForwardRequestContext): ForwardAudio {
        while (!done.await(50, TimeUnit.MILLISECONDS)) context.ensureActive()
        context.ensureActive()
        return synchronized(lock) {
            failure?.let { throw it }
            if (pcm.size() == 0) throw ForwardHttpException(400, "no_audio", "未生成音频数据")
            try { ForwardAudio(24_000, pcm.toByteArray()) }
            catch (error: OutOfMemoryError) { throw ForwardHttpException(413, "synthesis_failed", "HTTP 音频内存不足") }
        }
    }
}
