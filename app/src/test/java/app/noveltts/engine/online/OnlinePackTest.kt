package app.noveltts.engine.online

import app.noveltts.data.voicepack.*
import app.noveltts.engine.api.SynthesisRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class OnlinePackTest {
    private val root = generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
        .first { File(it, "examples/online").isDirectory }
    private fun example(name: String) = File(root, "examples/online/$name.json").readText()
    private fun body(request: okhttp3.Request) = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    @Test fun starterManifestsAndIds() {
        for (name in listOf("edge-zh", "azure-zh", "aispeech-zh", "http-audio", "baidu-zh")) {
            val p = OnlinePack.parse(example(name))
            assertTrue(p.voices.all { it.isOnline })
            assertTrue(p.engines.single().supported)
            assertEquals(VoicePackFormat.ONLINE_YAML, p.format)
            val output = ByteArrayOutputStream()
            SpeakerDirectory.export(p, p.voices, output)
            val next = ZipInputStream(output.toByteArray().inputStream()).use {
                assertEquals("online.yaml", it.nextEntry.name)
                val parsed = OnlinePack.parse(it.readBytes().decodeToString())
                assertNull(it.nextEntry)
                parsed
            }
            assertEquals("2", next.version)
            assertEquals(p.id, next.id)
            assertEquals(p.voices, next.voices)
            assertEquals(p.connection, next.connection)
        }
    }

    @Test fun invalidManifests() {
        val text = example("http-audio")
        val doc = JSONObject(text)
        val row = doc.getJSONArray("voices").getJSONObject(0)
        doc.getJSONArray("voices").put(row)
        val cases = listOf(doc.toString(), text.replace("https://", "http://"), text.replace("speech.example.org", "user@bad.test"),
            text.replace("/synthesize", "//other.test"), text.replace("{text}", "{secret}"), text.replace("{text}", "prefix{text"),
            text.replace("{text}", "bad}text"), text.replace("{text}", "{{text}}"),
            text.replace("https://speech.example.org", "http://localhost.evil.com"),
            text.replace("https://speech.example.org", "http://172.32.0.1:8080"),
            text.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"), text.replace("\"rate\": \"{rate}\"", "\"apiKey\": \"private\""),
            text.replace("\"provider\":", "\"ignored\": 42, \"provider\":"), text.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2, \"schemaVersion\": 1"))
        cases.forEachIndexed { i, input -> assertTrue("invalid case $i", runCatching { OnlinePack.parse(input) }.isFailure) }
    }

    @Test fun localAndLanHttpOriginsAreAllowedWhilePublicHttpRemainsBlocked() {
        val text = example("http-audio").replace("\"auth\": \"none\"", "\"auth\": \"bearer\"")
        for (allowed in listOf(
            "http://localhost:8080",
            "http://127.0.0.1:9880",
            "http://[::1]:5000",
            "http://10.0.0.5:8080",
            "http://172.16.0.1:8080",
            "http://172.31.255.254:8080",
            "http://192.168.1.100:5000",
            "http://tts-nas.local:8080",
        )) {
            val pack = OnlinePack.parse(text.replace("https://speech.example.org", allowed))
            val conn = pack.connection!!
            assertEquals(allowed, conn.origin)
            val req = OnlineRequests.synthesis(conn, "tok", "v1", "zh-CN", SynthesisRequest("你好"))
            assertEquals("http", req.url.scheme)
            assertEquals("Bearer tok", req.header("Authorization"))
        }
        for (blocked in listOf(
            "http://speech.example.org",
            "http://172.15.0.1:8080",
            "http://172.32.0.1:8080",
            "http://192.169.1.1:8080",
            "http://11.0.0.1:8080",
            "http://local.example.org",
            "http://.local",
        )) {
            assertTrue("should block $blocked", runCatching {
                OnlinePack.parse(text.replace("https://speech.example.org", blocked))
            }.isFailure)
        }
    }

    @Test fun postFormAndInlineTemplatesParseRenderAndRoundTrip() {
        val doc = JSONObject(example("http-audio"))
        val connObj = doc.getJSONObject("connection")
        connObj.put("origin", "http://192.168.1.20:8080")
        val synth = connObj.getJSONObject("synthesis")
        synth.remove("json")
        synth.put("form", JSONObject()
            .put("prompt", "say:{text}")
            .put("speaker", "zh-{providerVoiceId}")
            .put("speed", "r={rate}")
            .put("pitch", "{pitch}")
            .put("flag", true))
        val pack = OnlinePack.parse(doc.toString())
        val conn = pack.connection!!
        assertEquals("form", conn.bodyEncoding)
        // Ensure user text containing placeholder-like syntax is never re-interpolated.
        val req = SynthesisRequest("测试 & {rate} \$1", rate = 1.25f, pitch = 0.75f)
        val http = OnlineRequests.synthesis(conn, "tok", "xiaoxiao", "zh-CN", req)
        assertEquals("application/x-www-form-urlencoded", http.body!!.contentType()!!.toString())
        val decoded = body(http).split('&').associate {
            java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals("say:测试 & {rate} \$1", decoded["prompt"])
        assertEquals("zh-xiaoxiao", decoded["speaker"])
        assertEquals("r=1.25", decoded["speed"])
        assertEquals("0.75", decoded["pitch"])
        assertEquals("true", decoded["flag"])

        val out = ByteArrayOutputStream()
        SpeakerDirectory.export(pack, pack.voices, out)
        val reparsed = ZipInputStream(out.toByteArray().inputStream()).use {
            it.nextEntry
            OnlinePack.parse(it.readBytes().decodeToString())
        }
        assertEquals("form", reparsed.connection!!.bodyEncoding)
        assertEquals(conn.fields, reparsed.connection.fields)

        // Exact numeric placeholder in JSON keeps numeric JSON type; inline template becomes string.
        val jsonDoc = JSONObject(example("http-audio"))
        jsonDoc.getJSONObject("connection").getJSONObject("synthesis").getJSONObject("json")
            .put("text", "prefix:{text}")
            .put("voice", "v-{providerVoiceId}")
        val jsonConn = OnlinePack.parse(jsonDoc.toString()).connection!!
        val jsonBody = JSONObject(body(OnlineRequests.synthesis(jsonConn, "tok", "abc", "zh-CN", req)))
        assertEquals("prefix:测试 & {rate} \$1", jsonBody.getString("text"))
        assertEquals("v-abc", jsonBody.getString("voice"))
        assertEquals(1.25, jsonBody.getDouble("rate"), 0.001)

        // Reject mixing form with json or using form on GET.
        val mixed = JSONObject(doc.toString())
        mixed.getJSONObject("connection").getJSONObject("synthesis").put("json", JSONObject().put("text", "{text}").put("v", "{providerVoiceId}"))
        assertTrue(runCatching { OnlinePack.parse(mixed.toString()) }.isFailure)
        val getForm = JSONObject(doc.toString())
        getForm.getJSONObject("connection").getJSONObject("synthesis").put("method", "GET")
        assertTrue(runCatching { OnlinePack.parse(getForm.toString()) }.isFailure)
    }

    @Test fun typedJsonAndSafeGet() {
        val c = OnlinePack.parse(example("http-audio")).connection!!
        val req = SynthesisRequest("中文 &?/#\"\n", rate = 1.25f, pitch = 0.75f)
        val json = JSONObject(body(OnlineRequests.synthesis(c, null, "a&b", "zh", req)))
        assertEquals(req.text, json.getString("text"))
        assertEquals(1.25, json.getDouble("rate"), 0.0)
        val get = OnlineRequests.synthesis(OnlinePack.aispeech, null, "a&b", "zh", req)
        assertEquals(req.text, get.url.queryParameter("text"))
        assertEquals("a&b", get.url.queryParameter("voiceId"))
        assertEquals("0.8", get.url.queryParameter("speed"))
        assertFalse(get.url.queryParameterNames.contains("pitch"))
    }

    @Test fun azureRegionKeyAndSsml() {
        val cfg = OnlinePack.parse(example("azure-zh")).connection!!
        val req = OnlineRequests.synthesis(cfg, "test-only", "v'&", "zh-CN", SynthesisRequest("A<&", rate = 1.25f))
        assertEquals("eastasia.tts.speech.microsoft.com", req.url.host)
        assertEquals("test-only", req.header("Ocp-Apim-Subscription-Key"))
        assertEquals("riff-24khz-16bit-mono-pcm", req.header("X-Microsoft-OutputFormat"))
        assertTrue(body(req).contains("v&apos;&amp;"))
        assertTrue(body(req).contains("A&lt;&amp;"))
        assertTrue(body(req).contains("+25%"))
        assertTrue(runCatching { OnlineRequests.authorized("https://other.test/", cfg, "fixture") }.isFailure)
    }

    @Test fun catalogDiffPreservesOfflineRowsAndDefaults() {
        val pack = OnlinePack.parse(example("azure-zh"))
        val old = pack.voices[0]
        val new = listOf(Speaker(old.param, "新目录名", old.locale), Speaker("甲 乙", "新增", "zh-HK"))
        val diff = SpeakerDirectory.diff(pack, new)
        assertEquals(1, diff.added.size)
        assertEquals(1, diff.changed.size)
        assertEquals(pack.voices[1], diff.absent.single())
        val merged = SpeakerDirectory.merge(pack, new, setOf("甲 乙"))
        assertEquals(old.code, merged[0].code)
        assertEquals("新目录名", merged[0].name)
        assertEquals(pack.voices[1], merged[1])
        assertEquals(merged, SpeakerDirectory.merge(pack.copy(voices = merged), new, setOf("甲 乙")))
    }

    @Test fun azureStylesStayWithSpeakerAndRoundTrip() {
        val p = OnlinePack.parse(example("azure-zh"))
        val raw = """[{"ShortName":"zh-CN-XiaoxiaoNeural","LocalName":"晓晓","Locale":"zh-CN","StyleList":["chat","calm"]}]"""
        val list = SpeakerDirectory.parse(raw, p.connection!!.catalog!!)
        val merged = SpeakerDirectory.merge(p, list, emptySet()).map {
            if ("calm" in it.styles) it.copy(style = "calm") else it
        }
        val out = ByteArrayOutputStream()
        SpeakerDirectory.export(p, merged, out)
        val again = ZipInputStream(out.toByteArray().inputStream()).use { it.nextEntry; OnlinePack.parse(it.readBytes().decodeToString()) }
        assertEquals("calm", again.voices.first().style)
        assertTrue(body(OnlineRequests.synthesis(p.connection!!, "fixture", merged.first().param, "zh-CN",
            SynthesisRequest("x"), merged.first().style)).contains("style='calm'"))
    }

    @Test fun portableToolZipsReadWithProductionParser() {
        val dir = File(root, ".tmp/online-implementation-20261127")
        org.junit.Assume.assumeTrue(File(dir, "azure-zh-r2.zip").exists())
        listOf("edge-zh", "azure-zh", "aispeech-zh", "http-audio", "azure-zh-r2").forEach { name ->
            java.util.zip.ZipFile(File(dir, "$name.zip")).use { zip ->
                assertEquals(1, zip.size())
                val p = OnlinePack.parse(zip.getInputStream(zip.getEntry("online.yaml")).bufferedReader().use { it.readText() })
                assertTrue(p.voices.isNotEmpty())
                if (name == "azure-zh-r2") {
                    assertEquals("2", p.version)
                    assertEquals(0.95f, p.voices.last().speed, 0.001f)
                }
            }
        }
    }

    @Test fun malformedAndDuplicateCatalogsAreRejected() {
        val c = OnlinePack.parse(example("http-audio")).connection!!.catalog!!
        val row = """{"id":"a","name":"A","locale":"zh"}"""
        assertTrue(runCatching { SpeakerDirectory.parse("""{"voices":[$row,$row]}""", c) }.isFailure)
        assertTrue(runCatching { SpeakerDirectory.parse("""{"voices":[{"id":"a"}]}""", c) }.isFailure)
        assertEquals("a", SpeakerDirectory.parse("""{"voices":[$row]}""", c).single().id)
    }

    @Test fun acceptedBytesStayBoundedAndTruncatedWavFails() {
        val wav = wav()
        val decoded = OnlineWav.decode(wav, 0.5f) {}
        assertEquals(12, decoded.size)
        assertTrue(decoded.any { it.toInt() != 0 })
        assertTrue(runCatching { OnlineWav.decode(wav.copyOf(45), 1f) {} }.isFailure)
        assertTrue(runCatching { OnlineWav.decode(wav.clone().also { it[40] = -1 }, 1f) {} }.isFailure)
    }

    @Test fun baiduNewManifestIsDistinctAndBounded() {
        val p = OnlinePack.parse(example("baidu-zh"))
        assertEquals("0", p.voices.first().param)
        assertTrue(runCatching { OnlinePack.parse(example("baidu-zh").replace("\"providerVoiceId\": \"0\"", "\"providerVoiceId\": \"0,111\"")) }.isFailure)
    }

    @Test fun originalBaiduGetsExactPackIdentity() {
        val original = File(root, "test-fixtures/voicepacks").listFiles()?.singleOrNull { it.name.contains("BDoTTS") }
        org.junit.Assume.assumeNotNull(original)
        val dir = java.nio.file.Files.createTempDirectory("original-baidu").toFile()
        try {
            java.util.zip.ZipFile(original!!).use { zip ->
                for (name in listOf("config.yaml","engines.yaml")) zip.getInputStream(zip.getEntry(name)).use { input -> File(dir,name).outputStream().use { input.copyTo(it) } }
            }
            val pack = OriginalPackParser.parse(dir)
            assertEquals(OriginalPackParser.BAIDU_ORIGINAL, pack.id)
            assertTrue(pack.engines.single().supported)
            assertEquals(OnlinePack.baidu, pack.connection)
            assertEquals(OnlinePack.baidu, pack.connectionFor(OnlinePack.BAIDU))
            val resolved = pack.voices.mapNotNull { OriginalPackParser.resolveBaiduPer(it) }
            assertEquals(72, pack.voices.size)
            assertEquals(72, resolved.size)
            assertTrue(resolved.all { it.matches(Regex("0|[1-9][0-9]{0,8}")) })
            File(dir,"config.yaml").appendText("\n")
            val modified = OriginalPackParser.parse(dir)
            assertNotEquals(OriginalPackParser.BAIDU_ORIGINAL, modified.id)
            assertTrue(modified.engines.single().supported)
            assertEquals(OnlinePack.baidu, modified.connection)
        } finally { dir.deleteRecursively() }
    }

    @Test fun originalAispeechGetsExactPackIdentity() {
        val original = File(root, "test-fixtures/voicepacks").walkTopDown().firstOrNull { it.name.endsWith("思必驰.zip") }
        org.junit.Assume.assumeNotNull(original)
        val dir = java.nio.file.Files.createTempDirectory("original-aispeech").toFile()
        try {
            java.util.zip.ZipFile(original!!).use { z ->
                for (name in listOf("config.yaml", "engines.yaml")) File(dir, name).writeBytes(z.getInputStream(z.getEntry(name)).use { it.readBytes() })
            }
            val pack = OriginalPackParser.parse(dir)
            assertEquals("vp-d1d254256368d83e", pack.id)
            assertEquals(56, pack.voices.size)
            assertTrue(pack.engines.single().supported)
            assertEquals(OnlinePack.aispeech, pack.connection)
            File(dir, "engines.yaml").appendText("\n# other template")
            val modified = OriginalPackParser.parse(dir)
            assertNotEquals("vp-d1d254256368d83e", modified.id)
            assertTrue(modified.engines.single().supported)
            // Fixed built-in connection is always used; YAML url/template is never evaluated.
            assertEquals(OnlinePack.aispeech, modified.connection)
        } finally { dir.deleteRecursively() }
    }

    @Test fun originalMstransAndClipchampFixturesParseAsEdgeCompatibleOnlinePacks() {
        val fixtures = File(root, "test-fixtures/voicepacks").listFiles().orEmpty()
        val targets = fixtures.filter { it.name.contains("微软翻译") || it.name.contains("Clipchamp") }
        org.junit.Assume.assumeTrue(targets.isNotEmpty())
        for (zipFile in targets) {
            val dir = java.nio.file.Files.createTempDirectory("original-edge-compat").toFile()
            try {
                java.util.zip.ZipFile(zipFile).use { z ->
                    for (name in listOf("config.yaml", "engines.yaml")) {
                        File(dir, name).writeBytes(z.getInputStream(z.getEntry(name)).use { it.readBytes() })
                    }
                }
                val pack = OriginalPackParser.parse(dir)
                assertTrue(zipFile.name, pack.engines.single().supported)
                assertNull(zipFile.name, pack.connection)
                assertTrue(zipFile.name, pack.voices.isNotEmpty())
                assertTrue(zipFile.name, pack.voices.all { it.isOnline })
                assertTrue(zipFile.name, SupportedOriginalEngines.isEdgeCompatible(pack.engines.single().code))
                assertEquals("免填写 Key", VoiceCosts.describe(pack.engines.single().code, null, online = true).label)
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun huoshanBuiltinProviderParsesExportsAndUsesFixedConnection() {
        val text = JSONObject()
            .put("schemaVersion", 1).put("packId", "on-huoshan-test").put("revision", 1)
            .put("provider", OnlinePack.HUOSHAN).put("name", "火山翻译")
            .put("voices", org.json.JSONArray().put(JSONObject()
                .put("code", "hs-1").put("providerVoiceId", "tts.other.BV050_streaming")
                .put("name", "新新").put("locale", "zh-CN")))
            .toString()
        val pack = OnlinePack.parse(text)
        assertEquals(OnlinePack.huoshan, pack.connection)
        assertEquals(OnlinePack.HUOSHAN, pack.engines.single().code)
        assertTrue(pack.engines.single().supported)
        assertTrue(pack.voices.single().isOnline)
        assertEquals("免填写 Key", VoiceCosts.describe(OnlinePack.HUOSHAN, pack.connection, online = true).label)
        val withConnection = JSONObject(text).put("connection", JSONObject().put("origin", "https://evil.test")).toString()
        assertTrue(runCatching { OnlinePack.parse(withConnection) }.isFailure)
        val output = ByteArrayOutputStream()
        SpeakerDirectory.export(pack, pack.voices, output)
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            assertEquals("online.yaml", zip.nextEntry.name)
            val exported = zip.readBytes().decodeToString()
            assertFalse(exported.contains("connection"))
            val next = OnlinePack.parse(exported)
            assertEquals(pack.id, next.id)
            assertEquals("2", next.version)
            assertEquals(OnlinePack.huoshan, next.connection)
            assertEquals(pack.voices, next.voices)
        }
    }

    @Test fun originalHuoshanFixtureRegistersBuiltinConnectionWithoutTemplateExecution() {
        val zipFile = File(root, "test-fixtures/voicepacks").listFiles().orEmpty().firstOrNull { it.name.contains("火山翻译") }
        org.junit.Assume.assumeNotNull(zipFile)
        val dir = java.nio.file.Files.createTempDirectory("original-huoshan").toFile()
        try {
            java.util.zip.ZipFile(zipFile!!).use { z ->
                for (name in listOf("config.yaml", "engines.yaml")) {
                    File(dir, name).writeBytes(z.getInputStream(z.getEntry(name)).use { it.readBytes() })
                }
            }
            val pack = OriginalPackParser.parse(dir)
            assertEquals(243, pack.voices.size)
            assertTrue(pack.engines.single().supported)
            assertTrue(pack.voices.all { it.isOnline })
            assertEquals(OnlinePack.huoshan, pack.connection)
            assertEquals(OnlinePack.huoshan, pack.connectionFor(OnlinePack.HUOSHAN))
            File(dir, "engines.yaml").appendText("\n# template ignored\n")
            val modified = OriginalPackParser.parse(dir)
            assertNotEquals(pack.id, modified.id)
            assertEquals(OnlinePack.huoshan, modified.connection)
        } finally {
            dir.deleteRecursively()
        }
    }

}

internal fun wav(): ByteArray {
    val b = java.nio.ByteBuffer.allocate(52).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    fun tag(t: String) { b.put(t.toByteArray(Charsets.US_ASCII)) }
    tag("RIFF"); b.putInt(44); tag("WAVE"); tag("fmt "); b.putInt(16)
    b.putShort(1); b.putShort(1); b.putInt(16000); b.putInt(32000); b.putShort(2); b.putShort(16)
    tag("data"); b.putInt(8); listOf(1000, -500, 750, -250).forEach { b.putShort(it.toShort()) }
    return b.array()
}
