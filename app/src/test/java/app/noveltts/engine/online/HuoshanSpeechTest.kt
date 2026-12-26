package app.noveltts.engine.online

import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.edge.EdgeGec
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class HuoshanSpeechTest {
    private fun body(request: Request) = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    @Test fun requestCarriesExtensionHeadersAndJsonPayload() {
        val request = HuoshanSpeech.request(
            "https://example.test", "/crx/tts/v1/", "tts.other.BV050_streaming", "zh-CN", "你好",
        )
        assertEquals("https://example.test/crx/tts/v1/", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals(HuoshanSpeech.EXTENSION_ORIGIN, request.header("Origin"))
        assertEquals("cross-site", request.header("Sec-Fetch-Site"))
        assertEquals("cors", request.header("Sec-Fetch-Mode"))
        assertEquals("empty", request.header("Sec-Fetch-Dest"))
        assertTrue(request.header("User-Agent")!!.contains("Chrome/${EdgeGec.CHROMIUM_MAJOR_VERSION}.0.0.0"))
        assertTrue(request.body!!.contentType().toString().startsWith("application/json"))
        val json = JSONObject(body(request))
        assertEquals("tts.other.BV050_streaming", json.getString("speaker"))
        assertEquals("zh", json.getString("language"))
        assertEquals("你好", json.getString("text"))
    }

    @Test fun chunksPreferSentenceBoundariesAndPreserveSurrogatePairs() {
        val text = "第一句结束了。第二句也结束了！第三句没有标点直接超长"
        val parts = HuoshanSpeech.chunks(text, maxChars = 15)
        assertEquals(listOf("第一句结束了。第二句也结束了！", "第三句没有标点直接超长"), parts)
        assertEquals(text, parts.joinToString(""))

        val emojis = "😀".repeat(6)
        val emojiParts = HuoshanSpeech.chunks(emojis, maxChars = 5)
        assertTrue(emojiParts.all { it.length <= 5 && it.codePointCount(0, it.length) * 2 == it.length })
        assertEquals(emojis, emojiParts.joinToString(""))

        val blankErr = assertThrows(HuoshanSpeech.Failure::class.java) { HuoshanSpeech.chunks("   \n\t ") }
        assertEquals(SynthesisError.BAD_REQUEST, blankErr.code)
    }

    @Test fun languageUsesLocaleLanguageSubtagWithEnglishFallback() {
        assertEquals("zh", HuoshanSpeech.languageFor("zh-CN"))
        assertEquals("zh", HuoshanSpeech.languageFor("zh-HK"))
        assertEquals("en", HuoshanSpeech.languageFor("en-US"))
        assertEquals("ja", HuoshanSpeech.languageFor("ja-JP"))
        assertEquals("pt", HuoshanSpeech.languageFor("pt-BR"))
        assertEquals("en", HuoshanSpeech.languageFor(""))
        assertEquals("en", HuoshanSpeech.languageFor("???"))
        assertEquals("en", HuoshanSpeech.languageFor("C"))
    }

    @Test fun decodesBase64WavAndMp3FromAudioData() {
        val wavPayload = JSONObject()
            .put("audio", JSONObject().put("data", Base64.getEncoder().encodeToString(wav())))
            .put("base_resp", JSONObject().put("status_code", 0))
            .toString()
        val decodedWav = HuoshanSpeech.decodeAudio(wavPayload)
        assertEquals(HuoshanSpeech.AudioFormat.WAV, decodedWav.format)
        assertArrayEquals(wav(), decodedWav.bytes)

        val id3Mp3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val id3Payload = JSONObject()
            .put("audio", JSONObject().put("data", Base64.getEncoder().encodeToString(id3Mp3)))
            .put("base_resp", JSONObject().put("status_code", 0))
            .toString()
        val decodedId3 = HuoshanSpeech.decodeAudio(id3Payload)
        assertEquals(HuoshanSpeech.AudioFormat.MP3, decodedId3.format)
        assertArrayEquals(id3Mp3, decodedId3.bytes)

        val rawMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00, 0, 0, 0, 0)
        val rawPayload = JSONObject()
            .put("audio", JSONObject().put("data", Base64.getEncoder().encodeToString(rawMp3)))
            .put("base_resp", JSONObject().put("status_code", 0))
            .toString()
        val decodedRaw = HuoshanSpeech.decodeAudio(rawPayload)
        assertEquals(HuoshanSpeech.AudioFormat.MP3, decodedRaw.format)
        assertArrayEquals(rawMp3, decodedRaw.bytes)
    }

    @Test fun rejectsMalformedEmptyAndMappedServiceErrorResponses() {
        fun failure(payload: String): HuoshanSpeech.Failure =
            assertThrows(HuoshanSpeech.Failure::class.java) { HuoshanSpeech.decodeAudio(payload) }

        assertEquals(SynthesisError.UNSUPPORTED_AUDIO, failure("not-json").code)
        assertEquals(SynthesisError.UNSUPPORTED_AUDIO, failure("{}").code)
        assertEquals(SynthesisError.UNSUPPORTED_AUDIO,
            failure(JSONObject().put("audio", JSONObject().put("data", "!!!")).toString()).code)
        assertEquals(SynthesisError.UNSUPPORTED_AUDIO,
            failure(JSONObject().put("audio", JSONObject().put("data", Base64.getEncoder().encodeToString("not-wav".toByteArray())))
                .put("base_resp", JSONObject().put("status_code", 0)).toString()).code)
        assertEquals(SynthesisError.BAD_REQUEST,
            failure(JSONObject().put("audio", JSONObject().put("data", null))
                .put("base_resp", JSONObject().put("status_code", 400).put("status_message", "")).toString()).code)
        assertEquals(429,
            failure(JSONObject().put("audio", JSONObject().put("data", null))
                .put("base_resp", JSONObject().put("status_code", 429).put("status_message", "too fast")).toString()).code)
        assertEquals(SynthesisError.SYNTHESIS_FAILED,
            failure(JSONObject().put("audio", JSONObject().put("data", null))
                .put("base_resp", JSONObject().put("status_code", 1001).put("status_message", "bad speaker")).toString()).code)
    }
}
