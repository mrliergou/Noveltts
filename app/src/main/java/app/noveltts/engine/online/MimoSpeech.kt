package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.data.online.MimoDefaults
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.SynthesisError
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64

internal object MimoSpeech {
    class Failure(val code: Int, message: String) : Exception(message)
    data class DecodedAudio(val pcm: ByteArray, val totalTokens: Long = 0L)
    private const val JSON_LIMIT = 24L * 1024 * 1024

    fun supportsStreaming(connection: OnlineConnection?): Boolean = connection != null &&
        connection.auth == "mimo-key" && connection.model == MimoDefaults.MODEL &&
        connection.origin + connection.path == MimoDefaults.ENDPOINT

    fun requestBody(model: String, voice: String, text: String, instruction: String, streaming: Boolean = false): String {
        require(text.isNotBlank()) { "朗读正文不能为空" }
        val messages = JSONArray()
        if (instruction.isNotBlank()) messages.put(JSONObject().put("role", "user").put("content", instruction))
        messages.put(JSONObject().put("role", "assistant").put("content", text))
        return JSONObject().put("model", model).put("stream", streaming).put("messages", messages)
            .put("audio", JSONObject().put("format", if (streaming) "pcm16" else "wav").put("voice", voice)).toString()
    }

    fun decode(body: ResponseBody, volume: Float, checkActive: () -> Unit): ByteArray =
        decodeWithUsage(body, volume, checkActive).pcm

    fun decodeWithUsage(body: ResponseBody, volume: Float, checkActive: () -> Unit,
        timing: app.noveltts.engine.RequestTiming? = null): DecodedAudio {
        timing?.enter("mimo-full-read")
        AudioBudget.check(0, body.contentLength().coerceAtLeast(0), JSON_LIMIT, "MiMo 响应")
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 响应读取中断")
                AudioBudget.check(out.size().toLong(), n.toLong(), JSON_LIMIT, "MiMo 响应")
                timing?.mark("mimo-body-first")
                timing?.add("mimo-body-bytes", n.toLong())
                out.write(buffer, 0, n)
            }
        }
        checkActive()
        timing?.enter("mimo-full-decode")
        return decodeJsonWithUsage(out.toString(Charsets.UTF_8.name()), volume, checkActive)
    }

    internal fun decodeJson(text: String, volume: Float, checkActive: () -> Unit): ByteArray =
        decodeJsonWithUsage(text, volume, checkActive).pcm

    internal fun decodeJsonWithUsage(text: String, volume: Float, checkActive: () -> Unit): DecodedAudio {
        try {
            AudioBudget.check(0, text.toByteArray().size.toLong(), JSON_LIMIT, "MiMo 响应")
            JsonInput.checkDepth(text)
            val root = JSONObject(text)
            if (root.has("error")) throw Failure(SynthesisError.SERVICE_ACCESS, "MiMo 返回业务错误，请检查模型和账号权限")
            val choices = root.getJSONArray("choices")
            if (choices.length() == 0) throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 未返回音频")
            val choice = choices.getJSONObject(0)
            when (choice.optString("finish_reason")) {
                "stop" -> Unit
                "length" -> throw Failure(SynthesisError.BAD_REQUEST, "MiMo 音频被截断，请缩短每段文字")
                "content_filter" -> throw Failure(SynthesisError.SERVICE_ACCESS, "MiMo 拒绝朗读本段内容")
                else -> throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 响应没有正常结束")
            }
            val encoded = choice.getJSONObject("message").getJSONObject("audio").getString("data")
            if (encoded.isEmpty()) throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 返回空音频")
            // Check the encoded length before allocating the decoded audio.
            AudioBudget.check(0, encoded.length.toLong(), ((AudioBudget.COMPRESSED + 2) / 3) * 4, "MiMo Base64 音频")
            checkActive()
            val wav = Base64.getDecoder().decode(encoded)
            AudioBudget.check(0, wav.size.toLong(), AudioBudget.COMPRESSED, "MiMo 音频")
            val tokens = root.optJSONObject("usage")?.optLong("total_tokens", 0L)?.coerceAtLeast(0L) ?: 0L
            return DecodedAudio(OnlineWav.decode(wav, volume, checkActive), tokens)
        } catch (e: Failure) { throw e }
        catch (e: ResourceLimitException) { throw e }
        catch (e: org.json.JSONException) { throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 响应缺少有效音频字段") }
        catch (e: IllegalArgumentException) { throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 返回的 Base64 或 WAV 格式不支持") }
    }
}
