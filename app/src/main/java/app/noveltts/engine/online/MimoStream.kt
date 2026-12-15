package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.engine.RequestTiming
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.SynthesisError
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.EOFException
import java.util.Base64

/** Bounded SSE decoding; audio remains PCM16LE/24 kHz/mono throughout the stream. */
internal object MimoStream {
    private const val EVENT_LIMIT = 1024L * 1024
    private const val RESPONSE_LIMIT = 48L * 1024 * 1024

    fun decode(body: ResponseBody, timing: RequestTiming, checkActive: () -> Unit, audio: (ByteArray) -> Unit): Long {
        val source = body.source()
        var received = 0L
        var pcmBytes = 0L
        var tokens = 0L
        var usageReported = false
        var sawTextDelta = false
        var finished = false
        var done = false
        val event = StringBuilder()
        fun consume() {
            if (event.isEmpty()) return
            checkActive()
            val data = event.toString().trim()
            event.setLength(0)
            if (data == "[DONE]") { done = true; return }
            timing.enter("mimo-sse-decode")
            try {
                JsonInput.checkDepth(data)
                val root = JSONObject(data)
                if (root.has("error")) throw MimoSpeech.Failure(SynthesisError.SERVICE_ACCESS, "MiMo 返回业务错误")
                root.optJSONObject("usage")?.let {
                    usageReported = true
                    tokens = it.optLong("total_tokens", 0).coerceAtLeast(0)
                }
                val choices = root.getJSONArray("choices")
                if (choices.length() == 0) return
                val choice = choices.getJSONObject(0)
                val delta = choice.optJSONObject("delta")
                if (delta?.optString("content")?.isNotEmpty() == true) sawTextDelta = true
                val encoded = delta?.optJSONObject("audio")?.optString("data").orEmpty()
                if (encoded.isNotEmpty()) {
                    if (finished) throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 结束后仍返回音频")
                    val pcm = Base64.getDecoder().decode(encoded)
                    if (pcm.size % 2 != 0) throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo PCM 帧不完整")
                    AudioBudget.check(pcmBytes, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "MiMo PCM")
                    pcmBytes += pcm.size
                    if (pcm.isNotEmpty()) {
                        timing.mark("mimo-audio-first")
                        timing.add("mimo-pcm-bytes", pcm.size.toLong())
                        audio(pcm)
                    }
                }
                if (!choice.isNull("finish_reason")) when (choice.getString("finish_reason")) {
                    "stop" -> { finished = true; timing.mark("mimo-finish") }
                    "length" -> throw MimoSpeech.Failure(SynthesisError.BAD_REQUEST, "MiMo 音频被截断，请缩短每段文字")
                    "content_filter" -> throw MimoSpeech.Failure(SynthesisError.SERVICE_ACCESS, "MiMo 拒绝朗读本段内容")
                    else -> throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 响应没有正常结束")
                }
            } catch (e: org.json.JSONException) {
                throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 流式响应格式无效")
            } catch (e: IllegalArgumentException) {
                throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 流式音频编码无效")
            }
        }
        while (!done) {
            checkActive()
            timing.enter("mimo-sse-read")
            val line = try { source.readUtf8LineStrict(EVENT_LIMIT) }
            catch (e: EOFException) {
                AudioBudget.check(0, source.buffer.size, EVENT_LIMIT, "MiMo SSE 行")
                if (source.buffer.size == 0L) { consume(); break }
                source.readUtf8()
            }
            timing.mark("mimo-sse-first")
            val size = line.toByteArray(Charsets.UTF_8).size.toLong() + 1
            AudioBudget.check(received, size, RESPONSE_LIMIT, "MiMo SSE 响应")
            received += size
            timing.add("mimo-body-bytes", size)
            if (line.isEmpty()) consume()
            else if (line.startsWith("data:")) {
                AudioBudget.check(event.length.toLong(), line.length.toLong(), EVENT_LIMIT, "MiMo SSE 事件")
                if (event.isNotEmpty()) event.append('\n')
                event.append(line.substring(5).removePrefix(" "))
            }
        }
        checkActive()
        if (pcmBytes == 0L && (sawTextDelta || finished)) {
            val usageHint = if (usageReported) "已记录本次用量（$tokens Token）" else "上游未返回用量，请核对控制台账单"
            throw MimoSpeech.Failure(
                if (sawTextDelta) SynthesisError.MODEL_MISMATCH else SynthesisError.UNSUPPORTED_AUDIO,
                if (sawTextDelta) "当前模型仅返回文本而未返回语音（$usageHint）；请在在线服务设置更换预置音色 TTS 模型"
                else "MiMo 流式响应未返回可播放音频（$usageHint）",
                reportedTokens = tokens,
                usageReported = usageReported,
            )
        }
        if (!finished || pcmBytes == 0L) throw MimoSpeech.Failure(
            SynthesisError.UNSUPPORTED_AUDIO,
            "MiMo 流式音频不完整",
            reportedTokens = tokens,
            usageReported = usageReported,
        )
        timing.mark("mimo-sse-done")
        return tokens
    }
}
