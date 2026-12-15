package app.noveltts.engine.online

import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.SynthesisError
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

internal fun mimoAudioResponse(data: String = Base64.getEncoder().encodeToString(wav()), finish: String = "stop"): String =
    JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", finish)
        .put("message", JSONObject().put("audio", JSONObject().put("data", data))))).toString()

class MimoSpeechTest {
    @Test fun requestSeparatesStyleAndTextAndEscapesAllUserContent() {
        val text = "她说：\"你好\\再见\"\n🙂"
        val body = JSONObject(MimoSpeech.requestBody("mimo-v2.5-tts", "白桦", text, "慢一点"))
        assertEquals("user", body.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("慢一点", body.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertEquals("assistant", body.getJSONArray("messages").getJSONObject(1).getString("role"))
        assertEquals(text, body.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals("白桦", body.getJSONObject("audio").getString("voice"))
        assertEquals("wav", body.getJSONObject("audio").getString("format"))
        assertFalse(body.getBoolean("stream"))
        assertFalse(body.has("speed")); assertFalse(body.has("pitch")); assertFalse(body.has("input"))
        val blank = JSONObject(MimoSpeech.requestBody("model", "voice", "正文", ""))
        assertEquals(1, blank.getJSONArray("messages").length())
    }

    @Test fun base64WavNormalizesAndAppliesVolume() {
        assertArrayEquals(OnlineWav.decode(wav(), .5f) {}, MimoSpeech.decodeJson(mimoAudioResponse(), .5f) {})
        assertArrayEquals(ByteArray(12), MimoSpeech.decodeJson(mimoAudioResponse(), 0f) {})
    }

    @Test fun emptyMalformedAndTruncatedResponsesReturnSpecificErrors() {
        val cases = listOf(
            "{}" to SynthesisError.UNSUPPORTED_AUDIO,
            "not json" to SynthesisError.UNSUPPORTED_AUDIO,
            "{\"choices\":[]}" to SynthesisError.UNSUPPORTED_AUDIO,
            "{\"error\":{\"message\":\"sensitive upstream error\"}}" to SynthesisError.SERVICE_ACCESS,
            mimoAudioResponse(finish = "length") to SynthesisError.BAD_REQUEST,
            mimoAudioResponse(finish = "content_filter") to SynthesisError.SERVICE_ACCESS,
            mimoAudioResponse(finish = "unknown") to SynthesisError.UNSUPPORTED_AUDIO,
            mimoAudioResponse(data = "") to SynthesisError.UNSUPPORTED_AUDIO,
            mimoAudioResponse(data = "%%%") to SynthesisError.UNSUPPORTED_AUDIO,
            mimoAudioResponse(data = Base64.getEncoder().encodeToString("not wav".toByteArray())) to SynthesisError.UNSUPPORTED_AUDIO,
        )
        cases.forEach { (json, expected) ->
            val error = runCatching { MimoSpeech.decodeJson(json, 1f) {} }.exceptionOrNull()
            assertTrue(error.toString(), error is MimoSpeech.Failure)
            assertEquals(expected, (error as MimoSpeech.Failure).code)
            assertFalse(error.message.orEmpty().contains("sensitive upstream error"))
        }
    }

    @Test fun cancellationIsNotConvertedIntoAnAudioParseError() {
        val cancelled = java.io.IOException("cancelled")
        val actual = runCatching { MimoSpeech.decodeJson(mimoAudioResponse(), 1f) { throw cancelled } }.exceptionOrNull()
        assertSame(cancelled, actual)
    }

    @Test fun oversizedJsonIsRejectedBeforeParsing() {
        val error = runCatching { MimoSpeech.decodeJson(" ".repeat(24 * 1024 * 1024 + 1), 1f) {} }.exceptionOrNull()
        assertTrue(error is ResourceLimitException)
    }

    @Test fun textOnlyResponseReportsModelMismatchAndPreservesUsage() {
        val withUsage = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
                .put("message", JSONObject().put("role", "assistant").put("content", "这是一段普通文本回复"))))
            .put("usage", JSONObject().put("total_tokens", 88))
            .toString()
        val err1 = runCatching { MimoSpeech.decodeJsonWithUsage(withUsage, 1f) {} }.exceptionOrNull() as MimoSpeech.Failure
        assertEquals(SynthesisError.MODEL_MISMATCH, err1.code)
        assertEquals(88L, err1.reportedTokens)
        assertTrue(err1.usageReported)

        val withoutUsage = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
                .put("message", JSONObject().put("role", "assistant").put("content", "普通文本"))))
            .toString()
        val err2 = runCatching { MimoSpeech.decodeJsonWithUsage(withoutUsage, 1f) {} }.exceptionOrNull() as MimoSpeech.Failure
        assertEquals(SynthesisError.MODEL_MISMATCH, err2.code)
        assertEquals(0L, err2.reportedTokens)
        assertFalse(err2.usageReported)
        assertTrue(err2.message.orEmpty().contains("未返回用量"))
    }
}
