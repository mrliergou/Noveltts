package app.noveltts.data.voicepack

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoicePackParserTest {
    @get:Rule val temp = TemporaryFolder()

    private val enginesYaml = """
        !!org.nobody.multitts.tts.engine.EngineConfig
        engines:
        - code: edgetts
          name: EdgeTTS
          note: null
          type: inner
        - code: microsoft
          name: 微软离线
          note: 需要许可证
          type: inner
    """.trimIndent()

    private val configYaml = """
        edgetts:
        - !!org.nobody.multitts.tts.speaker.Speaker
          avatar: null
          code: zh-CN-YunxiNeural
          desc: 小说、活泼、阳光
          extendUI: null
          gender: 1
          locale: zh-CN
          name: 男青年-云希🦄
          note: null
          param: zh-CN-YunxiNeural
          pitch: 1.1
          sampleRate: 24000
          speed: 1.2
          type: 1
          volume: 0.9
        - !!org.nobody.multitts.tts.speaker.Speaker
          code: en-US-AriaNeural
          gender: 2
          name: Aria
          param: en-US-AriaNeural
          type: 1
        microsoft:
        - !!org.nobody.multitts.tts.speaker.Speaker
          code: zh-CN-XiaoxiaoNeural
          gender: 2
          locale: zh-CN
          name: 晓晓
          param: zh-CN-XiaoxiaoNeural
          type: 0
        custom:
        - code: some-voice
          name: 自定义
    """.trimIndent()

    @Test
    fun packInputEnforcesStreamLimitsAndModelDirectoryContainment() {
        assertArrayEquals(byteArrayOf(1, 2, 3), PackInput.readBytes(byteArrayOf(1, 2, 3).inputStream(), 3))
        assertArrayEquals(byteArrayOf(), PackInput.readBytes(byteArrayOf().inputStream(), 0))
        assertThrows(IOException::class.java) { PackInput.copy(ByteArray(9).inputStream(), null, 8) }
        assertThrows(IOException::class.java) { PackInput.checkLength(9, 8) }
        assertThrows(IOException::class.java) { PackInput.readFile(temp.newFile().apply { writeBytes(ByteArray(9)) }, 8) }

        var consumed = 0
        val endless = object : InputStream() {
            override fun read(): Int { consumed++; return 1 }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val count = minOf(3, length)
                repeat(count) { bytes[offset + it] = 1 }
                consumed += count
                return count
            }
        }
        val output = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { PackInput.copy(endless, output, 8) }
        assertEquals(9, consumed)
        assertTrue(output.size() <= 8)

        val stalled = object : InputStream() {
            override fun read(): Int = 0
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = 0
        }
        assertThrows(IOException::class.java) { PackInput.copy(stalled, null, 8) }

        val directory = temp.newFolder()
        assertEquals(
            File(directory, "microsoft/Microsoft.zh-CN.Xiaoxiao").canonicalFile,
            embeddedModelDirectory(directory, "Microsoft.zh-CN.Xiaoxiao"),
        )
        for (code in listOf("", " ", ".", "..", "../other/voice", "../../outside", "../microsoft-other/voice", "bad\u0000code")) {
            assertNull("Accepted model code: $code", embeddedModelDirectory(directory, code))
        }
    }

    @Test
    fun embeddedLicenseFollowsPrioritySkipsBlankOrOversizedAndStaysInsidePack() {
        val packDir = temp.newFolder("offline-pack")
        val modelDir = embeddedModelDirectory(packDir, "Microsoft.zh-CN.Xiaoxiao")!!.apply { mkdirs() }

        assertNull(embeddedLicenseFile(packDir, modelDir))
        assertNull(readEmbeddedLicense(null))

        val rootLic = File(packDir, "license.txt").apply { writeText("  root-license  \n") }
        assertEquals(rootLic.canonicalFile, embeddedLicenseFile(packDir, modelDir))
        assertEquals("root-license", readEmbeddedLicense(embeddedLicenseFile(packDir, modelDir)))

        val engineLic = File(packDir, "microsoft/license.txt").apply { writeText("engine-license") }
        assertEquals(engineLic.canonicalFile, embeddedLicenseFile(packDir, modelDir))
        assertEquals("engine-license", readEmbeddedLicense(embeddedLicenseFile(packDir, modelDir)))

        val voiceLic = File(modelDir, "license.txt").apply { writeText("voice-license") }
        assertEquals(voiceLic.canonicalFile, embeddedLicenseFile(packDir, modelDir))
        assertEquals("voice-license", readEmbeddedLicense(embeddedLicenseFile(packDir, modelDir)))

        // Blank or oversized voice-level license falls back to engine-level license.txt
        voiceLic.writeText("   \n\t  ")
        assertEquals(engineLic.canonicalFile, embeddedLicenseFile(packDir, modelDir))
        voiceLic.writeBytes(ByteArray((PackInput.MAX_LICENSE_BYTES + 1).toInt()) { 'a'.code.toByte() })
        assertEquals(engineLic.canonicalFile, embeddedLicenseFile(packDir, modelDir))
        assertNull(readEmbeddedLicense(voiceLic))

        // Path outside pack directory is never accepted as modelDirectory license candidate
        val outside = temp.newFolder("outside").apply { File(this, "license.txt").writeText("outside-secret") }
        assertEquals(engineLic.canonicalFile, embeddedLicenseFile(packDir, outside))
    }

    @Test
    fun packYamlParsesMetadataCachesSafelyAndComputesStablePackIds() {
        val pack = PackYaml.parse(configYaml, enginesYaml)
        assertEquals(listOf("edgetts", "microsoft", "custom"), pack.engines.map { it.code })
        assertTrue(pack.engines[0].supported)
        assertTrue(pack.engines[1].supported)
        assertFalse(pack.engines[2].supported)
        assertFalse(PackYaml.stripTags(enginesYaml).contains("!!"))

        val yunxi = pack.voices.first { it.code == "zh-CN-YunxiNeural" }
        assertEquals("男青年-云希🦄", yunxi.name)
        assertEquals(1.2f, yunxi.speed, 0.0001f)
        assertTrue(yunxi.isOnline)
        assertFalse(pack.voices.first { it.code == "zh-CN-XiaoxiaoNeural" }.isOnline)
        assertEquals("en-US", pack.voices.first { it.code == "en-US-AriaNeural" }.locale)
        assertEquals("zh-CN", pack.voices.first { it.code == "some-voice" }.locale)

        val directory = temp.newFolder()
        val rawConfig = "edgetts:\n- code: en-US-AriaNeural\n  name: Aria\n".toByteArray()
        val rawEngines = "engines:\n- code: edgetts\n  name: Edge\n".toByteArray()
        File(directory, OriginalPackParser.CONFIG_NAME).writeBytes(rawConfig)
        File(directory, OriginalPackParser.ENGINES_NAME).writeBytes(rawEngines)
        val id = OriginalPackParser.packId(rawConfig, rawEngines)
        assertTrue(id.startsWith("vp-") && id.length == 19)
        assertEquals(id, OriginalPackParser.packId(directory))
        assertEquals(id, OriginalPackParser.parse(directory).id)
        assertNotEquals(id, OriginalPackParser.packId(rawConfig, rawEngines.copyOf(rawEngines.size + 1)))

        val cached = PackYaml.parse(rawConfig.decodeToString(), rawEngines.decodeToString())
        assertSame(cached, PackYaml.parse(rawConfig.decodeToString(), rawEngines.decodeToString()))
        assertThrows(UnsupportedOperationException::class.java) { (cached.voices as MutableList<*>).clear() }
        assertThrows(Exception::class.java) { PackYaml.parse("edgetts: [", rawEngines.decodeToString()) }

        val workers = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0 until 40).map { index ->
                Callable {
                    val name = "voice-${index % 10}"
                    assertEquals(name, PackYaml.parse("edgetts:\n- code: v\n  name: $name\n", rawEngines.decodeToString()).voices.single().name)
                }
            }
            workers.invokeAll(jobs).forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun installRecoveryAndCatalogInstallStateRecognizeRevisionsSafely() {
        val opId = "00000000-0000-0000-0000-000000000001"
        fun makePack(root: File, name: String) = File(root, name).apply { mkdirs(); File(this, "valid").writeText("ok") }
        val root1 = temp.newFolder()
        makePack(root1, ".backup-voices-$opId")
        makePack(root1, ".tmp-$opId")
        makePack(root1, ".tmp-unknown")
        PackInstallRecovery.recover(root1) { File(it, "valid").isFile }
        assertTrue(File(root1, "voices/valid").isFile)
        assertFalse(File(root1, ".tmp-$opId").exists())
        assertTrue(File(root1, ".tmp-unknown").exists())

        val root2 = temp.newFolder()
        makePack(root2, "voices")
        makePack(root2, ".backup-voices-$opId")
        PackInstallRecovery.recover(root2) { File(it, "valid").isFile }
        assertFalse(File(root2, ".backup-voices-$opId").exists())

        val digest = "ab".repeat(32)
        val entry = CatalogEntry(id = "listing", name = "目录", url = "https://example.org/voices.zip", sha256 = digest)
        val installed = VoicePack(id = "vp-real", name = "原包", sourceUrl = entry.url, contentRevision = digest.uppercase())
        assertEquals(CatalogInstallState.IDENTICAL, entry.installState(listOf(installed.copy(sourceUrl = null))))
        assertEquals(CatalogInstallState.RELATED, entry.copy(sha256 = "cd".repeat(32)).installState(listOf(installed)))
        assertEquals(CatalogInstallState.RELATED, entry.copy(sha256 = null).installState(listOf(installed)))
        assertEquals(CatalogInstallState.AVAILABLE, entry.installState(listOf(VoicePack(id = "else", name = entry.name))))
    }

    @Test
    fun originalPackSupportsMixedAndRelaxedBuiltInEnginesWithoutEvaluatingTemplates() {
        val dir = temp.newFolder("mixed-original")
        File(dir, OriginalPackParser.ENGINES_NAME).writeText(
            """
            engines:
            - code: edgetts
              name: EdgeTTS
            - code: mstrans
              name: 微软翻译
            - code: clipchamp
              name: Clipchamp
            - code: http_aispeech
              name: 思必驰
              url: https://evil.example.com/override?text={{speakText}}
            - code: bdotts
              name: 百度在线
            - code: azure-speech
              name: Azure
            - code: msctts
              name: 未支持引擎
            """.trimIndent(),
        )
        File(dir, OriginalPackParser.CONFIG_NAME).writeText(
            """
            edgetts:
            - code: zh-CN-YunxiNeural
              name: 云希
            mstrans:
            - code: zh-CN-XiaochenMultilingualNeural
              name: 晓辰
            clipchamp:
            - code: zh-CN-XiaoxiaoNeural
              name: 晓晓
              param: zh-CN-XiaoxiaoNeural,Default,@role,@styleDegree
            http_aispeech:
            - code: linbafp_qingxin
              name: 零八
            bdotts:
            - code: junhao_
              name: 军浩
              param: 4121,112
            - code: '4154_112'
              name: 编号回退
              param: ""
            - code: invalid_voice
              name: 无效编号
              param: non-numeric
            azure-speech:
            - code: zh-CN-YunyangNeural
              name: 云扬
            msctts:
            - code: legacy_speaker
              name: 讯飞旧包
            """.trimIndent(),
        )
        val pack = OriginalPackParser.parse(dir)
        val byCode = pack.engines.associateBy { it.code }
        for (supported in listOf("edgetts", "mstrans", "clipchamp", "http_aispeech", "bdotts", "azure-speech")) {
            assertTrue("expected supported: $supported", byCode.getValue(supported).supported)
        }
        assertFalse(byCode.getValue("msctts").supported)

        // Per-engine connections isolate auth requirements and ignore YAML url overrides.
        assertNull(pack.connectionFor("edgetts"))
        assertNull(pack.connectionFor("mstrans"))
        assertNull(pack.connectionFor("clipchamp"))
        assertEquals(OnlinePack.aispeech, pack.connectionFor("http_aispeech"))
        assertEquals(OnlinePack.baidu, pack.connectionFor("bdotts"))
        assertEquals(OnlinePack.azure("eastasia"), pack.connectionFor("azure-speech"))
        assertNull(pack.connectionFor("msctts"))
        assertEquals(OnlinePack.baidu, pack.connection)
        assertEquals(setOf(OnlinePack.aispeech, OnlinePack.baidu, OnlinePack.azure("eastasia")), pack.allConnections().toSet())

        // Online flag is set even when YAML omits type: 1.
        assertTrue(pack.voices.filter { it.engineCode != "msctts" }.all { it.isOnline })

        // Baidu per resolution: param prefix -> code prefix -> null.
        val baiduVoices = pack.voices.filter { it.engineCode == "bdotts" }.associateBy { it.code }
        assertEquals("4121", OriginalPackParser.resolveBaiduPer(baiduVoices.getValue("junhao_")))
        assertEquals("4154", OriginalPackParser.resolveBaiduPer(baiduVoices.getValue("4154_112")))
        assertNull(OriginalPackParser.resolveBaiduPer(baiduVoices.getValue("invalid_voice")))
    }
}
