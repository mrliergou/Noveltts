package app.noveltts.forward

import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineLimitException
import app.noveltts.domain.RuleProcessException
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.PcmAudio
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONArray
import org.json.JSONObject

/** 合成出来的单声道 16-bit PCM。 */
internal data class ForwardAudio(val sampleRateHz: Int, val pcm: ByteArray)

/**
 * HTTP 层唯一的引擎依赖。
 *
 * 真正实现见 [EngineForwardBackend]（在 ForwardServer.kt）；单测里换成假实现即可，
 * 不依赖 Android 运行时。
 */
internal interface ForwardSynthesisBackend {
    /** 当前可用音色列表。 */
    fun voices(): List<VoiceDescriptor>

    /**
     * 合成一段文本。
     *
     * @param voiceId 已确认可用的音色；null 表示使用默认旁白音色
     * @throws ForwardHttpException 音色不存在、引擎失败等可返回给调用方的错误
     */
    fun synthesize(
        voiceId: String?,
        text: String,
        rate: Float,
        pitch: Float,
        volume: Float,
        context: ForwardRequestContext = ForwardRequestContext(),
    ): ForwardAudio
}

/**
 * 极简 HTTP/1.1 请求处理：一条连接一次请求，处理完即关闭（Connection: close）。
 *
 * 路由：
 * - GET  /health  健康检查（不需要 token）
 * - GET  /voices  音色列表
 * - GET|POST /tts 合成，返回 audio/wav
 * - GET /legado 导出配置，GET /legado/import 仅供本机一次性导入
 */
internal class TtsHttpHandler(
    private val backend: ForwardSynthesisBackend,
    private val imports: LegadoImportLinks? = null,
    private val config: () -> ForwardConfig,
) {

    fun handle(input: InputStream, output: OutputStream, context: ForwardRequestContext = ForwardRequestContext(),
        loopbackPeer: Boolean = false, canRespond: () -> Boolean = { true }) {
        val requestInput = context.guardInput(input)
        context.setStage("read-request")
        try {
            context.ensureActive()
            val snapshot = config()
            val token = snapshot.token
            context.ensureActive()
            val requestLine = ForwardProtocol.readLine(requestInput, ForwardProtocol.MAX_LINE_BYTES) ?: return
            val request = ForwardProtocol.parseRequestLine(requestLine)
                ?: throw ForwardHttpException(400, "bad_request", "无法解析请求行")
            val headers = ForwardProtocol.readHeaders(requestInput)
            validateSource(headers, snapshot)
            val target = ForwardProtocol.splitTarget(request.target)
            val query = ForwardProtocol.parseQuery(target.query)
            when (target.path) {
                "/health" -> {
                    requireMethod(request.method, "GET")
                    handleHealth(output, context)
                }

                "/voices" -> {
                    requireAuthorized(token, headers, query)
                    requireMethod(request.method, "GET")
                    handleVoices(output, context)
                }

                "/tts" -> {
                    requireAuthorized(token, headers, query)
                    DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 收到合成请求", "elapsed=${context.elapsedMs()}ms")
                    handleTts(output, request.method, requestInput, headers, query, context)
                    return
                }
                "/legado", "/legado/import" -> {
                    requireMethod(request.method, "GET")
                    if (target.path == "/legado/import") {
                        // Host is supplied by the caller. Use the actual socket peer even on a LAN listener.
                        if (!loopbackPeer) throw ForwardHttpException(403, "local_only", "仅允许本机导入")
                        if (imports?.redeem(query["ticket"], snapshot) != true)
                            throw ForwardHttpException(401, "invalid_ticket", "导入链接已失效，请从 NovelTTS 重新导入")
                    } else {
                        requireAuthorized(token, headers, query)
                    }
                    writeResponse(output, 200, "application/json; charset=utf-8",
                        LegadoIntegration.configJson(snapshot).toByteArray(Charsets.UTF_8),
                        listOf("Cache-Control" to "no-store"), context)
                }

                else -> throw ForwardHttpException(404, "not_found", "未知路径：${target.path}")
            }
            context.finish()
        } catch (error: Exception) {
            val candidate = when (error) {
                is ForwardHttpException -> error
                is RuleProcessException -> when (error.reason) {
                    RuleProcessException.Reason.TIMEOUT -> ForwardHttpException(504, "rules_timeout", "规则处理超时")
                    RuleProcessException.Reason.UNAVAILABLE -> ForwardHttpException(503, "rules_unavailable", "规则进程不可用")
                    RuleProcessException.Reason.CANCELLED -> ForwardHttpException(503, "rules_cancelled", "规则请求已取消")
                }
                is PipelineLimitException -> ForwardHttpException(400, "rules_limit", error.message ?: "规则处理失败")
                is java.io.IOException if context.responseBytes > 0 ->
                    ForwardHttpException(499, "response_interrupted", "响应写出中断")
                else -> ForwardHttpException(500, "internal_error", "服务内部错误")
            }
            val failure = context.fail(candidate, error.takeUnless { it is ForwardHttpException })
            // 第一次 write 也可能只写出部分响应头。此后不能再发第二组响应头。
            if (context.responseBytes == 0L && failure.status != 499 && failure.code != "service_stopped" && canRespond()) {
                writeJsonError(output, failure, context)
            }
        }
    }

    private fun handleHealth(output: OutputStream, context: ForwardRequestContext) {
        val count = backend.voices().count { it.usable }
        writeJson(output, 200, JSONObject().put("status", "ok").put("voices", count), context)
    }

    private fun validateSource(headers: Map<String, String>, snapshot: ForwardConfig) {
        if (headers.containsKey("origin"))
            throw ForwardHttpException(403, "browser_origin_denied", "不接受浏览器跨源请求")
        val authority = headers["host"] ?: return
        val uri = runCatching { java.net.URI("http://$authority") }.getOrNull()
        if (uri == null || uri.host.isNullOrBlank() || uri.userInfo != null ||
            !uri.rawPath.isNullOrEmpty() || uri.query != null || uri.fragment != null)
            throw ForwardHttpException(400, "invalid_host", "Host 格式无效")
        if (snapshot.host == "127.0.0.1" && uri.host.lowercase() !in setOf("127.0.0.1", "localhost", "[::1]", "::1"))
            throw ForwardHttpException(403, "host_denied", "本机监听只接受本机 Host")
    }

    private fun handleVoices(output: OutputStream, context: ForwardRequestContext) {
        val array = JSONArray()
        for (voice in backend.voices()) {
            array.put(
                JSONObject()
                    .put("systemName", voice.systemName)
                    .put("displayName", voice.displayName)
                    .put("engineCode", voice.engineCode)
                    .put("isOnline", voice.isOnline)
                    .put("usable", voice.usable)
                    .put("locale", voice.localeTag),
            )
        }
        writeJson(output, 200, JSONObject().put("voices", array), context)
    }

    private fun handleTts(
        output: OutputStream,
        method: String,
        input: InputStream,
        headers: Map<String, String>,
        query: Map<String, String>,
        context: ForwardRequestContext,
    ) {
        context.setStage("parse-tts-request")
        val params = when (method) {
            "POST" -> {
                val body = ForwardProtocol.readBody(input, headers)
                ForwardProtocol.parseTtsJson(String(body, Charsets.UTF_8))
            }

            "GET" -> ForwardProtocol.parseTtsQuery(query)
            else -> throw ForwardHttpException(405, "method_not_allowed", "/tts 只支持 GET 与 POST", allow = "GET, POST")
        }
        context.setStage("synthesize")
        context.beginSynthesis()
        val audio: ForwardAudio
        var delivered = false
        try {
            audio = backend.synthesize(params.voice, params.text, params.rate, params.pitch, params.volume, context)
            writeAudio(output, audio, context)
            delivered = context.finish()
        } finally {
            // 合成失败也要释放提交顺序。只有完整刷出且赢得终态裁决的响应才可更新对话记忆。
            context.onAudioResponse?.invoke(delivered)
        }
        if (delivered) {
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 已写出音频响应",
                "status=200 bytes=${audio.pcm.size} elapsed=${context.elapsedMs()}ms")
        }
    }

    private fun writeAudio(output: OutputStream, audio: ForwardAudio, context: ForwardRequestContext) {
        context.ensureActive()
        context.setStage("write-audio-response")
        val header = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n" +
            "Content-Length: ${PcmAudio.wavTotalBytes(audio.pcm.size)}\r\nCache-Control: no-store\r\n" +
            "Content-Disposition: inline; filename=\"tts.wav\"\r\nConnection: close\r\n\r\n"
        val headerBytes = header.toByteArray(Charsets.US_ASCII)
        val wavHeader = PcmAudio.wavHeader(audio.pcm.size, audio.sampleRateHz)
        context.beginResponse(headerBytes.size.toLong() + wavHeader.size + audio.pcm.size)
        writeCounted(output, headerBytes, context)
        writeCounted(output, wavHeader, context)
        writeCounted(output, audio.pcm, context)
    }

    private fun writeCounted(output: OutputStream, bytes: ByteArray, context: ForwardRequestContext) {
        if (bytes.isEmpty()) return
        context.ensureActive()
        output.write(bytes, 0, bytes.size)
        context.ensureActive()
        // Production wraps the socket in BufferedOutputStream; flush before recording so buffered bytes are not counted as sent.
        output.flush()
        context.recordFlush(bytes.size)
    }

    private fun requireAuthorized(expected: String, headers: Map<String, String>, query: Map<String, String>) {
        val provided = ForwardProtocol.requestToken(headers, query)
        if (!ForwardProtocol.isAuthorized(expected, provided)) {
            throw ForwardHttpException(401, "unauthorized", "访问令牌无效")
        }
    }

    private fun requireMethod(actual: String, expected: String) {
        if (actual != expected) {
            throw ForwardHttpException(405, "method_not_allowed", "只支持 $expected", allow = expected)
        }
    }

    private fun writeJson(output: OutputStream, status: Int, payload: JSONObject, context: ForwardRequestContext) {
        writeResponse(
            output = output,
            status = status,
            contentType = "application/json; charset=utf-8",
            body = payload.toString().toByteArray(Charsets.UTF_8),
            extraHeaders = listOf("Cache-Control" to "no-store"),
            context = context,
        )
    }

    private fun writeJsonError(output: OutputStream, failure: ForwardHttpException, context: ForwardRequestContext) {
        val payload = JSONObject().put("error", failure.code).put("message", failure.message.orEmpty().take(300))
        val flushed = try {
            writeResponse(
                output = output,
                status = failure.status,
                contentType = "application/json; charset=utf-8",
                body = payload.toString().toByteArray(Charsets.UTF_8),
                extraHeaders = listOfNotNull(
                    "Cache-Control" to "no-store",
                    failure.allow?.let { "Allow" to it },
                ),
            )
            true
        } catch (_: java.io.IOException) { false }
        DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 错误响应写回", "flushed=$flushed")
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: List<Pair<String, String>> = emptyList(),
        context: ForwardRequestContext? = null,
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            for ((name, value) in extraHeaders) {
                append(name).append(": ").append(value).append("\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }
        val bytes = header.toByteArray(Charsets.US_ASCII)
        context?.beginResponse(bytes.size.toLong() + body.size)
        output.write(bytes)
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        499 -> "Client Closed Request"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "Error"
    }
}
