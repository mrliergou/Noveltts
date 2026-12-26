package app.noveltts.forward

import app.noveltts.data.voicepack.VoiceDescriptor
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
        loopbackPeer: Boolean = false) {
        val requestInput = context.guardInput(input)
        context.setStage("read-request")
        val responseProgress = ResponseWriteProgress()
        try {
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
                    handleHealth(output)
                }

                "/voices" -> {
                    requireAuthorized(token, headers, query)
                    requireMethod(request.method, "GET")
                    handleVoices(output)
                }

                "/tts" -> {
                    requireAuthorized(token, headers, query)
                    DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 收到合成请求", "elapsed=${context.elapsedMs()}ms")
                    handleTts(output, request.method, requestInput, headers, query, context, responseProgress)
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
                        listOf("Cache-Control" to "no-store"))
                }

                else -> throw ForwardHttpException(404, "not_found", "未知路径：${target.path}")
            }
        } catch (error: ForwardHttpException) {
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 处理失败",
                "stage=${context.currentStage}${responseProgress.detailSuffix()} status=${error.status} code=${error.code}")
            writeJsonError(output, error.status, error.code, error.message.orEmpty(), error.allow)
        } catch (error: Exception) {
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 处理失败",
                "stage=${context.currentStage}${responseProgress.detailSuffix()} error=${error.javaClass.simpleName} · ${error.message?.take(160).orEmpty()}")
            writeJsonError(output, 500, "internal_error", "服务内部错误")
        }
    }

    private fun handleHealth(output: OutputStream) {
        val count = backend.voices().count { it.usable }
        writeJson(output, 200, JSONObject().put("status", "ok").put("voices", count))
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

    private fun handleVoices(output: OutputStream) {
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
        writeJson(output, 200, JSONObject().put("voices", array))
    }

    private fun handleTts(
        output: OutputStream,
        method: String,
        input: InputStream,
        headers: Map<String, String>,
        query: Map<String, String>,
        context: ForwardRequestContext,
        responseProgress: ResponseWriteProgress,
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
        val audio = backend.synthesize(params.voice, params.text, params.rate, params.pitch, params.volume, context)
        context.ensureActive()
        context.setStage("write-audio-response")
        val header = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n" +
            "Content-Length: ${PcmAudio.wavTotalBytes(audio.pcm.size)}\r\nCache-Control: no-store\r\n" +
            "Content-Disposition: inline; filename=\"tts.wav\"\r\nConnection: close\r\n\r\n"
        val headerBytes = header.toByteArray(Charsets.US_ASCII)
        val wavHeader = PcmAudio.wavHeader(audio.pcm.size, audio.sampleRateHz)
        responseProgress.begin(headerBytes.size.toLong() + wavHeader.size + audio.pcm.size)
        writeCounted(output, headerBytes, responseProgress)
        writeCounted(output, wavHeader, responseProgress)
        writeCounted(output, audio.pcm, responseProgress)
        DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 已写出音频响应",
            "status=200 bytes=${audio.pcm.size} elapsed=${context.elapsedMs()}ms")
    }

    private fun writeCounted(output: OutputStream, bytes: ByteArray, progress: ResponseWriteProgress) {
        if (bytes.isEmpty()) return
        output.write(bytes, 0, bytes.size)
        // Production wraps the socket in BufferedOutputStream; flush before recording so buffered bytes are not counted as sent.
        output.flush()
        progress.record(bytes.size)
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

    private fun writeJson(output: OutputStream, status: Int, payload: JSONObject) {
        writeResponse(
            output = output,
            status = status,
            contentType = "application/json; charset=utf-8",
            body = payload.toString().toByteArray(Charsets.UTF_8),
            extraHeaders = listOf("Cache-Control" to "no-store"),
        )
    }

    private fun writeJsonError(output: OutputStream, status: Int, code: String, message: String, allow: String? = null) {
        val payload = JSONObject().put("error", code).put("message", message.take(300))
        runCatching {
            writeResponse(
                output = output,
                status = status,
                contentType = "application/json; charset=utf-8",
                body = payload.toString().toByteArray(Charsets.UTF_8),
                extraHeaders = listOfNotNull(
                    "Cache-Control" to "no-store",
                    allow?.let { "Allow" to it },
                ),
            )
        }
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: List<Pair<String, String>> = emptyList(),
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
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private class ResponseWriteProgress {
        var writtenBytes: Long = 0L
            private set
        var totalBytes: Long = 0L
            private set

        fun begin(total: Long) {
            writtenBytes = 0L
            totalBytes = total
        }

        fun record(bytes: Int) {
            writtenBytes += bytes
        }

        fun detailSuffix(): String = if (totalBytes == 0L) "" else
            " response-bytes-written=$writtenBytes response-bytes-total=$totalBytes"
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
