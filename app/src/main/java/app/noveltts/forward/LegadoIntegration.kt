package app.noveltts.forward

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/** Matches LegadoTeam/legado HttpTTS and AnalyzeUrl's speakText/speakSpeed inputs. */
object LegadoIntegration {
    fun configJson(config: ForwardConfig): String {
        config.validationError()?.let { throw IllegalArgumentException(it) }
        val entry = JSONObject().put("id", 2026111601L).put("name", "NovelTTS · 本机规则")
            .put("url", "http://127.0.0.1:${config.port}/tts," +
                """{"method":"POST","headers":{"Content-Type":"application/json"},"body":{"text":{{JSON.stringify(String(speakText))}},"rate":{{Math.max(0.25,Math.min(4,speakSpeed/10))}}},"timeout":180000}""")
            .put("contentType", "audio/wav").put("pauseDuration", 0).put("concurrentRate", "1")
            .put("header", JSONObject().put("X-Token", config.token).toString()).put("enabledCookieJar", false)
        return JSONArray().put(entry).toString(2)
    }
}

/** Only the most recent launch can redeem a link. Never put the listener token in the URI. */
internal class LegadoImportLinks(private val elapsedMs: () -> Long) {
    private class Pending(val ticket: String, val config: ForwardConfig, val issuedAt: Long)
    private var pending: Pending? = null

    @Synchronized
    fun issue(config: ForwardConfig): String {
        val ticket = UUID.randomUUID().toString()
        pending = Pending(ticket, config, elapsedMs())
        val source = "http://127.0.0.1:${config.port}/legado/import?ticket=$ticket"
        return "legado://import/httpTTS?src=" + URLEncoder.encode(source, "UTF-8")
    }

    @Synchronized
    fun redeem(ticket: String?, config: ForwardConfig): Boolean {
        val link = pending ?: return false
        if (elapsedMs() - link.issuedAt >= 60_000L) {
            pending = null
            return false
        }
        if (ticket != link.ticket || link.config != config) return false
        pending = null
        return true
    }

    @Synchronized
    fun invalidate() {
        pending = null
    }
}
