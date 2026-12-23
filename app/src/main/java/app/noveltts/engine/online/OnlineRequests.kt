package app.noveltts.engine.online

import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.engine.api.Ssml
import app.noveltts.engine.api.SynthesisRequest
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object OnlineRequests {
    private val PLACEHOLDER_PATTERN = Regex("\\{(text|providerVoiceId|rate|pitch|volume)\\}")

    fun authorized(url: String, connection: OnlineConnection, secret: String?): Request.Builder {
        val target = url.toHttpUrl()
        val origin = connection.origin.toHttpUrl()
        require(OnlinePack.isAllowedOrigin(target) && target.scheme == origin.scheme &&
            target.host == origin.host && target.port == origin.port)
        return Request.Builder().url(target).apply {
            when (connection.auth) {
                "none" -> Unit
                "azure-key" -> header("Ocp-Apim-Subscription-Key", requireNotNull(secret))
                "mimo-key" -> header("api-key", requireNotNull(secret))
                "bearer", "device-code" -> header("Authorization", "Bearer " + requireNotNull(secret))
                else -> error("不支持的认证方式")
            }
        }
    }

    fun synthesis(connection: OnlineConnection, secret: String?, voice: String, locale: String, req: SynthesisRequest, style: String? = null,
        instruction: String = ""): Request {
        val endpoint = connection.origin + connection.path
        val builder = authorized(endpoint, connection, secret)
        if (connection.auth == "mimo-key") return builder.post(
            MimoSpeech.requestBody(requireNotNull(connection.model), voice, req.text, instruction, MimoSpeech.supportsStreaming(connection))
                .toRequestBody("application/json".toMediaType())).build()
        if (connection.auth == "azure-key") {
            val prosody = "<prosody rate='${Ssml.ratePercent(req.rate)}' pitch='${Ssml.pitchPercent(req.pitch)}'>${Ssml.escapeXml(req.text)}</prosody>"
            val speech = if (style == null) prosody else "<mstts:express-as style='${Ssml.escapeXml(style)}'>$prosody</mstts:express-as>"
            val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' " +
                "xmlns:mstts='https://www.w3.org/2001/mstts' xml:lang='${Ssml.escapeXml(locale)}'><voice name='${Ssml.escapeXml(voice)}'>$speech</voice></speak>"
            return builder.header("X-Microsoft-OutputFormat", "riff-24khz-16bit-mono-pcm")
                .header("User-Agent", "NovelTTS").post(ssml.toRequestBody("application/ssml+xml".toMediaType())).build()
        }
        val effectiveRate = if (connection.inverseRate) (1f / req.rate).coerceIn(0.5f, 2f) else req.rate
        val rendered = connection.fields.mapValues { (_, value) ->
            when (value) {
                "{text}" -> req.text
                "{providerVoiceId}" -> voice
                "{rate}" -> effectiveRate
                "{pitch}" -> req.pitch
                "{volume}" -> req.volume
                is String -> if ('{' in value) {
                    PLACEHOLDER_PATTERN.replace(value) { match ->
                        when (match.groupValues[1]) {
                            "text" -> req.text
                            "providerVoiceId" -> voice
                            "rate" -> effectiveRate.toString()
                            "pitch" -> req.pitch.toString()
                            "volume" -> req.volume.toString()
                            else -> match.value
                        }
                    }
                } else value
                else -> value
            }
        }
        if (connection.method == "GET") {
            val url = endpoint.toHttpUrl().newBuilder()
            rendered.forEach { (key, value) -> url.addQueryParameter(key, value.toString()) }
            return builder.url(url.build()).build()
        }
        if (connection.bodyEncoding == "form") {
            val form = FormBody.Builder()
            rendered.forEach { (key, value) -> form.add(key, value.toString()) }
            return builder.post(form.build()).build()
        }
        return builder.post(JSONObject(rendered).toString().toRequestBody("application/json".toMediaType())).build()
    }
}
