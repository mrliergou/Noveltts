package app.noveltts.engine.online

import android.content.Context
import app.noveltts.data.voicepack.PackInput
import app.noveltts.engine.api.*
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

internal object BaiduSpeech {
    private val gbk = Charset.forName("GBK")
    private const val MAX_TEXT_BYTES = 1023
    class Failure(val status: Int, message: String) : IOException(message)

    @Synchronized fun installationId(context: Context): String {
        val prefs = context.getSharedPreferences("noveltts.baidu.client", Context.MODE_PRIVATE)
        return prefs.getString("cuid", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("cuid", it).commit()) { "无法保存语音服务客户端标识" }
        }
    }

    /** Never split a surrogate pair. Retain the original text and prefer the last sentence boundary. */
    fun chunks(text: String): List<String> {
        if (text.isBlank()) throw Failure(SynthesisError.BAD_REQUEST, "待合成文本为空")
        val parts = mutableListOf<String>()
        var start = 0
        val encoder = gbk.newEncoder()
        while (start < text.length) {
            var end = start
            var boundary = start
            var bytes = 0
            while (end < text.length) {
                val cp = text.codePointAt(end)
                val next = end + Character.charCount(cp)
                val size = if (cp < 128) 1 else {
                    val s = text.substring(end, next)
                    if (encoder.canEncode(s)) s.toByteArray(gbk).size else s.toByteArray(Charsets.UTF_8).size
                }
                if (bytes + size > MAX_TEXT_BYTES) break
                bytes += size
                end = next
                if (cp <= Char.MAX_VALUE.code && cp.toChar() in "。！？；.!?;\n") boundary = end
            }
            val cut = if (end < text.length && boundary > start) boundary else end
            parts.add(text.substring(start, cut))
            start = cut
        }
        return parts
    }

    fun form(url: String, token: String, cuid: String, per: String, text: String, request: SynthesisRequest): Request {
        val body = FormBody.Builder().add("tex", URLEncoder.encode(text, "UTF-8"))
            .add("tok", token).add("cuid", cuid).add("ctp", "1").add("lan", "zh").add("per", per)
            .add("spd", (5 * request.rate).roundToInt().coerceIn(0, 15).toString())
            .add("pit", (5 * request.pitch).roundToInt().coerceIn(0, 15).toString())
            .add("vol", "5").add("aue", "6").build()
        return Request.Builder().url(url).post(body).build()
    }

    fun serviceFailure(json: JSONObject): Failure {
        val code = json.optInt("err_no", json.optInt("error_code", -1))
        return when (code) {
            110, 111 -> Failure(401, "百度访问令牌失效，请重新连接")
            6 -> Failure(SynthesisError.SERVICE_ACCESS, "此应用尚无百度语音合成权限")
            502 -> Failure(SynthesisError.SERVICE_ACCESS, "百度未通过鉴权，请核对令牌和当前音库额度（502）")
            13, 15, 16, 17, 18, 19 -> Failure(429, "百度限流或额度不足（$code）")
            501 -> Failure(400, "百度拒绝本次请求参数（501）")
            513 -> Failure(SynthesisError.BAD_REQUEST, "百度拒绝本次文本（513）")
            else -> Failure(SynthesisError.SYNTHESIS_FAILED, "百度合成失败（$code）")
        }
    }

    fun synthesize(url: String, token: String, cuid: String, per: String, request: SynthesisRequest,
        execute: (Request) -> Response, checkActive: () -> Unit): ByteArray {
        val pcm = ByteArrayOutputStream()
        for (part in chunks(request.text)) {
            checkActive()
            execute(form(url, token, cuid, per, part, request)).use { response ->
                if (!response.isSuccessful) throw Failure(response.code, httpStatus(response.code))
                val body = response.body ?: throw Failure(SynthesisError.NO_AUDIO, "百度未返回音频")
                val source = body.source()
                val json = body.contentType()?.subtype?.contains("json", true) == true ||
                    (source.request(1) && source.buffer[0] == '{'.code.toByte())
                if (json) {
                    val bytes = PackInput.readBytes(source.inputStream(), 64 * 1024L)
                    throw serviceFailure(JSONObject(bytes.toString(Charsets.UTF_8)))
                }
                AudioBudget.check(0, body.contentLength().coerceAtLeast(0), AudioBudget.COMPRESSED, "百度音频")
                val wav = PackInput.readBytes(source.inputStream(), AudioBudget.COMPRESSED)
                val samples = try { OnlineWav.decode(wav, request.volume, checkActive) }
                    catch (e: IllegalArgumentException) { throw Failure(SynthesisError.UNSUPPORTED_AUDIO, "百度未返回可解码的 WAV") }
                AudioBudget.check(pcm.size().toLong(), samples.size.toLong(), AudioBudget.NORMALIZED_PCM, "百度合成")
                pcm.write(samples)
            }
        }
        return pcm.toByteArray()
    }

    suspend fun exchangeToken(apiKey: String, secretKey: String, client: OkHttpClient = onlineClient): String = suspendCancellableCoroutine { cont ->
        val body = FormBody.Builder().add("grant_type", "client_credentials")
            .add("client_id", apiKey).add("client_secret", secretKey).build()
        val call = client.newCall(Request.Builder().url("https://aip.baidubce.com/oauth/2.0/token").post(body).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(IOException("无法连接百度授权服务"))
            }
            override fun onResponse(call: Call, response: Response) {
                val token = try { response.use {
                    if (!it.isSuccessful) throw IOException()
                    val stream = it.body?.byteStream() ?: throw IOException()
                    JSONObject(PackInput.readBytes(stream, 65536).toString(Charsets.UTF_8)).getString("access_token")
                        .also { value -> require(value.isNotBlank() && value.length <= 8192) }
                } } catch (e: Exception) {
                    cont.resumeWithException(IOException("百度未签发令牌，请核对应用的 API Key 和 Secret Key"))
                    return
                }
                cont.resume(token)
            }
        })
    }
}
