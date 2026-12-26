package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.data.voicepack.*
import app.noveltts.domain.sha256Hex
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class Speaker(val id: String, val name: String, val locale: String, val styles: List<String> = emptyList())
internal data class DirectoryDiff(val added: List<Speaker>, val changed: List<Speaker>, val absent: List<PackVoice>)

internal object SpeakerDirectory {
    fun fetch(c: OnlineConnection, key: String?, client: OkHttpClient = onlineClient): List<Speaker> {
        val spec = requireNotNull(c.catalog) { "此服务使用静态清单" }
        val request = OnlineRequests.authorized(c.origin + spec.path, c, key).build()
        return client.newCall(request).execute().use {
            require(it.isSuccessful) { httpStatus(it.code) }
            val input = requireNotNull(it.body).byteStream()
            parse(PackInput.readBytes(input, PackInput.MAX_CATALOG_BYTES).toString(Charsets.UTF_8), spec)
        }
    }

    fun parse(text: String, spec: SpeakerCatalogSpec): List<Speaker> {
        JsonInput.checkDepth(text)
        fun field(obj: JSONObject, path: String): Any =
            path.split('.').fold(obj as Any) { parent, key -> (parent as JSONObject).get(key) }
        val arr = if (spec.items.isEmpty()) JSONArray(text) else field(JSONObject(text), spec.items) as JSONArray
        require(arr.length() <= 5000) { "音色目录超过 5000 条" }
        val seen = HashSet<String>()
        return List(arr.length()) { index ->
            val row = arr.getJSONObject(index)
            fun value(key: String): String = (field(row, spec.fields.getValue(key)) as String).also {
                require(it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl)) { "目录字段无效" }
            }
            val styleList = spec.fields["styles"]?.let { row.optJSONArray(it) }
            val styles = if (styleList == null) emptyList() else OnlinePack.checkedStyles(List(styleList.length()) { styleList.get(it) })
            val speaker = Speaker(value("id"), value("name"), value("locale"), styles)
            try { java.util.Locale.Builder().setLanguageTag(speaker.locale) }
            catch (_: Exception) { throw IllegalArgumentException("音色语言标签无效：${speaker.locale}") }
            require(seen.add(speaker.id)) { "目录音色 ID 重复" }
            speaker
        }
    }

    fun diff(pack: VoicePack, speakers: List<Speaker>): DirectoryDiff {
        val old = pack.voices.groupBy { it.param }
        val live = speakers.associateBy { it.id }
        return DirectoryDiff(speakers.filter { it.id !in old }, speakers.filter { s ->
            old[s.id]?.any { it.name != s.name || it.locale != s.locale || it.styles != s.styles } == true
        }, pack.voices.filter { it.param !in live })
    }

    /** Retain original codes, author defaults, and absent voices. Only selected new rows are appended. */
    fun merge(pack: VoicePack, speakers: List<Speaker>, add: Set<String>): List<PackVoice> {
        val live = speakers.associateBy { it.id }
        val result = pack.voices.map { old ->
            live[old.param]?.let { old.copy(name = it.name, locale = it.locale, styles = it.styles, style = old.style?.takeIf(it.styles::contains)) } ?: old
        }.toMutableList()
        val known = result.mapTo(HashSet()) { it.param }
        val codes = result.mapTo(HashSet()) { it.code }
        val engine = pack.engines.single().code
        for (s in speakers.filter { it.id in add && it.id !in known }) {
            val hash = s.id.sha256Hex(12)
            val base = if (VoicePack.isValidId(s.id)) s.id else "v-$hash"
            var code = base
            var ordinal = 0
            while (!codes.add(code)) { code = "v-$hash-" + (++ordinal) }
            result.add(PackVoice("$engine:$code", s.name, s.locale, engineCode = engine, code = code, param = s.id,
                isOnline = true, styles = s.styles))
        }
        return result
    }

    fun export(pack: VoicePack, voices: List<PackVoice>, out: OutputStream) {
        val provider = pack.engines.single().code
        val json = JSONObject().put("schemaVersion", 1).put("packId", pack.id).put("revision", Math.addExact(pack.version.toInt(), 1))
            .put("provider", provider).put("name", pack.name)
        pack.connection?.takeUnless {
            provider == OnlinePack.AISPEECH || provider == OnlinePack.BAIDU || provider == OnlinePack.HUOSHAN
        }?.let { c ->
            val cfg = JSONObject()
            if (provider == OnlinePack.AZURE) cfg.put("region", c.origin.removePrefix("https://").substringBefore('.'))
            else {
                cfg.put("origin", c.origin).put("auth", c.auth)
                c.catalog?.let { cat -> cfg.put("catalog", JSONObject().put("path", cat.path).put("items", cat.items)
                    .put("fields", JSONObject(cat.fields))) }
                c.device?.let { d -> cfg.put("device", JSONObject().put("devicePath", d.devicePath).put("tokenPath", d.tokenPath)
                    .put("clientId", d.clientId).put("scope", d.scope)) }
                val synthFieldKey = when {
                    c.method == "GET" -> "query"
                    c.bodyEncoding == "form" -> "form"
                    else -> "json"
                }
                cfg.put("synthesis", JSONObject().put("path", c.path).put("method", c.method)
                    .put(synthFieldKey, JSONObject(c.fields))
                    .put("response", JSONObject().put("format", c.format)))
            }
            json.put("connection", cfg)
        }
        json.put("voices", JSONArray().apply { voices.forEach { v -> put(JSONObject()
            .put("name", v.name).put("code", v.code).put("locale", v.locale).put("providerVoiceId", v.param)
            .apply { if (v.styles.isNotEmpty()) put("styles", JSONArray(v.styles)) }
            .put("defaults", JSONObject().put("style", v.style).put("rate", v.speed.toDouble()).put("pitch", v.pitch.toDouble())
                .put("volume", v.volume.toDouble()))) } })
        val manifest = json.toString(2)
        val manifestBytes = manifest.toByteArray(Charsets.UTF_8)
        require(manifestBytes.size <= PackInput.MAX_MANIFEST_BYTES)
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(OnlinePack.FILE).apply { time = 946684800000L })
            zip.write(manifestBytes)
            zip.closeEntry()
        }
    }
}
