package app.noveltts.forward

import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineLimitException
import app.noveltts.domain.PipelineSegment
import app.noveltts.domain.RuleProcessException
import app.noveltts.engine.MultiSegmentSynthesizer
import app.noveltts.engine.PlannedSegment
import app.noveltts.engine.api.PcmAudio
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * HTTP 转发服务的纯逻辑与请求处理测试。
 *
 * 不监听真实端口：用 ByteArrayInputStream/ByteArrayOutputStream 直接驱动 [TtsHttpHandler]，
 * 引擎换成假实现。这样 CI 里也不会因为 socket 权限失败。
 */
class ForwardServerTest {

    // ---------- 令牌 ----------

    @Test
    fun tokenComesFromHeaderOrQuery() {
        assertEquals("abc", ForwardProtocol.requestToken(mapOf("x-token" to "abc"), emptyMap()))
        assertEquals("abc", ForwardProtocol.requestToken(mapOf("authorization" to "Bearer abc"), emptyMap()))
        assertEquals("abc", ForwardProtocol.requestToken(mapOf("authorization" to "bearer  abc"), emptyMap()))
        assertEquals("abc", ForwardProtocol.requestToken(emptyMap(), mapOf("token" to "abc")))
        assertEquals("abc", ForwardProtocol.requestToken(emptyMap(), mapOf("token" to " abc ")))
        assertNull(ForwardProtocol.requestToken(mapOf("authorization" to "Basic abc"), emptyMap()))
        assertNull(ForwardProtocol.requestToken(emptyMap(), emptyMap()))
    }

    @Test
    fun headerTokenWinsOverQueryToken() {
        assertEquals(
            "header",
            ForwardProtocol.requestToken(mapOf("x-token" to "header"), mapOf("token" to "query")),
        )
    }

    @Test
    fun blankExpectedTokenAcceptsAnything() {
        assertTrue(ForwardProtocol.isAuthorized("", null))
        assertTrue(ForwardProtocol.isAuthorized("", "whatever"))
        assertTrue(ForwardProtocol.isAuthorized("abc", "abc"))
        assertFalse(ForwardProtocol.isAuthorized("abc", null))
        assertFalse(ForwardProtocol.isAuthorized("abc", "abd"))
    }

    // ---------- 请求行 / 路径 / query ----------

    @Test
    fun parsesRequestLine() {
        val request = ForwardProtocol.parseRequestLine("get /tts?text=hi HTTP/1.1")
        assertNotNull(request)
        assertEquals("GET", request!!.method)
        assertEquals("/tts?text=hi", request.target)
        assertNull(ForwardProtocol.parseRequestLine(""))
        assertNull(ForwardProtocol.parseRequestLine("GET"))
    }

    @Test
    fun splitsTargetAndNormalizesPath() {
        val queryTarget = ForwardProtocol.splitTarget("/tts?text=hi")
        assertEquals("/tts", queryTarget.path)
        assertEquals("text=hi", queryTarget.query)

        val absolute = ForwardProtocol.splitTarget("http://127.0.0.1:8080/tts?text=hi")
        assertEquals("/tts", absolute.path)
        assertEquals("text=hi", absolute.query)

        assertEquals("/tts", ForwardProtocol.splitTarget("/tts/").path)
        assertEquals("/", ForwardProtocol.splitTarget("").path)
        assertEquals("/voices", ForwardProtocol.splitTarget("/voices").path)
        assertNull(ForwardProtocol.splitTarget("/tts").query)
    }

    @Test
    fun parsesQueryWithUrlDecoding() {
        val query = ForwardProtocol.parseQuery(
            "text=%E4%BD%A0%E5%A5%BD%20world&rate=1.2&voice=a%3Ab&empty=",
        )
        assertEquals("你好 world", query["text"])
        assertEquals("1.2", query["rate"])
        assertEquals("a:b", query["voice"])
        assertEquals("", query["empty"])
        assertTrue(ForwardProtocol.parseQuery(null).isEmpty())
        assertTrue(ForwardProtocol.parseQuery("").isEmpty())
    }

    // ---------- JSON 入参 ----------

    @Test
    fun jsonDefaultsToWavAndNeutralParams() {
        val params = ForwardProtocol.parseTtsJson("""{"text":"  你好世界  "}""")
        assertEquals("你好世界", params.text)
        assertNull(params.voice)
        assertEquals(1f, params.rate, 0.0001f)
        assertEquals(1f, params.pitch, 0.0001f)
        assertEquals(1f, params.volume, 0.0001f)
        assertEquals("wav", params.format)
    }

    @Test
    fun jsonRejectsMissingText() {
        val error = expectHttpError { ForwardProtocol.parseTtsJson("""{"voice":"x"}""") }
        assertEquals(400, error.status)
        assertEquals("text_required", error.code)
    }

    @Test
    fun jsonRejectsMp3Format() {
        val error = expectHttpError { ForwardProtocol.parseTtsJson("""{"text":"hi","format":"mp3"}""") }
        assertEquals(400, error.status)
        assertEquals("unsupported_format", error.code)
        assertTrue(error.message.orEmpty().contains("wav"))
    }

    @Test
    fun jsonRejectsBadNumbers() {
        val notANumber = expectHttpError { ForwardProtocol.parseTtsJson("""{"text":"hi","rate":"fast"}""") }
        assertEquals(400, notANumber.status)
        assertEquals("invalid_param", notANumber.code)

        val outOfRange = expectHttpError { ForwardProtocol.parseTtsJson("""{"text":"hi","volume":2}""") }
        assertEquals(400, outOfRange.status)
        assertEquals("invalid_param", outOfRange.code)
    }

    @Test
    fun jsonRejectsMalformedBody() {
        val malformed = expectHttpError { ForwardProtocol.parseTtsJson("not json") }
        assertEquals("invalid_json", malformed.code)

        val blank = expectHttpError { ForwardProtocol.parseTtsJson("   ") }
        assertEquals("invalid_json", blank.code)
    }

    // ---------- query 入参 ----------

    @Test
    fun queryParamsAreValidated() {
        val params = ForwardProtocol.parseTtsQuery(
            mapOf("text" to "你好", "voice" to "noveltts:p:e:v", "rate" to "1.5", "volume" to "0.8"),
        )
        assertEquals("你好", params.text)
        assertEquals("noveltts:p:e:v", params.voice)
        assertEquals(1.5f, params.rate, 0.0001f)
        assertEquals(0.8f, params.volume, 0.0001f)

        val missing = expectHttpError { ForwardProtocol.parseTtsQuery(emptyMap()) }
        assertEquals("text_required", missing.code)

        val mp3 = expectHttpError { ForwardProtocol.parseTtsQuery(mapOf("text" to "hi", "format" to "mp3")) }
        assertEquals("unsupported_format", mp3.code)

        val badRate = expectHttpError { ForwardProtocol.parseTtsQuery(mapOf("text" to "hi", "rate" to "abc")) }
        assertEquals("invalid_param", badRate.code)
    }

    // ---------- 请求体 ----------

    @Test
    fun readsBodyByContentLength() {
        val body = "中文 body".toByteArray(Charsets.UTF_8)
        val read = ForwardProtocol.readBody(
            ByteArrayInputStream(body),
            mapOf("content-length" to body.size.toString()),
        )
        assertEquals("中文 body", String(read, Charsets.UTF_8))
    }

    @Test
    fun readsChunkedBody() {
        val raw = "4\r\nWiki\r\n5\r\npedia\r\n0\r\n\r\n"
        val read = ForwardProtocol.readBody(
            ByteArrayInputStream(raw.toByteArray(Charsets.US_ASCII)),
            mapOf("transfer-encoding" to "chunked"),
        )
        assertEquals("Wikipedia", String(read, Charsets.UTF_8))
    }

    @Test
    fun missingLengthIs411() {
        val error = expectHttpError {
            ForwardProtocol.readBody(ByteArrayInputStream(ByteArray(0)), emptyMap())
        }
        assertEquals(411, error.status)
        assertEquals("length_required", error.code)
    }

    // ---------- WAV ----------

    @Test
    fun wavHeaderDescribesPcm() {
        val pcm = ByteArray(480)
        assertEquals(44 + pcm.size, PcmAudio.wavTotalBytes(pcm.size))
        val header = PcmAudio.wavHeader(pcm.size, 24_000)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size, intLe(header, 4))
        assertEquals(1, shortLe(header, 20))
        assertEquals(1, shortLe(header, 22))
        assertEquals(24_000, intLe(header, 24))
        assertEquals(48_000, intLe(header, 28))
        assertEquals(2, shortLe(header, 32))
        assertEquals(16, shortLe(header, 34))
        assertEquals(pcm.size, intLe(header, 40))
    }

    @Test
    fun wavHeaderRejectsInvalidSampleRate() {
        assertThrows(IllegalArgumentException::class.java) { PcmAudio.wavHeader(0, 0) }
        val header = PcmAudio.wavHeader(0)
        assertEquals(PcmAudio.TARGET_SAMPLE_RATE, intLe(header, 24))
        assertEquals(0, intLe(header, 40))
    }

    // ---------- 端到端：直接驱动 handler ----------

    @Test
    fun healthNeedsNoToken() {
        val response = request("GET", "/health", token = "secret")
        assertEquals(200, response.status)
        assertEquals("application/json; charset=utf-8", response.headers["content-type"])
        assertEquals("close", response.headers["connection"])
        assertEquals(response.body.size.toString(), response.headers["content-length"])
        val json = response.json()
        assertEquals("ok", json.getString("status"))
        assertEquals(1, json.getInt("voices"))
    }

    @Test
    fun voicesRequiresTokenWhenConfigured() {
        val unauthorized = request("GET", "/voices", token = "secret")
        assertEquals(401, unauthorized.status)
        assertEquals("unauthorized", unauthorized.json().getString("error"))

        val ok = request("GET", "/voices", headers = mapOf("X-Token" to "secret"), token = "secret")
        assertEquals(200, ok.status)
        val voices = ok.json().getJSONArray("voices")
        assertEquals(1, voices.length())
        val voice = voices.getJSONObject(0)
        assertEquals("noveltts:pack1:edge:zh-CN-XiaoxiaoNeural", voice.getString("systemName"))
        assertEquals("晓晓", voice.getString("displayName"))
        assertEquals("edge", voice.getString("engineCode"))
        assertTrue(voice.getBoolean("isOnline"))
    }

    @Test
    fun ttsPostReturnsWav() {
        val backend = FakeBackend(pcm = ByteArray(960) { 7 })
        val body = """{"text":"你好","voice":"noveltts:pack1:edge:zh-CN-XiaoxiaoNeural","rate":1.25}"""
        val response = request(
            method = "POST",
            path = "/tts?token=secret",
            headers = mapOf("Content-Type" to "application/json"),
            body = body.toByteArray(Charsets.UTF_8),
            token = "secret",
            backend = backend,
        )
        assertEquals(200, response.status)
        assertEquals("audio/wav", response.headers["content-type"])
        assertEquals(44 + 960, response.body.size)
        assertEquals("RIFF", String(response.body, 0, 4, Charsets.US_ASCII))
        assertEquals(24_000, intLe(response.body, 24))
        assertEquals(960, intLe(response.body, 40))
        assertEquals("noveltts:pack1:edge:zh-CN-XiaoxiaoNeural", backend.lastVoiceId)
        assertEquals("你好", backend.lastText)
        assertEquals(1.25f, backend.lastRate, 0.0001f)
    }

    @Test
    fun ttsGetFormWorks() {
        val backend = FakeBackend()
        val response = request(
            method = "GET",
            path = "/tts?token=secret&text=%E4%BD%A0%E5%A5%BD&rate=0.8",
            token = "secret",
            backend = backend,
        )
        assertEquals(200, response.status)
        assertEquals("你好", backend.lastText)
        assertEquals(0.8f, backend.lastRate, 0.0001f)
        assertNull(backend.lastVoiceId)
    }

    @Test
    fun ttsRejectsMp3() {
        val response = request(
            method = "POST",
            path = "/tts",
            headers = mapOf("X-Token" to "secret"),
            body = """{"text":"hi","format":"mp3"}""".toByteArray(Charsets.UTF_8),
            token = "secret",
        )
        assertEquals(400, response.status)
        assertEquals("unsupported_format", response.json().getString("error"))
    }

    @Test
    fun ttsReadsChunkedBody() {
        val backend = FakeBackend()
        val payload = """{"text":"分块"}""".toByteArray(Charsets.UTF_8)
        val chunked = ByteArrayOutputStream()
        chunked.write((Integer.toHexString(payload.size) + "\r\n").toByteArray(Charsets.US_ASCII))
        chunked.write(payload)
        chunked.write("\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        val raw = ByteArrayOutputStream()
        raw.write(
            ("POST /tts HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8080\r\n" +
                "X-Token: secret\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "\r\n").toByteArray(Charsets.US_ASCII),
        )
        raw.write(chunked.toByteArray())
        val output = ByteArrayOutputStream()
        TtsHttpHandler(backend) { ForwardConfig(enabled = true, port = 8080, token = "secret") }
            .handle(ByteArrayInputStream(raw.toByteArray()), output)
        val response = parseResponse(output.toByteArray())
        assertEquals(200, response.status)
        assertEquals("分块", backend.lastText)
    }

    @Test
    fun ttsWithoutBodyLengthIs411() {
        val response = request(
            method = "POST",
            path = "/tts",
            headers = mapOf("X-Token" to "secret"),
            token = "secret",
            autoContentLength = false,
        )
        assertEquals(411, response.status)
        assertEquals("length_required", response.json().getString("error"))
    }

    @Test
    fun unknownPathIs404() {
        val response = request("GET", "/nope")
        assertEquals(404, response.status)
        assertEquals("not_found", response.json().getString("error"))
    }

    @Test
    fun wrongMethodIs405() {
        val response = request("DELETE", "/health")
        assertEquals(405, response.status)
        assertEquals("GET", response.headers["allow"])
        assertEquals("method_not_allowed", response.json().getString("error"))
    }

    @Test
    fun cachedHttpWavAndNextSentenceSurviveAnotherRequestsCancellation() {
        val temp = TemporaryFolder().apply { create() }
        val worker = Executors.newSingleThreadExecutor()
        val calls = AtomicInteger()
        val blocked = LinkedBlockingQueue<SynthesisListener>()
        val voices = listOf(sampleVoice())
        val synth = MultiSegmentSynthesizer(spoolDir = temp.newFolder(), cacheDir = temp.newFolder(),
            engineCall = { _, req, listener ->
                val sequence = calls.incrementAndGet()
                if (req.text == "slow") blocked.put(listener) else {
                    listener.onStart(24_000, 2, 1)
                    listener.onAudio(byteArrayOf(sequence.toByte(), 0), 0, 2)
                    listener.onComplete()
                }
                object : SynthesisHandle { override fun cancel() = Unit }
            })
        val backend = object : ForwardSynthesisBackend {
            override fun voices() = voices
            override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float,
                context: ForwardRequestContext): ForwardAudio {
                val voice = voices.single()
                val segment = PlannedSegment(PipelineSegment(text, false, voice.systemName), voice)
                val collector = ForwardPcmCollector(context = context)
                context.attach(synth.synthesize(listOf(segment), rate, pitch, volume, collector,
                    requestId = context.id, requestDeadlineNanos = context.deadlineNanos,
                    incrementalDelivery = false, allowHttpCacheBypass = true))
                return collector.await(context).also { context.detach() }
            }
        }
        val handler = TtsHttpHandler(backend) { ForwardConfig() }
        fun read(text: String, ctx: ForwardRequestContext = ForwardRequestContext(3_000)): ByteArray {
            val stream = ByteArrayOutputStream()
            handler.handle("GET /tts?text=$text HTTP/1.1\r\n\r\n".byteInputStream(), stream, ctx)
            return stream.toByteArray()
        }
        val slow = ForwardRequestContext(10_000)
        try {
            val first = parseResponse(read("first"))
            assertEquals(200, first.status)
            val interrupted = worker.submit<ByteArray> { read("slow", slow) }
            val upstream = blocked.poll(3, TimeUnit.SECONDS)!!
            val cached = parseResponse(read("first"))
            assertEquals(200, cached.status)
            assertEquals("audio/wav", cached.headers["content-type"])
            assertEquals(cached.body.size.toString(), cached.headers["content-length"])
            assertTrue(first.body.contentEquals(cached.body))
            assertFalse(interrupted.isDone)
            slow.cancel()
            upstream.onAudio(byteArrayOf(9, 0), 0, 2)
            upstream.onComplete()
            assertEquals(0, interrupted.get(3, TimeUnit.SECONDS).size)
            val next = parseResponse(read("next"))
            assertEquals(200, next.status)
            assertEquals(3, next.body[44].toInt())
            assertEquals(3, calls.get())
        } finally {
            slow.cancel()
            worker.shutdownNow()
            synth.shutdown()
            temp.delete()
        }
    }

    @Test
    fun earlyCacheResponseCannotReorderDialogueOrCrossConfigurationChanges() {
        val order = ForwardDialogueOrder<String>()
        val published = mutableListOf<String>()
        fun submit(name: String, bypass: Boolean, scope: String? = "book"): (Boolean) -> Unit {
            val context = ForwardRequestContext()
            val ticket = order.begin(scope, context)
            assertEquals(bypass, ticket.allowBypass)
            ticket.onDelivered = { published.add(name) }
            return requireNotNull(context.onAudioResponse)
        }
        val slow = submit("slow", false)
        val hit = submit("hit", true)
        val newest = submit("newest", true)
        newest(true)
        hit(true)
        assertTrue(published.isEmpty())
        slow(true)
        assertEquals(listOf("newest"), published)
        val failed = submit("failed", false)
        val following = submit("after failure", true)
        following(true)
        val changed = submit("changed", false, "other")
        failed(false)
        assertEquals(listOf("newest", "after failure"), published)
        changed(false)
        val discovery = submit("discovery", false, null)
        val normal = submit("normal", false)
        discovery(false)
        normal(false)
        assertEquals(listOf("newest", "after failure"), published)
    }

    @Test
    fun rulesFailureTypeDeterminesStatusRegardlessOfLocalizedText() {
        for ((failure, status, code) in listOf(
            Triple(PipelineLimitException("same"), 400, "rules_limit"),
            Triple(RuleProcessException(RuleProcessException.Reason.TIMEOUT, "same"), 504, "rules_timeout"),
            Triple(RuleProcessException(RuleProcessException.Reason.UNAVAILABLE, "same"), 503, "rules_unavailable"),
            Triple(RuleProcessException(RuleProcessException.Reason.CANCELLED, "same"), 503, "rules_cancelled"),
        )) {
            val backend = object : ForwardSynthesisBackend by FakeBackend() {
                override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float,
                    context: ForwardRequestContext): ForwardAudio = throw failure
            }
            val response = request("GET", "/tts?text=hi", backend = backend)
            assertEquals(status, response.status)
            assertEquals(code, response.json().getString("error"))
        }
    }

    @Test
    fun backendFailuresBecomeJsonErrors() {
        val backend = object : ForwardSynthesisBackend {
            override fun voices(): List<VoiceDescriptor> = emptyList()

            override fun synthesize(
                voiceId: String?,
                text: String,
                rate: Float,
                pitch: Float,
                volume: Float,
                context: ForwardRequestContext,
            ): ForwardAudio = throw ForwardHttpException(400, "unknown_voice", "找不到音色：$voiceId")
        }
        val response = request(method = "GET", path = "/tts?text=hi", backend = backend)
        assertEquals(400, response.status)
        assertEquals("unknown_voice", response.json().getString("error"))
    }

    @Test
    fun readerLaunchRedeemsOnceOnLoopbackAndReturnsWorkingHttpTts() {
        val config = ForwardConfig(true, "0.0.0.0", 8099, "example-only")
        val links = LegadoImportLinks { 100L }
        val launch = URI(links.issue(config))
        assertEquals("legado", launch.scheme)
        assertEquals("import", launch.host)
        assertEquals("/httpTTS", launch.path)
        assertFalse(launch.toString().contains(config.token))
        val source = URI(ForwardProtocol.parseQuery(launch.rawQuery).getValue("src"))
        assertEquals("127.0.0.1", source.host)
        assertEquals(config.port, source.port)
        val path = source.rawPath + "?" + source.rawQuery
        fun fetch(local: Boolean, method: String = "GET", target: String = path) =
            request(method, target, listener = config, imports = links, loopbackPeer = local)

        assertEquals(403, fetch(false).status)
        assertEquals(405, fetch(true, "POST").status)
        assertEquals(401, fetch(true, target = "/legado/import").status)
        assertEquals(401, fetch(true, target = "/legado").status)
        val response = fetch(true)
        assertEquals(200, response.status)
        assertEquals("no-store", response.headers["cache-control"])
        assertEquals(401, fetch(true).status)
        val entry = JSONArray(String(response.body, Charsets.UTF_8)).getJSONObject(0)
        val template = entry.getString("url")
        assertEquals("http://127.0.0.1:8099/tts", template.substringBefore(','))
        val text = "“你好”\n第二行 \"quoted\""
        val options = JSONObject(template.substringAfter(',')
            .replace("{{JSON.stringify(String(speakText))}}", JSONObject.quote(text))
            .replace("{{Math.max(0.25,Math.min(4,speakSpeed/10))}}", "1.2"))
        val headers = JSONObject(entry.getString("header"))
        val backend = FakeBackend()
        val audio = request(options.getString("method"), "/tts",
            headers = mapOf("X-Token" to headers.getString("X-Token"),
                "Content-Type" to options.getJSONObject("headers").getString("Content-Type")),
            body = options.getJSONObject("body").toString().toByteArray(), listener = config, backend = backend)
        assertEquals(200, audio.status)
        assertEquals(entry.getString("contentType"), audio.headers["content-type"])
        assertEquals(text, backend.lastText)
        assertEquals(1.2f, backend.lastRate, 0.001f)
    }

    @Test
    fun readerLinksExpireAreReplacedAndCannotFollowChangedParameters() {
        var now = 10L
        val links = LegadoImportLinks { now }
        val config = ForwardConfig(true, token = "example-only")
        fun issue() = URI(links.issue(config)).query.substringAfter("ticket=")
        val old = issue()
        val current = issue()
        assertFalse(links.redeem(old, config))
        assertFalse(links.redeem(current, config.copy(port = 8888)))
        assertFalse(links.redeem(current, config.copy(token = "other")))
        now += 60_000L
        assertFalse(links.redeem(current, config))
        val stopped = issue()
        links.invalidate()
        assertFalse(links.redeem(stopped, config))
    }

    // ---------- 测试辅助 ----------

    private fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
        token: String = "",
        backend: ForwardSynthesisBackend = FakeBackend(),
        autoContentLength: Boolean = true,
        listener: ForwardConfig = ForwardConfig(enabled = true, port = 8080, token = token),
        imports: LegadoImportLinks? = null,
        loopbackPeer: Boolean = false,
    ): TestHttpResponse {
        val raw = ByteArrayOutputStream()
        val head = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            append("Host: 127.0.0.1\r\n")
            for ((name, value) in headers) {
                append(name).append(": ").append(value).append("\r\n")
            }
            val hasLengthHeader = headers.keys.any {
                it.equals("content-length", ignoreCase = true) || it.equals("transfer-encoding", ignoreCase = true)
            }
            if (autoContentLength && !hasLengthHeader) {
                append("Content-Length: ").append(body.size).append("\r\n")
            }
            append("\r\n")
        }
        raw.write(head.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) raw.write(body)
        val output = ByteArrayOutputStream()
        TtsHttpHandler(backend, imports) { listener }
            .handle(ByteArrayInputStream(raw.toByteArray()), output, loopbackPeer = loopbackPeer)
        return parseResponse(output.toByteArray())
    }

    private fun expectHttpError(block: () -> Unit): ForwardHttpException {
        try {
            block()
        } catch (error: ForwardHttpException) {
            return error
        }
        fail("应当抛出 ForwardHttpException")
        throw AssertionError("unreachable")
    }
}

private data class TestHttpResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun json(): JSONObject = JSONObject(String(body, Charsets.UTF_8))
}

private fun sampleVoice(
    systemName: String = "noveltts:pack1:edge:zh-CN-XiaoxiaoNeural",
    displayName: String = "晓晓",
    usable: Boolean = true,
): VoiceDescriptor = VoiceDescriptor(
    systemName = systemName,
    packId = "pack1",
    packName = "测试包",
    engineCode = "edge",
    voiceCode = "zh-CN-XiaoxiaoNeural",
    param = "",
    displayName = displayName,
    localeTag = "zh-CN",
    gender = 2,
    isOnline = true,
    sampleRate = 24_000,
    defaultSpeed = 1f,
    defaultPitch = 1f,
    defaultVolume = 1f,
    description = "",
    licenseRequired = false,
    usable = usable,
    modelDirectory = null,
)

private class FakeBackend(
    private val voices: List<VoiceDescriptor> = listOf(sampleVoice()),
    private val pcm: ByteArray = ByteArray(480) { 1 },
) : ForwardSynthesisBackend {

    var lastVoiceId: String? = "unset"
        private set

    var lastText: String = ""
        private set

    var lastRate: Float = 0f
        private set

    override fun voices(): List<VoiceDescriptor> = voices

    override fun synthesize(
        voiceId: String?,
        text: String,
        rate: Float,
        pitch: Float,
        volume: Float,
        context: ForwardRequestContext,
    ): ForwardAudio {
        lastVoiceId = voiceId
        lastText = text
        lastRate = rate
        return ForwardAudio(24_000, pcm)
    }
}

private fun parseResponse(raw: ByteArray): TestHttpResponse {
    val separator = indexOfBytes(raw, "\r\n\r\n".toByteArray(Charsets.US_ASCII))
    assertTrue("响应缺少头结束标记", separator >= 0)
    val head = String(raw, 0, separator, Charsets.US_ASCII)
    val lines = head.split("\r\n")
    val status = lines.first().split(' ')[1].toInt()
    val headers = LinkedHashMap<String, String>()
    for (line in lines.drop(1)) {
        val colon = line.indexOf(':')
        if (colon <= 0) continue
        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
    }
    return TestHttpResponse(
        status = status,
        headers = headers,
        body = raw.copyOfRange(separator + 4, raw.size),
    )
}

private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
    if (needle.isEmpty()) return 0
    if (haystack.size < needle.size) return -1
    for (start in 0..haystack.size - needle.size) {
        var matched = true
        for (offset in needle.indices) {
            if (haystack[start + offset] != needle[offset]) {
                matched = false
                break
            }
        }
        if (matched) return start
    }
    return -1
}

private fun intLe(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)

private fun shortLe(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
