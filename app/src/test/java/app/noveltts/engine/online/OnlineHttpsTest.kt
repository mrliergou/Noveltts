package app.noveltts.engine.online

import app.noveltts.data.voicepack.*
import app.noveltts.engine.api.*
import com.sun.net.httpserver.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.*
import kotlinx.coroutines.launch

class OnlineHttpsTest {
    companion object {
        private lateinit var dir: File
        private lateinit var server: HttpsServer
        private lateinit var workers: ExecutorService
        private lateinit var client: OkHttpClient
        private lateinit var origin: String
        @JvmStatic @BeforeClass fun start() {
            dir = Files.createTempDirectory("noveltts-https-test").toFile()
            val keystore = File(dir, "fixture.p12")
            val exe = File(System.getProperty("java.home"), "bin/" + if (File.separatorChar == '\\') "keytool.exe" else "keytool")
            val p = ProcessBuilder(exe.path, "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-storetype", "PKCS12",
                "-keystore", keystore.path, "-storepass", "fixturepass", "-keypass", "fixturepass", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "1").redirectErrorStream(true).start()
            val result = p.inputStream.bufferedReader().readText()
            assertEquals(result, 0, p.waitFor())
            val ks = KeyStore.getInstance("PKCS12")
            keystore.inputStream().use { ks.load(it, "fixturepass".toCharArray()) }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "fixturepass".toCharArray()) }
            val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
            client = onlineClient.newBuilder().sslSocketFactory(tls.socketFactory, tm.trustManagers.single() as X509TrustManager).build()
            server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.httpsConfigurator = HttpsConfigurator(tls)
            workers = Executors.newCachedThreadPool()
            server.executor = workers
            server.start()
            origin = "https://127.0.0.1:${server.address.port}"
        }
        @JvmStatic @AfterClass fun stop() {
            if (::server.isInitialized) server.stop(0)
            if (::workers.isInitialized) workers.shutdownNow()
            if (::dir.isInitialized) dir.deleteRecursively()
        }
    }

    private fun route(path: String, action: (HttpExchange) -> Unit) {
        server.createContext(path) { e -> try { action(e) } finally { e.close() } }
    }
    private fun HttpExchange.send(code: Int, data: ByteArray) {
        sendResponseHeaders(code, data.size.toLong())
        responseBody.use { it.write(data) }
    }
    private fun cfg(path: String, auth: String = "none") = OnlineConnection(origin, auth, path, fields = mapOf("text" to "{text}", "voice" to "{providerVoiceId}"))
    private fun voice(c: OnlineConnection) = VoiceDescriptor("noveltts:p:http-audio:a", "p", "p", "http-audio",
        "a", "remote", "A", "zh", -1, true, 24000, 1f, 1f, 1f, "", false, true, null,
        connection = c, accountStamp = if(c.auth == "none") null else "session", providerVoiceId = "remote")
    private class Result : SynthesisListener {
        val done = CountDownLatch(1)
        val calls = mutableListOf<String>()
        var error = 0
        var bytes = 0
        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) { calls.add("start:$sampleRateHz:$channelCount") }
        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { bytes += length; calls.add("audio") }
        override fun onComplete() { calls.add("done"); done.countDown() }
        override fun onError(code: Int, message: String?) { error = code; done.countDown() }
        fun await() { assertTrue(done.await(8, TimeUnit.SECONDS)) }
    }

    private fun formFields(text: String) = text.split('&').associate {
        fun decode(s: String) = java.net.URLDecoder.decode(s, "UTF-8")
        decode(it.substringBefore('=')) to decode(it.substringAfter('='))
    }
    private fun baiduAdapter() = OnlineEngineAdapter(OnlinePack.BAIDU, client, { "fixture-token" }, { true },
        baiduClientId = { "fixture-client" })

    private fun mimoVoice(path: String) = voice(cfg(path, "mimo-key").copy(model = "mimo-v2.5-tts", timeoutSec = 60))
        .copy(engineCode = OnlinePack.MIMO, providerVoiceId = "白桦", speechInstruction = "平静地朗读")

    private fun officialVoice() = mimoVoice("/v1/chat/completions").let {
        it.copy(connection = it.connection!!.copy(origin = "https://api.xiaomimimo.com"))
    }
    private fun streamingClient(path: String) = client.newBuilder().addInterceptor { chain ->
        chain.proceed(chain.request().newBuilder().url(origin + path).build())
    }.build()
    private fun HttpExchange.beginSse() {
        responseHeaders.add("Content-Type", "text/event-stream")
        sendResponseHeaders(200, 0)
    }
    private fun HttpExchange.audioEvent() {
        val data = java.util.Base64.getEncoder().encodeToString(ByteArray(4096) { 1 })
        responseBody.write("data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$data\"}},\"finish_reason\":null}]}\n\n".toByteArray())
        responseBody.flush()
    }
    private fun HttpExchange.finishSse() {
        responseBody.write("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: {\"choices\":[],\"usage\":{\"total_tokens\":42}}\n\ndata: [DONE]\n\n".toByteArray())
        responseBody.flush()
    }

    @Test fun officialStreamReachesSystemPumpBeforeServerCompletesAndRecordsUsage() {
        val release = CountDownLatch(1); val first = CountDownLatch(1); val done = CountDownLatch(1)
        val hits = AtomicInteger(); val bytes = AtomicInteger(); val tokens = java.util.concurrent.atomic.AtomicLong()
        val body = java.util.concurrent.atomic.AtomicReference<JSONObject>()
        route("/stream-first") { e ->
            hits.incrementAndGet(); body.set(JSONObject(e.requestBody.bufferedReader().readText()))
            e.beginSse(); e.audioEvent(); release.await(5, TimeUnit.SECONDS); e.audioEvent(); e.finishSse()
        }
        val root = Files.createTempDirectory("stream-spool").toFile()
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, streamingClient("/stream-first"), { "fixture-key" }, { true },
            usageRecord = { _, _, n -> tokens.set(n) })
        val synth = app.noveltts.engine.MultiSegmentSynthesizer(spoolDir = root, silenceBetweenSegmentsMs = 0,
            engineCall = adapter::synthesize)
        val pump = app.noveltts.service.SynthesisCallbackPump()
        val sink = object : app.noveltts.service.SynthesisSink {
            override val maxBufferSize = 1024
            override fun start(sampleRate: Int, format: Int, channels: Int) = 0
            override fun audio(data: ByteArray, offset: Int, length: Int): Int { bytes.addAndGet(length); first.countDown(); return 0 }
            override fun error(code: Int) { fail("error $code") }
            override fun done() { done.countDown() }
            override fun hasFinished() = done.count == 0L
        }
        val consumerFailure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val consumer = Thread { try { pump.drain(sink) } catch (e: Throwable) { consumerFailure.set(e); done.countDown() } }
        try {
            val v = officialVoice()
            pump.attach(synth.synthesize(listOf(app.noveltts.engine.PlannedSegment(
                app.noveltts.domain.PipelineSegment("test", false, v.systemName), v)), 1.3f, 1f, 1f, pump))
            consumer.start()
            assertTrue(first.await(5, TimeUnit.SECONDS)); assertEquals(1L, release.count); assertEquals(1L, done.count)
            release.countDown(); assertTrue(done.await(5, TimeUnit.SECONDS)); consumer.join(5000)
            assertNull(consumerFailure.get()); assertEquals(1, hits.get()); assertEquals(42L, tokens.get())
            assertEquals(kotlin.math.round(4096 / 1.3f).toInt() * 2, bytes.get())
            assertTrue(body.get().getBoolean("stream")); assertEquals("pcm16", body.get().getJSONObject("audio").getString("format"))
            assertFalse(body.get().getJSONObject("audio").has("optimize_text_preview"))
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { release.countDown(); pump.stop(); synth.shutdown(); adapter.shutdown(); consumer.join(5000); root.deleteRecursively() }
    }

    @Test fun streamCancellationAndAccountChangeRejectRemainingChunks() {
        for (cancel in listOf(true, false)) {
            val path = "/stream-revoke-$cancel"; val release = CountDownLatch(1); val first = CountDownLatch(1)
            val valid = java.util.concurrent.atomic.AtomicBoolean(true); val hits = AtomicInteger()
            route(path) { e -> hits.incrementAndGet(); e.beginSse(); e.audioEvent(); release.await(5, TimeUnit.SECONDS); e.audioEvent(); e.finishSse() }
            val adapter = OnlineEngineAdapter(OnlinePack.MIMO, streamingClient(path), { "fixture-key" }, { valid.get() })
            val out = Result()
            val listener = object : SynthesisListener by out {
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { out.onAudio(pcm, offset, length); first.countDown() }
            }
            try {
                val handle = adapter.synthesize(officialVoice(), SynthesisRequest("test"), listener)
                assertTrue(first.await(5, TimeUnit.SECONDS))
                if (cancel) handle.cancel() else valid.set(false)
                release.countDown(); out.await()
                assertEquals(if (cancel) SynthesisError.CANCELLED else 401, out.error)
                assertEquals(4096, out.bytes); assertEquals(1, hits.get()); assertFalse(out.calls.contains("done"))
            } finally { release.countDown(); adapter.shutdown() }
        }
    }

    @Test fun timeoutSnapshotsDistinguishHeadersAndStreamBodyStalls() {
        for (headers in listOf(true, false)) {
            val release = CountDownLatch(1); val path = "/stream-stall-$headers"
            route(path) { e ->
                if (!headers) { e.beginSse(); e.audioEvent() }
                release.await(5, TimeUnit.SECONDS)
                if (headers) e.beginSse()
                e.finishSse()
            }
            val adapter = OnlineEngineAdapter(OnlinePack.MIMO, streamingClient(path), { "fixture-key" }, { true })
            val request = SynthesisRequest("private text", deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(1))
            try {
                val out = Result(); adapter.synthesize(officialVoice(), request, out); out.await()
                assertEquals(SynthesisError.NETWORK_FAILED, out.error)
                val snapshot = request.timing.snapshot()
                assertTrue(snapshot, snapshot.contains("phase=" + if (headers) "mimo-wait-headers" else "mimo-sse-read"))
                assertFalse(snapshot.contains("fixture-key")); assertFalse(snapshot.contains("private text")); assertFalse(snapshot.contains(origin))
            } finally { release.countDown(); adapter.shutdown() }
        }
    }

    @Test fun mimoUsesChatCompletionsApiKeyAndReturnsDecodedPcmOverTls() {
        val received = LinkedBlockingQueue<Pair<String?, JSONObject>>()
        route("/mimo-speech") { e ->
            assertEquals("POST", e.requestMethod)
            assertNull(e.requestHeaders.getFirst("Authorization"))
            received.add(e.requestHeaders.getFirst("api-key") to JSONObject(e.requestBody.bufferedReader().readText()))
            e.send(200, mimoAudioResponse().toByteArray())
        }
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "fixture-mimo-key" }, { true })
        try {
            val out = Result()
            adapter.synthesize(mimoVoice("/mimo-speech"), SynthesisRequest("待朗读文本\n🙂", rate = 1.5f, pitch = 1.5f), out)
            out.await()
            assertEquals(0, out.error); assertEquals(8, out.bytes)
            assertEquals("start:24000:1", out.calls.first()); assertEquals("done", out.calls.last())
            val (key, body) = received.take()
            assertEquals("fixture-mimo-key", key)
            assertEquals("mimo-v2.5-tts", body.getString("model"))
            assertEquals("白桦", body.getJSONObject("audio").getString("voice"))
            val messages = body.getJSONArray("messages")
            assertEquals("平静地朗读", messages.getJSONObject(0).getString("content"))
            assertEquals("待朗读文本\n🙂", messages.getJSONObject(1).getString("content"))
        } finally { adapter.shutdown() }
    }

    @Test fun mimoRejectsHttpAndBusinessErrorsWithoutAudioOrAutomaticResubmission() {
        val calls = AtomicInteger()
        val cases = listOf(401 to 401, 403 to 403, 429 to 429, 503 to 503, 200 to SynthesisError.BAD_REQUEST)
        cases.forEach { (http, expected) ->
            val path = "/mimo-error-$http"
            route(path) { e ->
                calls.incrementAndGet()
                if (http == 503) e.responseHeaders.add("Retry-After", "0")
                e.send(http, mimoAudioResponse(finish = "length").toByteArray())
            }
            val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "key" }, { true })
            try {
                val out = Result()
                adapter.synthesize(mimoVoice(path), SynthesisRequest("text"), out)
                out.await(); assertEquals(expected, out.error); assertEquals(0, out.bytes); assertTrue(out.calls.isEmpty())
            } finally { adapter.shutdown() }
        }
        assertEquals(cases.size, calls.get())
    }

    @Test fun mimoCancelThenReplayDoesNotDeliverCancelledAudio() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val calls = AtomicInteger()
        route("/mimo-cancel") { e ->
            if (calls.incrementAndGet() == 1) { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
            e.send(200, mimoAudioResponse().toByteArray())
        }
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "key" }, { true })
        try {
            val out = Result()
            val handle = adapter.synthesize(mimoVoice("/mimo-cancel"), SynthesisRequest("cancel"), out)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            handle.cancel(); out.await(); release.countDown()
            assertEquals(SynthesisError.CANCELLED, out.error); assertEquals(0, out.bytes)
            val replay = Result()
            adapter.synthesize(mimoVoice("/mimo-cancel"), SynthesisRequest("replay"), replay)
            replay.await(); assertEquals(0, replay.error); assertEquals(12, replay.bytes)
        } finally { release.countDown(); adapter.shutdown() }
    }

    @Test fun mimoEditedOrDisabledServiceDiscardsAnInFlightResponse() {
        val root = Files.createTempDirectory("mimo-revision-").toFile()
        val store = app.noveltts.data.online.OnlineServiceStore(root)
        val saved = store.save(app.noveltts.data.online.OnlineService(endpoint = "$origin/mimo-revision/chat/completions"), null)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        route("/mimo-revision/chat/completions") { e ->
            entered.countDown(); release.await(5, TimeUnit.SECONDS); e.send(200, mimoAudioResponse().toByteArray())
        }
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "key" }, { store.current(saved.id, saved.revision) })
        try {
            val out = Result()
            adapter.synthesize(mimoVoice("/mimo-revision/chat/completions"), SynthesisRequest("test"), out)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            store.save(saved.copy(enabled = false), saved.revision)
            release.countDown(); out.await()
            assertEquals(401, out.error); assertEquals(0, out.bytes)
        } finally { release.countDown(); adapter.shutdown(); root.deleteRecursively() }
    }

    @Test fun mimoConnectionAuthenticatesModelBeforeLoadingOfficialDefaults() = kotlinx.coroutines.runBlocking {
        val headers = LinkedBlockingQueue<String>()
        route("/mimo-models/models") { e ->
            headers.add(e.requestHeaders.getFirst("api-key"))
            e.send(200, """{"data":[{"id":"mimo-v2.5-tts"}]}""".toByteArray())
        }
        val service = app.noveltts.data.online.OnlineService(endpoint = "$origin/mimo-models/chat/completions")
        val found = ServiceDiscovery.fetch(service, "fixture-key", client)
        assertEquals("fixture-key", headers.take())
        assertEquals(app.noveltts.data.online.MimoDefaults.voices, found.voices)
        assertTrue(found.message.contains("内置目录")); assertTrue(found.message.contains("仍需试听"))
        assertTrue(runCatching { ServiceDiscovery.fetch(service.copy(model = "unavailable-model"), "key", client) }.isFailure)
    }

    @Test fun compatibleServiceCanSupplyItsOwnVoiceDirectory() = kotlinx.coroutines.runBlocking {
        route("/mimo-custom/models") { it.send(200, """{"data":[{"id":"custom-model"}]}""".toByteArray()) }
        val key = LinkedBlockingQueue<String>()
        route("/mimo-custom/voices") { e ->
            key.add(e.requestHeaders.getFirst("api-key"))
            e.send(200, """{"voices":[{"id":"custom-1","name":"自定义音色","locale":"zh-CN"}]}""".toByteArray())
        }
        val service = app.noveltts.data.online.OnlineService(endpoint = "$origin/mimo-custom/chat/completions", model = "custom-model", catalogPath = "/mimo-custom/voices")
        val first = ServiceDiscovery.fetch(service, "catalog-key", client)
        val next = ServiceDiscovery.fetch(service, "catalog-key", client)
        assertEquals("catalog-key", key.take())
        assertEquals(first.voices, next.voices)
        assertEquals("custom-1", first.voices.single().remoteId)
        assertEquals("自定义音色", first.voices.single().name)
    }

    @Test fun serviceDiscoveryCancellationCancelsTheSocketCall() = kotlinx.coroutines.runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        route("/mimo-discovery-cancel/models") { e ->
            entered.countDown(); release.await(5, TimeUnit.SECONDS)
            e.send(200, """{"data":[{"id":"mimo-v2.5-tts"}]}""".toByteArray())
        }
        val observed = client.newBuilder().eventListener(object : okhttp3.EventListener() {
            override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) { if (call.isCanceled()) cancelled.countDown() }
        }).build()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            ServiceDiscovery.fetch(app.noveltts.data.online.OnlineService(endpoint = "$origin/mimo-discovery-cancel/chat/completions"), "key", observed)
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            job.cancel(); job.join()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
        } finally { release.countDown(); job.cancel() }
    }

    @Test fun baiduSynthesisOverTlsSplitsLosslesslyAndReadsWav() {
        val fields = LinkedBlockingQueue<Map<String,String>>()
        route("/baidu-long") { e ->
            fields.add(formFields(e.requestBody.bufferedReader().readText()))
            e.responseHeaders.add("Content-Type", "audio/wav")
            e.send(200, wav())
        }
        val text = "中文 1+1=2 &🙂%。" + "声音".repeat(400)
        val c = cfg("/baidu-long", "baidu-token")
        val adapter = baiduAdapter()
        try {
            val out = Result()
            adapter.synthesize(voice(c).copy(providerVoiceId="0"), SynthesisRequest(text, rate=2f, pitch=0.6f), out)
            out.await()
            assertEquals(0, out.error)
            assertTrue(fields.size >= 2)
            assertEquals(12 * fields.size, out.bytes)
            assertEquals(text, fields.joinToString("") { java.net.URLDecoder.decode(it.getValue("tex"), "UTF-8") })
            fields.forEach { f ->
                assertEquals("0", f["per"]); assertEquals("6", f["aue"]); assertEquals("10", f["spd"])
                assertEquals("3", f["pit"]); assertEquals("fixture-token", f["tok"]); assertEquals("fixture-client", f["cuid"])
            }
        } finally { adapter.shutdown() }
    }

    @Test fun baiduJsonOnHttp200ReportsErrorAndStreamsMultiChunkWav() {
        // Chunk 1 JSON error on HTTP 200 delivers 0 bytes
        route("/baidu-first-json") { e ->
            e.responseHeaders.add("Content-Type", "application/json")
            e.send(200, """{"err_no":502,"err_msg":"test"}""".toByteArray())
        }
        val adapter = baiduAdapter()
        try {
            val out1 = Result()
            adapter.synthesize(voice(cfg("/baidu-first-json", "baidu-token")).copy(providerVoiceId = "4114"), SynthesisRequest("短句测试"), out1)
            out1.await()
            assertEquals(SynthesisError.SERVICE_ACCESS, out1.error)
            assertEquals(0, out1.bytes); assertTrue(out1.calls.isEmpty())

            // Multi-chunk: chunk 1 streams immediately before chunk 2 returns JSON error; never calls onComplete
            val count = AtomicInteger()
            val chunk1Delivered = CountDownLatch(1)
            val releaseChunk2 = CountDownLatch(1)
            route("/baidu-middle") { e ->
                if (count.incrementAndGet() == 1) {
                    e.send(200, wav())
                } else {
                    releaseChunk2.await(5, TimeUnit.SECONDS)
                    e.responseHeaders.add("Content-Type", "application/json")
                    e.send(200, """{"err_no":502,"err_msg":"test"}""".toByteArray())
                }
            }
            val out2 = Result()
            val streamListener = object : SynthesisListener by out2 {
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                    out2.onAudio(pcm, offset, length)
                    chunk1Delivered.countDown()
                }
            }
            adapter.synthesize(voice(cfg("/baidu-middle", "baidu-token")).copy(providerVoiceId = "4114"), SynthesisRequest("语".repeat(1600)), streamListener)
            // Chunk 1 arrives while chunk 2 is still blocked!
            assertTrue(chunk1Delivered.await(5, TimeUnit.SECONDS))
            assertEquals(1L, releaseChunk2.count)
            releaseChunk2.countDown()
            out2.await()
            assertEquals(SynthesisError.SERVICE_ACCESS, out2.error)
            assertEquals(2, count.get()); assertEquals(12, out2.bytes); assertFalse(out2.calls.contains("done"))
        } finally { adapter.shutdown() }
    }

    @Test fun baiduCredentialExchangeUsesPostBodyAndAcceptsOnlyIssuedTokens() = kotlinx.coroutines.runBlocking {
        val requests=LinkedBlockingQueue<String>()
        route("/baidu-token") { e ->
            val content=e.requestBody.bufferedReader().readText()
            requests.add(content)
            val json=if(formFields(content)["client_secret"]=="private") """{"access_token":"fixture-issued"}""" else """{"error":"invalid_client"}"""
            e.send(200,json.toByteArray())
        }
        val routed=client.newBuilder().addInterceptor { chain ->
            assertEquals("aip.baidubce.com",chain.request().url.host); assertNull(chain.request().url.query)
            chain.proceed(chain.request().newBuilder().url("$origin/baidu-token").build())
        }.build()
        assertEquals("fixture-issued",BaiduSpeech.exchangeToken("app+key","private",routed))
        val first=formFields(requests.take())
        assertEquals("app+key",first["client_id"]);assertEquals("client_credentials",first["grant_type"])
        assertTrue(runCatching { BaiduSpeech.exchangeToken("id","wrong",routed) }.isFailure)
    }

    @Test fun batchProbeDefersSuccessToThePcmCheck() {
        route("/baidu-silent") { e ->
            val bytes = wav()
            bytes.fill(0, 44)
            e.send(200, bytes)
        }
        val reported = mutableListOf<Int>()
        val adapter = OnlineEngineAdapter(OnlinePack.BAIDU, client, { "fixture" }, { true },
            report = { _, status -> reported.add(status) }, baiduClientId = { "fixture-client" })
        try {
            val v = voice(cfg("/baidu-silent", "baidu-token")).copy(providerVoiceId = "0")
            val result = kotlinx.coroutines.runBlocking {
                app.noveltts.engine.PackVoiceCheck.test(5000) { listener ->
                    adapter.synthesize(v, SynthesisRequest("测试", voiceCheck = true), listener)
                }
            }
            assertEquals(OnlineVoiceAccess.PROBE_FAILED, result.status)
            assertTrue(reported.isEmpty())
        } finally { adapter.shutdown() }
    }

    @Test fun baiduCancellationStopsBeforeTheNextChunk() {
        val entered=CountDownLatch(1); val release=CountDownLatch(1); val calls=AtomicInteger()
        route("/baidu-cancel") { e -> calls.incrementAndGet(); entered.countDown(); release.await(3,TimeUnit.SECONDS); e.send(200,wav()) }
        val adapter=baiduAdapter()
        try {
            val out=Result()
            val handle=adapter.synthesize(voice(cfg("/baidu-cancel","baidu-token")).copy(providerVoiceId="0"),SynthesisRequest("声".repeat(1400)),out)
            assertTrue(entered.await(2,TimeUnit.SECONDS));handle.cancel();release.countDown();out.await()
            assertEquals(SynthesisError.CANCELLED,out.error);assertEquals(0,out.bytes);assertEquals(1,calls.get())
        } finally {release.countDown();adapter.shutdown()}
    }

    @Test fun realHttpsCatalogAndSynthesis() {
        route("/catalog") { it.send(200, """{"voices":[{"id":"remote","name":"甲","locale":"zh"}]}""".toByteArray()) }
        val bodies = LinkedBlockingQueue<JSONObject>()
        route("/audio") { e ->
            bodies.add(JSONObject(e.requestBody.bufferedReader().readText()))
            e.send(200, wav())
        }
        val c = cfg("/audio").copy(catalog = SpeakerCatalogSpec("/catalog", "voices", mapOf("id" to "id", "name" to "name", "locale" to "locale")))
        assertEquals("remote", SpeakerDirectory.fetch(c, null, client).single().id)
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { null }, { true })
        try {
            val out = Result()
            adapter.synthesize(voice(c), SynthesisRequest("本地 HTTPS 核对"), out)
            out.await()
            assertEquals(0, out.error)
            assertEquals("start:24000:1", out.calls.first())
            assertEquals("done", out.calls.last())
            assertTrue(out.calls.size >= 3 && out.calls.drop(1).dropLast(1).all { it == "audio" })
            assertEquals(12, out.bytes)
            assertEquals("remote", bodies.remove().getString("voice"))
        } finally { adapter.shutdown() }
    }

    @Test fun cancelThenReplay() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hits = AtomicInteger()
        route("/slow") { e ->
            if(hits.incrementAndGet() == 1) { started.countDown(); release.await(5, TimeUnit.SECONDS) }
            e.send(200, wav())
        }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { null }, { true })
        try {
            val first = Result()
            val v = voice(cfg("/slow"))
            val handle = adapter.synthesize(v, SynthesisRequest("取消"), first)
            assertTrue(started.await(6, TimeUnit.SECONDS)); handle.cancel(); first.await()
            assertEquals(SynthesisError.CANCELLED, first.error)
            release.countDown()
            val next = Result()
            adapter.synthesize(v, SynthesisRequest("重播"), next)
            next.await(); assertEquals(12, next.bytes)
        } finally { release.countDown(); adapter.shutdown() }
    }

    @Test fun credentialsRedirectAndRevocation() {
        val forwarded = AtomicInteger()
        route("/destination") { forwarded.incrementAndGet(); it.send(200, wav()) }
        route("/redirect") { it.responseHeaders.add("Location", "$origin/destination"); it.send(302, byteArrayOf(1)) }
        route("/forbidden") { it.send(403, byteArrayOf(1)) }
        route("/quota") { it.send(429, byteArrayOf(1)) }
        for ((path, expected) in mapOf("/redirect" to 302, "/forbidden" to 403, "/quota" to 429)) {
            val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "fixture" }, { true })
            try {
                val out = Result(); adapter.synthesize(voice(cfg(path, "bearer")), SynthesisRequest("x"), out)
                out.await(); assertEquals(expected, out.error); assertEquals(0, out.bytes)
            } finally { adapter.shutdown() }
        }
        assertEquals(0, forwarded.get())
        val read = AtomicInteger()
        route("/session") { it.send(200, wav()) }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "fixture" }, { read.getAndIncrement() == 0 })
        try {
            val out = Result(); adapter.synthesize(voice(cfg("/session","bearer")), SynthesisRequest("x"), out)
            out.await(); assertEquals(401, out.error); assertEquals(0, out.bytes)
        } finally { adapter.shutdown() }
    }

    @Test fun paid503IsNotResubmitted() {
        val hits = AtomicInteger()
        route("/once") { e ->
            hits.incrementAndGet(); e.responseHeaders.add("Retry-After", "0"); e.send(503, byteArrayOf(1))
        }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "fixture" }, { true })
        try {
            val out = Result()
            adapter.synthesize(voice(cfg("/once", "bearer")), SynthesisRequest("x"), out)
            out.await(); assertEquals(503, out.error); assertEquals(1, hits.get())
        } finally { adapter.shutdown() }
    }

    @Test fun deadlineOversizeAndSecond401Terminate() {
        route("/oversize") { e -> e.sendResponseHeaders(200, AudioBudget.COMPRESSED + 1); e.close() }
        val attempts = AtomicInteger()
        route("/always401") { e -> attempts.incrementAndGet(); e.send(401, byteArrayOf(1)) }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "one" }, { true }, { _, _ -> "two" })
        try {
            val denied = Result()
            adapter.synthesize(voice(cfg("/always401","device-code")), SynthesisRequest("x"), denied)
            denied.await(); assertEquals(401, denied.error); assertEquals(2, attempts.get())
            val large = Result()
            adapter.synthesize(voice(cfg("/oversize")), SynthesisRequest("x"), large)
            large.await(); assertEquals(SynthesisError.RESOURCE_LIMIT, large.error)
            val expired = Result()
            adapter.synthesize(voice(cfg("/always401")), SynthesisRequest("x", deadlineNanos = System.nanoTime() - 1), expired)
            expired.await(); assertNotEquals(0, expired.error); assertEquals(2, attempts.get())
        } finally { adapter.shutdown() }
    }

    @Test fun deviceGrantRefreshAndSingle401Retry() {
        val hits = AtomicInteger()
        route("/device") { it.send(200, """{"device_code":"opaque","user_code":"TEST","verification_uri":"$origin/login","expires_in":60,"interval":1}""".toByteArray()) }
        route("/token") { e ->
            val form = e.requestBody.bufferedReader().readText()
            when {
                form.contains("refresh_token") -> e.send(200, """{"token_type":"Bearer","access_token":"second","expires_in":60}""".toByteArray())
                hits.getAndIncrement() == 0 -> e.send(400, """{"error":"authorization_pending"}""".toByteArray())
                else -> e.send(200, """{"token_type":"Bearer","access_token":"first","refresh_token":"refresh","expires_in":60}""".toByteArray())
            }
        }
        val seen = AtomicInteger()
        route("/paid") { e ->
            seen.incrementAndGet()
            if(e.requestHeaders.getFirst("Authorization") == "Bearer second") e.send(200, wav()) else e.send(401, byteArrayOf(1))
        }
        val c = cfg("/paid", "device-code").copy(device = DeviceAuthSpec("/device","/token","client","speech"))
        val auth = DeviceAuthorization(client)
        val challenge = auth.begin(c)
        assertEquals("TEST", challenge.userCode)
        val pending = runCatching { auth.poll(c, challenge) }.exceptionOrNull() as DeviceAuthorization.OAuthError
        assertEquals("authorization_pending", pending.reason)
        val initial = JSONObject(auth.poll(c, challenge))
        val renewed = JSONObject(auth.refresh(c, initial))
        assertEquals(initial.getString("session"), renewed.getString("session"))
        assertEquals("refresh", renewed.getString("refresh"))
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "first" }, { true }, { _, _ -> "second" })
        try {
            val out = Result(); adapter.synthesize(voice(c), SynthesisRequest("x"), out)
            out.await(); assertEquals(0,out.error); assertEquals(2,seen.get())
        } finally { adapter.shutdown() }
    }

    @Test fun wavHttpStreamDeliversBeforeResponseClosesAndWritesAudioCache() {
        val release = CountDownLatch(1); val first = CountDownLatch(1); val done = CountDownLatch(1)
        val hits = AtomicInteger(); val receivedBytes = AtomicInteger()
        val header = PcmAudio.wavHeader(8192, sampleRateHz = 24_000, channels = 1)
        val chunk1 = ByteArray(4096) { 2 }
        val chunk2 = ByteArray(4096) { 3 }
        route("/stream-wav") { e ->
            hits.incrementAndGet()
            e.responseHeaders.add("Content-Type", "audio/wav")
            e.sendResponseHeaders(200, 0)
            e.responseBody.write(header); e.responseBody.write(chunk1); e.responseBody.flush()
            release.await(5, TimeUnit.SECONDS)
            e.responseBody.write(chunk2); e.responseBody.flush()
        }
        val spoolRoot = Files.createTempDirectory("wav-stream-spool").toFile()
        val cacheRoot = Files.createTempDirectory("wav-stream-cache").toFile()
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { null }, { true })
        val synth = app.noveltts.engine.MultiSegmentSynthesizer(
            spoolDir = spoolRoot, cacheDir = cacheRoot, silenceBetweenSegmentsMs = 0, engineCall = adapter::synthesize,
        )
        try {
            val v = voice(cfg("/stream-wav").copy(format = "wav"))
            val seg = listOf(app.noveltts.engine.PlannedSegment(app.noveltts.domain.PipelineSegment("流式测试", false, v.systemName), v))
            synth.synthesize(seg, 1f, 1f, 1f, object : SynthesisListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { receivedBytes.addAndGet(length); first.countDown() }
                override fun onComplete() { done.countDown() }
                override fun onError(code: Int, message: String?) { fail("unexpected error $code: $message") }
            })
            assertTrue("first PCM must arrive before server finishes", first.await(5, TimeUnit.SECONDS))
            assertEquals(1L, release.count); assertEquals(1L, done.count)
            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(8192, receivedBytes.get()); assertEquals(1, hits.get())

            // Second run hits AudioCache without calling server again
            val cachedDone = CountDownLatch(1); val cachedBytes = AtomicInteger()
            synth.synthesize(seg, 1f, 1f, 1f, object : SynthesisListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { cachedBytes.addAndGet(length) }
                override fun onComplete() { cachedDone.countDown() }
                override fun onError(code: Int, message: String?) { fail("unexpected cache error $code") }
            })
            assertTrue(cachedDone.await(5, TimeUnit.SECONDS))
            assertEquals(8192, cachedBytes.get()); assertEquals(1, hits.get())
        } finally {
            release.countDown(); synth.shutdown(); adapter.shutdown()
            spoolRoot.deleteRecursively(); cacheRoot.deleteRecursively()
        }
    }

    @Test fun mp3StreamAvoidsTempFilesMapsBadPayloadToUnsupportedAndUsesStandbyBeforeAudio() {
        val tempDir = Files.createTempDirectory("mp3-no-temp").toFile()
        route("/mp3-ok") { e ->
            e.responseHeaders.add("Content-Type", "audio/mpeg")
            e.send(200, byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x60, 0xC4.toByte(), 1, 2, 3, 4))
        }
        route("/mp3-bad") { e ->
            e.responseHeaders.add("Content-Type", "text/html")
            e.send(200, "<html>error</html>".toByteArray())
        }
        val fakeDecoder: (Float, Long?, () -> Boolean, (ByteArray) -> Unit) -> OnlineMp3Decoder = { _, _, _, onPcm ->
            object : OnlineMp3Decoder {
                override var emittedBytes = 0L
                override fun feed(chunk: ByteArray, offset: Int, length: Int) {
                    if (length >= 2 && chunk[offset] == 0xFF.toByte()) {
                        val pcm = ByteArray(1024) { 7 }
                        emittedBytes += pcm.size
                        onPcm(pcm)
                    }
                }
                override fun finish() {}
                override fun close() {}
            }
        }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { null }, { true }, mp3DecoderFactory = fakeDecoder)
        val spoolRoot = Files.createTempDirectory("mp3-standby-spool").toFile()
        val synth = app.noveltts.engine.MultiSegmentSynthesizer(
            spoolDir = spoolRoot, silenceBetweenSegmentsMs = 0,
            retryPolicy = app.noveltts.engine.RetryPolicy(maxAttemptsPerVoice = 1, allowStandbyVoice = true),
            engineCall = adapter::synthesize,
        )
        try {
            // Valid MP3 streams without creating temp files and records desensitized online timing
            val okReq = SynthesisRequest("secret text")
            val okOut = Result()
            adapter.synthesize(voice(cfg("/mp3-ok").copy(format = "mp3")), okReq, okOut)
            okOut.await()
            assertEquals(0, okOut.error); assertEquals(1024, okOut.bytes)
            assertTrue("no temp mp3 files should be created", tempDir.listFiles().orEmpty().isEmpty())
            val snap = okReq.timing.snapshot()
            assertTrue(snap, snap.contains("online-"))
            assertFalse(snap.contains("secret text")); assertFalse(snap.contains(origin))

            // Bad HTML on HTTP 200 maps to UNSUPPORTED_AUDIO (not NETWORK_FAILED)
            val badOut = Result()
            adapter.synthesize(voice(cfg("/mp3-bad").copy(format = "mp3")), SynthesisRequest("bad"), badOut)
            badOut.await()
            assertEquals(SynthesisError.UNSUPPORTED_AUDIO, badOut.error); assertEquals(0, badOut.bytes)

            // Pre-audio failure falls back to standby voice cleanly via MultiSegmentSynthesizer
            val badVoice = voice(cfg("/mp3-bad").copy(format = "mp3")).copy(systemName = "noveltts:p:http-audio:bad")
            val goodVoice = voice(cfg("/mp3-ok").copy(format = "mp3")).copy(systemName = "noveltts:p:http-audio:good")
            val done = CountDownLatch(1); val bytes = AtomicInteger()
            synth.synthesize(
                listOf(app.noveltts.engine.PlannedSegment(
                    app.noveltts.domain.PipelineSegment("测试备用", true, badVoice.systemName),
                    badVoice, standbyVoice = goodVoice, useDefaultStandby = true,
                )),
                1f, 1f, 1f,
                object : SynthesisListener {
                    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {}
                    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) { bytes.addAndGet(length) }
                    override fun onComplete() { done.countDown() }
                    override fun onError(code: Int, message: String?) { fail("standby should recover, got $code") }
                },
            )
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1024, bytes.get())
        } finally {
            synth.shutdown(); adapter.shutdown()
            tempDir.deleteRecursively(); spoolRoot.deleteRecursively()
        }
    }

    @Test fun onlineNetworkTimingRecordsStallPhaseWithoutLeakingSecrets() {
        val release = CountDownLatch(1)
        route("/online-stall") { e ->
            release.await(5, TimeUnit.SECONDS)
            e.send(200, wav())
        }
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, client, { "super-secret-token" }, { true })
        val req = SynthesisRequest("private paragraph", deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(1))
        try {
            val out = Result()
            adapter.synthesize(voice(cfg("/online-stall", "bearer")), req, out)
            out.await()
            assertEquals(SynthesisError.NETWORK_FAILED, out.error)
            val snapshot = req.timing.snapshot()
            assertTrue(snapshot, snapshot.contains("phase=online-wait-headers"))
            assertFalse(snapshot.contains("super-secret-token"))
            assertFalse(snapshot.contains("private paragraph"))
            assertFalse(snapshot.contains(origin))
        } finally { release.countDown(); adapter.shutdown() }
    }

    @Test fun fetchModelsListsAndClassifiesWithoutSynthesisOrVoiceCatalogCalls() {
        val synthHits = AtomicInteger()
        val voiceHits = AtomicInteger()
        route("/stage2/v1/models") { e ->
            val payload = """{"data":[{"id":"dall-e-3"},{"id":"mimo-v2.5-tts"},{"id":"mimo-v2.5-tts"},{"id":"my-custom-relay"},{"id":"mimo-v2.5-tts-voiceclone"}]}"""
            e.send(200, payload.toByteArray())
        }
        route("/stage2/v1/chat/completions") { e -> synthHits.incrementAndGet(); e.send(500, ByteArray(0)) }
        route("/stage2/voices") { e -> voiceHits.incrementAndGet(); e.send(500, ByteArray(0)) }
        val models = kotlinx.coroutines.runBlocking {
            ServiceDiscovery.fetchModels("$origin/stage2/v1", "fixture-key", 15, client)
        }
        assertEquals(listOf("mimo-v2.5-tts", "my-custom-relay", "dall-e-3", "mimo-v2.5-tts-voiceclone"), models.map { it.id })
        assertEquals(app.noveltts.data.online.ModelTier.RECOMMENDED, models[0].tier)
        assertEquals(app.noveltts.data.online.ModelTier.NEUTRAL, models[1].tier)
        assertEquals(app.noveltts.data.online.ModelTier.CAUTION, models[2].tier)
        assertEquals(app.noveltts.data.online.ModelTier.CAUTION, models[3].tier)
        assertEquals(0, synthHits.get())
        assertEquals(0, voiceHits.get())
    }

    @Test fun openModelSelectionAllowsNewNamesAndReliesOnRuntimeMismatchFailFast() {
        val hits = AtomicInteger()
        route("/stage2-open-model") { e ->
            hits.incrementAndGet()
            e.send(200, mimoAudioResponse().toByteArray())
        }
        val futureVoice = mimoVoice("/stage2-open-model").let {
            it.copy(connection = it.connection!!.copy(model = "mimo-v3-future-model"))
        }
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "fixture-key" }, { true })
        try {
            val out = Result()
            adapter.synthesize(futureVoice, SynthesisRequest("正文"), out)
            out.await()
            assertEquals(0, out.error)
            assertEquals(1, hits.get())
        } finally { adapter.shutdown() }
    }

    @Test fun textOnly200ResponseRecordsUsageOnceAndHaltsMultiSegmentPlayback() {
        val hits = AtomicInteger()
        val usageCalls = AtomicInteger()
        val recordedTokens = java.util.concurrent.atomic.AtomicLong()
        route("/stage2-text-only") { e ->
            hits.incrementAndGet()
            val body = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"普通文本回复"}}],"usage":{"total_tokens":73}}"""
            e.send(200, body.toByteArray())
        }
        val v = mimoVoice("/stage2-text-only").let {
            it.copy(connection = it.connection!!.copy(model = "my-custom-alias"))
        }
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { "fixture-key" }, { true },
            usageRecord = { _, _, tokens -> usageCalls.incrementAndGet(); recordedTokens.addAndGet(tokens) })
        val root = Files.createTempDirectory("stage2-failfast").toFile()
        val synth = app.noveltts.engine.MultiSegmentSynthesizer(
            spoolDir = root,
            retryPolicy = app.noveltts.engine.RetryPolicy(maxAttemptsPerVoice = 3, allowStandbyVoice = true),
            silenceBetweenSegmentsMs = 0,
            engineCall = adapter::synthesize,
        )
        val done = CountDownLatch(1)
        val errCode = AtomicInteger()
        try {
            val segs = listOf(
                app.noveltts.engine.PlannedSegment(app.noveltts.domain.PipelineSegment("第一段", false, v.systemName), v),
                app.noveltts.engine.PlannedSegment(app.noveltts.domain.PipelineSegment("第二段", false, v.systemName), v),
            )
            synth.synthesize(segs, 1f, 1f, 1f, object : SynthesisListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = Unit
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) = Unit
                override fun onComplete() { done.countDown() }
                override fun onError(code: Int, message: String?) { errCode.set(code); done.countDown() }
            })
            assertTrue(done.await(8, TimeUnit.SECONDS))
            assertEquals(SynthesisError.MODEL_MISMATCH, errCode.get())
            assertEquals(1, hits.get())
            assertEquals(1, usageCalls.get())
            assertEquals(73L, recordedTokens.get())
        } finally { synth.shutdown(); adapter.shutdown(); root.deleteRecursively() }
    }

    @Test fun multiKeyPoolFailsOverOn429And401ButNeverReplays500OrTimeout() {
        val seenAuths = java.util.concurrent.CopyOnWriteArrayList<String>()
        val usageKeys = java.util.concurrent.CopyOnWriteArrayList<String>()
        val mode = java.util.concurrent.atomic.AtomicReference("429")
        route("/stage3-pool") { e ->
            val auth = e.requestHeaders.getFirst("api-key") ?: e.requestHeaders.getFirst("Authorization").orEmpty()
            seenAuths += auth
            when (mode.get()) {
                "429" -> if ("key-a" in auth) {
                    e.responseHeaders.add("Retry-After", "30")
                    e.send(429, ByteArray(0))
                } else {
                    e.send(200, mimoAudioResponse().toByteArray())
                }
                "401" -> if ("key-b" in auth) {
                    e.send(401, ByteArray(0))
                } else {
                    e.send(200, mimoAudioResponse().toByteArray())
                }
                "500" -> e.send(500, ByteArray(0))
            }
        }
        val scheduler = app.noveltts.data.online.ServiceKeyScheduler()
        val svc = app.noveltts.data.online.OnlineService(
            id = "service-stage3",
            endpoint = "$origin/stage3-pool",
            keyStrategy = app.noveltts.data.online.KeySelectionStrategy.ROUND_ROBIN,
            keySlots = listOf(
                app.noveltts.data.online.ServiceKeySlot("ka", "A"),
                app.noveltts.data.online.ServiceKeySlot("kb", "B"),
                app.noveltts.data.online.ServiceKeySlot("kc", "C"),
            ),
        )
        val secrets = mapOf("ka" to "key-a", "kb" to "key-b", "kc" to "key-c")
        val pool = object : KeyPoolSession {
            override fun select(descriptor: VoiceDescriptor, excludedKeyIds: Set<String>, pendingChars: Int) =
                scheduler.select(svc, excludedKeyIds, { "st-$it" }, { secrets[it] }, { _, _ -> null })
            override fun allowFailover(descriptor: VoiceDescriptor) = true
            override fun isSlotCurrent(descriptor: VoiceDescriptor, keyId: String, keyStamp: String) = true
            override fun beginInFlight(serviceId: String, keyId: String, chars: Int) = Unit
            override fun endInFlight(serviceId: String, keyId: String, chars: Int) = Unit
            override fun reportSuccess(serviceId: String, keyId: String) = scheduler.reportSuccess(serviceId, keyId)
            override fun reportRateLimited(serviceId: String, keyId: String, retryAfterSec: Long?) =
                scheduler.reportRateLimited(serviceId, keyId, retryAfterSec)
            override fun reportAuthFailed(serviceId: String, keyId: String, keyStamp: String) =
                scheduler.reportAuthFailed(serviceId, keyId, keyStamp)
            override fun reportQuotaExhausted(serviceId: String, keyId: String, keyStamp: String) =
                scheduler.reportQuotaExhausted(serviceId, keyId, keyStamp)
            override fun recordUsage(serviceId: String, keyId: String, chars: Int, tokens: Long) { usageKeys += keyId }
        }
        val v = mimoVoice("/stage3-pool").copy(serviceId = svc.id)
        val adapter = OnlineEngineAdapter(OnlinePack.MIMO, client, { null }, { true }, keyPool = pool)
        try {
            // 1. Key A gets 429 -> seamlessly fails over to Key B on same segment
            val r1 = Result()
            adapter.synthesize(v, SynthesisRequest("第一段"), r1)
            r1.await()
            assertEquals(0, r1.error)
            assertEquals(listOf("kb"), usageKeys.toList())
            assertEquals(2, seenAuths.size)

            // 2. Key B gets 401 -> fails over to Key C (Key A is still in cooldown!)
            seenAuths.clear(); usageKeys.clear(); mode.set("401")
            // Next round-robin cursor is kc -> succeeds directly, then force kb via fixed or another cycle:
            val r2 = Result()
            adapter.synthesize(v, SynthesisRequest("第二段"), r2)
            r2.await()
            assertEquals(0, r2.error)
            assertEquals(listOf("kc"), usageKeys.toList())

            // 3. HTTP 500 -> NEVER fails over to another key!
            seenAuths.clear(); usageKeys.clear(); mode.set("500")
            val r3 = Result()
            adapter.synthesize(v, SynthesisRequest("第三段"), r3)
            r3.await()
            assertEquals(500, r3.error)
            assertEquals(1, seenAuths.size)
            assertTrue(usageKeys.isEmpty())
        } finally { adapter.shutdown() }
    }

    @Test fun loopbackHttpPostFormWithInlineTemplatesSynthesizesWav() {
        val localServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val captured = java.util.concurrent.atomic.AtomicReference<Map<String, String>>()
        val capturedContentType = java.util.concurrent.atomic.AtomicReference<String>()
        localServer.createContext("/tts") { exchange ->
            try {
                capturedContentType.set(exchange.requestHeaders.getFirst("Content-Type"))
                captured.set(formFields(exchange.requestBody.bufferedReader().readText()))
                val audio = wav()
                exchange.responseHeaders.add("Content-Type", "audio/wav")
                exchange.sendResponseHeaders(200, audio.size.toLong())
                exchange.responseBody.use { it.write(audio) }
            } finally {
                exchange.close()
            }
        }
        localServer.executor = workers
        localServer.start()
        val localOrigin = "http://127.0.0.1:${localServer.address.port}"
        val conn = OnlineConnection(
            origin = localOrigin,
            auth = "none",
            path = "/tts",
            method = "POST",
            fields = mapOf("msg" to "say:{text}", "spk" to "zh-{providerVoiceId}", "spd" to "{rate}"),
            format = "wav",
            bodyEncoding = "form",
        )
        val adapter = OnlineEngineAdapter(OnlinePack.HTTP, onlineClient, { null }, { true })
        try {
            val res = Result()
            adapter.synthesize(voice(conn), SynthesisRequest("本机测试", rate = 1.5f), res)
            res.await()
            assertEquals(0, res.error)
            assertTrue(res.bytes > 0)
            assertTrue(capturedContentType.get().orEmpty().startsWith("application/x-www-form-urlencoded"))
            assertEquals(mapOf("msg" to "say:本机测试", "spk" to "zh-remote", "spd" to "1.5"), captured.get())
        } finally {
            adapter.shutdown()
            localServer.stop(0)
        }
    }

    @Test fun huoshanSynthesisSendsJsonAndDecodesBase64WavOverTls() {
        val captured = java.util.concurrent.atomic.AtomicReference<String>()
        route("/huoshan-ok") { e ->
            captured.set(e.requestBody.readBytes().decodeToString())
            e.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            val payload = JSONObject()
                .put("audio", JSONObject().put("data", java.util.Base64.getEncoder().encodeToString(wav())))
                .put("base_resp", JSONObject().put("status_code", 0).put("status_message", ""))
                .toString()
            e.send(200, payload.toByteArray())
        }
        val conn = OnlineConnection(origin, "none", "/huoshan-ok", "POST", format = "wav")
        val adapter = OnlineEngineAdapter(OnlinePack.HUOSHAN, client, { null }, { true })
        try {
            val res = Result()
            adapter.synthesize(
                voice(conn).copy(engineCode = OnlinePack.HUOSHAN, providerVoiceId = "tts.other.BV050_streaming", localeTag = "zh-CN"),
                SynthesisRequest("你好"),
                res,
            )
            res.await()
            assertEquals(0, res.error)
            assertEquals(12, res.bytes)
            assertEquals("start:24000:1", res.calls.first())
            assertEquals("done", res.calls.last())
            val json = JSONObject(captured.get())
            assertEquals("tts.other.BV050_streaming", json.getString("speaker"))
            assertEquals("zh", json.getString("language"))
            assertEquals("你好", json.getString("text"))
        } finally {
            adapter.shutdown()
        }
    }

    @Test fun huoshanSynthesisDecodesBase64Mp3OverTls() {
        val id3Mp3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        route("/huoshan-mp3") { e ->
            e.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            val payload = JSONObject()
                .put("audio", JSONObject().put("data", java.util.Base64.getEncoder().encodeToString(id3Mp3)))
                .put("base_resp", JSONObject().put("status_code", 0).put("status_message", ""))
                .toString()
            e.send(200, payload.toByteArray())
        }
        val conn = OnlineConnection(origin, "none", "/huoshan-mp3", "POST", format = "wav")
        val seenMp3 = java.io.ByteArrayOutputStream()
        val adapter = OnlineEngineAdapter(
            OnlinePack.HUOSHAN,
            client,
            { null },
            { true },
            mp3DecoderFactory = { _, _, _, onPcm ->
                object : OnlineMp3Decoder {
                    override var emittedBytes: Long = 0L
                    override fun feed(chunk: ByteArray, offset: Int, length: Int) {
                        seenMp3.write(chunk, offset, length)
                        val pcm = ByteArray(16) { 2 }
                        emittedBytes += pcm.size
                        onPcm(pcm)
                    }
                    override fun finish() = Unit
                    override fun close() = Unit
                }
            },
        )
        try {
            val res = Result()
            adapter.synthesize(
                voice(conn).copy(engineCode = OnlinePack.HUOSHAN, providerVoiceId = "zh_female_story", localeTag = "zh-CN"),
                SynthesisRequest("你好"),
                res,
            )
            res.await()
            assertEquals(0, res.error)
            assertEquals(16, res.bytes)
            assertArrayEquals(id3Mp3, seenMp3.toByteArray())
            assertEquals("start:24000:1", res.calls.first())
            assertEquals("done", res.calls.last())
        } finally {
            adapter.shutdown()
        }
    }

    @Test fun huoshanLongTextChunksStreamFirstPartBeforeSecondReturns() {
        val seenTexts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val firstAudioEmitted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val calls = AtomicInteger()
        route("/huoshan-chunked") { e ->
            val reqJson = JSONObject(e.requestBody.readBytes().decodeToString())
            seenTexts.add(reqJson.getString("text"))
            if (calls.incrementAndGet() == 2) {
                assertTrue(releaseSecond.await(5, TimeUnit.SECONDS))
            }
            e.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            val payload = JSONObject()
                .put("audio", JSONObject().put("data", java.util.Base64.getEncoder().encodeToString(wav())))
                .put("base_resp", JSONObject().put("status_code", 0).put("status_message", ""))
                .toString()
            e.send(200, payload.toByteArray())
        }
        val conn = OnlineConnection(origin, "none", "/huoshan-chunked", "POST", format = "wav")
        val adapter = OnlineEngineAdapter(OnlinePack.HUOSHAN, client, { null }, { true })
        val longText = "这是一段用于测试分段流式交付的句子。".repeat(25)
        try {
            val done = CountDownLatch(1)
            val totalBytes = AtomicInteger()
            var error = 0
            adapter.synthesize(
                voice(conn).copy(engineCode = OnlinePack.HUOSHAN, providerVoiceId = "tts.other.BV050_streaming", localeTag = "zh-CN"),
                SynthesisRequest(longText),
                object : SynthesisListener {
                    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = Unit
                    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                        totalBytes.addAndGet(length)
                        firstAudioEmitted.countDown()
                    }
                    override fun onComplete() = done.countDown()
                    override fun onError(code: Int, message: String?) { error = code; done.countDown() }
                },
            )
            assertTrue("第一段音频应在第二段返回前送达", firstAudioEmitted.await(5, TimeUnit.SECONDS))
            releaseSecond.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(0, error)
            assertEquals(2, seenTexts.size)
            assertEquals(longText, seenTexts.joinToString(""))
            assertEquals(24, totalBytes.get())
        } finally {
            releaseSecond.countDown()
            adapter.shutdown()
        }
    }

    @Test fun huoshanReportsUnsupportedAudioOnHttp200MalformedJson() {
        route("/huoshan-bad") { e ->
            e.responseHeaders.add("Content-Type", "application/json")
            e.send(200, "not-json".toByteArray())
        }
        val conn = OnlineConnection(origin, "none", "/huoshan-bad", "POST", format = "wav")
        val adapter = OnlineEngineAdapter(OnlinePack.HUOSHAN, client, { null }, { true })
        try {
            val res = Result()
            adapter.synthesize(
                voice(conn).copy(engineCode = OnlinePack.HUOSHAN, providerVoiceId = "tts.other.BV050_streaming"),
                SynthesisRequest("x"),
                res,
            )
            res.await()
            assertEquals(SynthesisError.UNSUPPORTED_AUDIO, res.error)
            assertEquals(0, res.bytes)
        } finally {
            adapter.shutdown()
        }
    }

}
