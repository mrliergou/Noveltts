package app.noveltts.engine.online

import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.edge.EdgeGec
import app.noveltts.engine.edge.Mp3FrameFramer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.Locale

/**
 * 火山翻译在线 TTS 协议适配（`huoshan`）。
 *
 * 协议：POST JSON `{speaker, language, text}` → `{audio:{data:base64(WAV|MP3)}}`。
 * 匿名可用，不需要 Key 或 Cookie；`tts.other.*` 音色通常返回 24 kHz 单声道 PCM16 WAV，
 * 部分传统音色（如 `zh_male_*`、`jp_male_*`）返回 MP3，均由适配器按句分段并统一转为 24 kHz 单声道 PCM16。
 */
internal object HuoshanSpeech {
    const val ORIGIN = "https://translate.volcengine.com"
    const val PATH = "/crx/tts/v1/"
    const val MAX_CHUNK_CHARS = 300
    internal const val EXTENSION_ORIGIN = "chrome-extension://klgfhbiooeogdfodpopgppeadghjjemk"
    internal val USER_AGENT: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/${EdgeGec.CHROMIUM_MAJOR_VERSION}.0.0.0 Safari/537.36"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val LANGUAGE = Regex("[a-z]{2,3}")

    enum class AudioFormat { WAV, MP3 }
    data class DecodedAudio(val bytes: ByteArray, val format: AudioFormat)
    class Failure(val code: Int, message: String) : Exception(message)

    /** 以 locale 的 language 子标签作为 `language` 字段；缺失或非法时退回 `en`。 */
    fun languageFor(localeTag: String): String =
        localeTag.trim().split('-', '_').firstOrNull()?.lowercase(Locale.ROOT)
            ?.takeIf { LANGUAGE.matches(it) } ?: "en"

    /**
     * 按 [maxChars] 切分长文本：绝不拆断代理对，优先在句末标点或换行处切分，
     * 避免单次响应 JSON 撞破 16 MiB 缓冲上限或触发服务端长文本拒单（status_code=400）。
     */
    fun chunks(text: String, maxChars: Int = MAX_CHUNK_CHARS): List<String> {
        require(maxChars > 0) { "分段上限必须为正数" }
        if (text.isBlank()) throw Failure(SynthesisError.BAD_REQUEST, "待合成文本为空")
        val parts = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = start
            var boundary = start
            var count = 0
            while (end < text.length) {
                val cp = text.codePointAt(end)
                val step = Character.charCount(cp)
                if (count + step > maxChars && end > start) break
                end += step
                count += step
                if (cp <= Char.MAX_VALUE.code && cp.toChar() in "。！？；.!?;…\n") {
                    boundary = end
                }
            }
            val cut = if (end < text.length && boundary > start) boundary else end
            val piece = text.substring(start, cut)
            if (piece.isNotBlank()) parts.add(piece)
            start = cut
        }
        if (parts.isEmpty()) throw Failure(SynthesisError.BAD_REQUEST, "待合成文本为空")
        return parts
    }

    fun request(
        origin: String,
        path: String,
        providerVoiceId: String,
        localeTag: String,
        text: String,
    ): Request {
        require(providerVoiceId.isNotBlank()) { "缺少火山音色编号" }
        val payload = JSONObject()
            .put("speaker", providerVoiceId)
            .put("language", languageFor(localeTag))
            .put("text", text)
            .toString()
        return Request.Builder()
            .url(origin + path)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Origin", EXTENSION_ORIGIN)
            .header("Sec-Fetch-Site", "cross-site")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("User-Agent", USER_AGENT)
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
    }

    /** 有界读取响应正文，避免未知长度/异常大的 JSON 响应直接进入内存。 */
    fun readBody(body: ResponseBody, checkActive: () -> Unit): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException("火山语音响应为空")
                AudioBudget.check(total, n.toLong(), AudioBudget.COMPRESSED, "在线音频")
                total += n
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    /** 解析响应 JSON 的 `audio.data`，按魔数识别 WAV 或 MP3 并返回解码后的音频字节。 */
    fun decodeAudio(responseBody: String): DecodedAudio {
        val root = try {
            JSONObject(responseBody)
        } catch (_: Exception) {
            throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "火山语音响应不是有效 JSON")
        }
        val baseResp = root.optJSONObject("base_resp")
        val status = baseResp?.optInt("status_code", 0) ?: 0
        if (status != 0) {
            val detail = baseResp?.optString("status_message").orEmpty().take(120)
            val mappedCode = when (status) {
                400 -> SynthesisError.BAD_REQUEST
                429 -> 429
                else -> SynthesisError.SYNTHESIS_FAILED
            }
            val prefix = when (status) {
                400 -> "火山语音拒绝本次请求参数或文本长度（400）"
                429 -> "火山语音服务限流，请稍后重试（429）"
                else -> "火山语音服务返回错误 $status"
            }
            throw Failure(mappedCode, prefix + if (detail.isBlank()) "" else "：$detail")
        }
        val encoded = root.optJSONObject("audio")?.optString("data").orEmpty()
        if (encoded.isBlank()) throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "火山语音响应缺少音频")
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "火山语音音频 Base64 无效")
        }
        val format = detectFormat(bytes)
            ?: throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "火山语音返回了不支持的音频格式")
        val limit = if (format == AudioFormat.WAV) AudioBudget.RAW_PCM else AudioBudget.COMPRESSED
        AudioBudget.check(0, bytes.size.toLong(), limit, "在线音频")
        return DecodedAudio(bytes, format)
    }

    private fun detectFormat(bytes: ByteArray): AudioFormat? {
        if (bytes.size >= 44 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
        ) {
            return AudioFormat.WAV
        }
        if (bytes.size >= 10 && String(bytes, 0, 3, Charsets.US_ASCII) == "ID3") {
            return AudioFormat.MP3
        }
        if (Mp3FrameFramer.parseHeader(bytes, 0) != null) {
            return AudioFormat.MP3
        }
        return null
    }
}
