package app.noveltts.engine

import app.noveltts.data.voicepack.OnlineVoiceAccess
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.api.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal data class VoiceCheckResult(val status: Int?, val message: String) {
    val passed get() = status == 200
    val pause get() = status == null
}

internal object PackVoiceCheck {
    const val TEXT = "春天到了，我们一起去公园散步。"
    fun eligible(v: VoiceDescriptor) = v.isOnline && v.userEnabled &&
        (!v.requiresAccount || v.accountStamp != null) &&
        (v.usable || v.onlineStatus == 403 || v.onlineStatus == OnlineVoiceAccess.PROBE_FAILED)

    fun failure(code: Int, message: String?): VoiceCheckResult = when (code) {
        403 -> VoiceCheckResult(403, "当前账号或音色被拒绝，可复测")
        400, 422 -> VoiceCheckResult(OnlineVoiceAccess.PROBE_FAILED, "服务拒绝本次音色测试（$code）")
        SynthesisError.UNSUPPORTED_AUDIO -> VoiceCheckResult(null, "返回音频格式异常，请检查服务后重试")
        SynthesisError.NO_AUDIO ->
            VoiceCheckResult(OnlineVoiceAccess.PROBE_FAILED, "本次未取得可用音频")
        401 -> VoiceCheckResult(null, "账号已失效，请重新连接")
        429, SynthesisError.BUSY -> VoiceCheckResult(null, "服务繁忙、限流或额度不足，请稍后降低频率重试")
        SynthesisError.SERVICE_ACCESS -> VoiceCheckResult(null, message ?: "请核对账号与音库权限")
        else -> VoiceCheckResult(null, "本次未能判断音色，请检查网络或服务后重试（$code）")
    }

    suspend fun test(timeoutMs: Long, speak: (SynthesisListener) -> SynthesisHandle): VoiceCheckResult =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var audible = false
                val handle = speak(object : SynthesisListener {
                    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = Unit
                    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                        if (!audible) for (i in offset until offset + length) {
                            if (pcm[i] != 0.toByte()) { audible = true; break }
                        }
                    }
                    override fun onComplete() = cont.resume(if (audible) VoiceCheckResult(200, "已取得非静音音频")
                        else failure(SynthesisError.NO_AUDIO, null))
                    override fun onError(code: Int, message: String?) = cont.resume(failure(code, message))
                })
                cont.invokeOnCancellation { handle.cancel() }
            }
        } ?: VoiceCheckResult(null, "本次请求超时，可稍后重试")

    /** One in flight. Shared failures stop the series without attributing them to untested speakers. */
    suspend fun run(voices: List<VoiceDescriptor>, intervalMs: Long, check: suspend (VoiceDescriptor) -> VoiceCheckResult,
        onStart: (VoiceDescriptor) -> Unit, onResult: (VoiceDescriptor, VoiceCheckResult) -> Unit) {
        require(intervalMs >= 0)
        for ((index, voice) in voices.withIndex()) {
            if (index > 0) delay(intervalMs)
            currentCoroutineContext().ensureActive()
            onStart(voice)
            val result = check(voice)
            currentCoroutineContext().ensureActive()
            onResult(voice, result)
            if (result.pause) break
        }
    }
}
