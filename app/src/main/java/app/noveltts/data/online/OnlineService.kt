package app.noveltts.data.online

import app.noveltts.data.JsonInput
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.data.voicepack.VoicePack
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

data class ServiceVoice(
    val id: String,
    val remoteId: String,
    val name: String,
    val locale: String = "zh-CN",
    val instruction: String = "",
    val volume: Float = 1f,
    val enabled: Boolean = true,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val gender: Int = -1,
)

data class OnlineService(
    val id: String = "service-" + UUID.randomUUID(),
    val revision: String = "",
    val name: String = "小米 MiMo",
    val provider: String = OnlinePack.MIMO,
    val endpoint: String = MimoDefaults.ENDPOINT,
    val model: String = MimoDefaults.MODEL,
    val timeoutSec: Int = 60,
    val enabled: Boolean = true,
    val voices: List<ServiceVoice> = MimoDefaults.voices,
    // Optional, explicitly configured same-origin directory; MiMo publishes a static voice list.
    val catalogPath: String = "",
    // Optional account-level minimum balance threshold; null or <= 0 disables balance stop.
    val minBalance: Double? = null,
    // Per-service (per-Key) daily local usage caps; 0 disables.
    val dailyCharLimit: Int = 0,
    val dailyTokenLimit: Int = 0,
) {
    fun connection(): OnlineConnection {
        val url = MimoDefaults.endpoint(endpoint).toHttpUrl()
        val origin = url.newBuilder().encodedPath("/").build().toString().removeSuffix("/")
        return OnlineConnection(origin, "mimo-key", url.encodedPath, model = model, timeoutSec = timeoutSec)
    }

    fun validate(): OnlineService {
        require(id.startsWith("service-") && VoicePack.isValidId(id)) { "服务标识无效" }
        require(revision.length <= 80 && revision.none(Char::isISOControl)) { "服务版本无效" }
        require(provider == OnlinePack.MIMO) { "此服务协议尚未接入" }
        require(name.isNotBlank() && name.length <= 80) { "服务名称需要 1–80 个字符" }
        require(model.matches(Regex("[A-Za-z0-9._-]{1,128}")) && !model.endsWith("-voiceclone") && !model.endsWith("-voicedesign")) {
            "请选择预置音色 TTS 模型；声音克隆和设计尚未接入"
        }
        require(timeoutSec in 10..300) { "超时需要在 10–300 秒之间" }
        require(minBalance == null || (minBalance.isFinite() && minBalance in 0.0..1_000_000.0)) { "保底余额需要在 0–1000000 之间" }
        require(dailyCharLimit in 0..10_000_000) { "每日字符上限需要在 0–10000000 之间" }
        require(dailyTokenLimit in 0..100_000_000) { "每日 Token 上限需要在 0–100000000 之间" }
        require(catalogPath.isEmpty() || (catalogPath.startsWith('/') && !catalogPath.startsWith("//") &&
            catalogPath.matches(Regex("/[A-Za-z0-9_./~-]*")) && catalogPath.split('/').none { it == "." || it == ".." })) {
            "音色目录须为同来源绝对路径，例如 /voices"
        }
        require(voices.size in 1..128 && voices.map { it.id }.distinct().size == voices.size) { "需要 1–128 个不同的音色预设" }
        voices.forEach {
            require(it.gender in setOf(-1, 1, 2)) { "声音分类无效" }
            require(VoicePack.isValidId(it.id)) { "音色预设标识无效" }
            require(it.remoteId.isNotBlank() && it.remoteId.length <= 128 && it.remoteId.none(Char::isISOControl)) { "音色 ID 无效" }
            require(it.name.isNotBlank() && it.name.length <= 80) { "音色名称需要 1–80 个字符" }
            require(it.instruction.length <= 2000) { "风格指令不能超过 2000 字符" }
            require(it.volume.isFinite() && it.volume in 0f..1f) { "音量需要在 0–100% 之间" }
            require(it.speed.isFinite() && it.speed in 0.25f..4f) { "语速需要在 0.25–4 倍之间" }
            require(it.pitch.isFinite() && it.pitch in 0.25f..2f) { "音调需要在 0.25–2 倍之间" }
            require(it.locale.isNotBlank() && it.locale.length <= 32) { "请填写语言，例如 zh-CN" }
            Locale.Builder().setLanguageTag(it.locale)
        }
        return copy(name = name.trim(), endpoint = MimoDefaults.endpoint(endpoint))
    }

    /** Discovery may add voices, but must never reset edited defaults or persistent IDs. */
    fun withDiscovered(discovered: List<ServiceVoice>): OnlineService {
        val known = voices.mapTo(HashSet()) { it.remoteId }
        val ids = voices.mapTo(HashSet()) { it.id }
        val added = discovered.filter { known.add(it.remoteId) }.map {
            if (ids.add(it.id)) it else it.copy(id = UUID.randomUUID().toString()).also { v -> ids.add(v.id) }
        }
        return copy(voices = voices + added).validate()
    }
}

object MimoDefaults {
    const val ENDPOINT = "https://api.xiaomimimo.com/v1/chat/completions"
    const val MODEL = "mimo-v2.5-tts"
    val voices = listOf(
        ServiceVoice("baihua", "白桦", "白桦 · 推荐旁白", instruction = "平稳自然地朗读，咬字清晰，保持同一种声音。"),
        ServiceVoice("bingtang", "冰糖", "冰糖 · 推荐对话", instruction = "自然地朗读人物对白，语气随内容变化，保持同一种声音。"),
        ServiceVoice("moli", "茉莉", "茉莉"),
        ServiceVoice("suda", "苏打", "苏打"),
        ServiceVoice("mimo-default", "mimo_default", "MiMo 默认", "und"),
        ServiceVoice("mia", "Mia", "Mia", "en-US"),
        ServiceVoice("chloe", "Chloe", "Chloe", "en-US"),
        ServiceVoice("milo", "Milo", "Milo", "en-US"),
        ServiceVoice("dean", "Dean", "Dean", "en-US"),
    )

    fun endpoint(value: String): String {
        val url = value.trim().toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "请输入不含账号、查询参数或片段的 HTTPS 地址"
        }
        val path = url.encodedPath.trimEnd('/')
        require(!path.endsWith("/audio/speech")) { "MiMo 使用 chat/completions 接口，请填写基地址或对应完整地址" }
        val full = when {
            path.isEmpty() -> "/v1/chat/completions"
            path.endsWith("/chat/completions") -> path
            else -> "$path/chat/completions"
        }
        return url.newBuilder().encodedPath(full).build().toString()
    }
}

object OnlineServiceJson {
    const val MAX_BYTES = 1024 * 1024

    fun encode(services: List<OnlineService>): String {
        require(services.size <= 32 && services.map { it.id }.distinct().size == services.size) { "服务过多或标识重复" }
        val json = JSONObject().put("schema", 1).put("services", JSONArray().apply {
            services.forEach { raw ->
                val s = raw.validate()
                put(JSONObject().put("id", s.id).put("revision", s.revision).put("name", s.name).put("provider", s.provider)
                    .put("endpoint", s.endpoint).put("model", s.model).put("timeoutSec", s.timeoutSec).put("enabled", s.enabled)
                    .put("catalogPath", s.catalogPath)
                    .apply { s.minBalance?.let { put("minBalance", it) } }
                    .put("dailyCharLimit", s.dailyCharLimit)
                    .put("dailyTokenLimit", s.dailyTokenLimit)
                    .put("voices", JSONArray().apply { s.voices.forEach { v ->
                        put(JSONObject().put("id", v.id).put("remoteId", v.remoteId).put("name", v.name).put("locale", v.locale)
                            .put("instruction", v.instruction).put("volume", v.volume.toDouble()).put("enabled", v.enabled)
                            .put("speed", v.speed.toDouble()).put("pitch", v.pitch.toDouble()).put("gender", v.gender))
                    } }))
            }
        }).toString(2)
        require(json.toByteArray().size <= MAX_BYTES) { "在线服务配置超过 1 MB" }
        return json
    }

    fun decode(text: String): List<OnlineService> {
        require(text.toByteArray().size <= MAX_BYTES) { "在线服务配置超过 1 MB" }
        JsonInput.checkDepth(text)
        val root = JSONObject(text)
        require(root.get("schema") == 1) { "在线服务配置版本不支持" }
        val rows = root.getJSONArray("services")
        require(rows.length() <= 32) { "在线服务超过 32 个" }
        val result = List(rows.length()) { i ->
            val s = rows.getJSONObject(i)
            val voices = s.getJSONArray("voices")
            require(voices.length() in 1..128)
            OnlineService(id = s.string("id"), revision = s.string("revision"), name = s.string("name"),
                provider = s.string("provider"), endpoint = s.string("endpoint"), model = s.string("model"),
                timeoutSec = (s.get("timeoutSec") as? Int) ?: error("超时需要整数"), enabled = s.boolean("enabled"),
                catalogPath = if (s.has("catalogPath")) s.string("catalogPath") else "",
                minBalance = if (s.has("minBalance") && !s.isNull("minBalance")) (s.get("minBalance") as? Number)?.toDouble() ?: error("保底余额需要数字") else null,
                dailyCharLimit = if (s.has("dailyCharLimit")) (s.get("dailyCharLimit") as? Int) ?: error("每日字符上限需要整数") else 0,
                dailyTokenLimit = if (s.has("dailyTokenLimit")) (s.get("dailyTokenLimit") as? Int) ?: error("每日 Token 上限需要整数") else 0,
                voices = List(voices.length()) { j ->
                    val v = voices.getJSONObject(j)
                    ServiceVoice(v.string("id"), v.string("remoteId"), v.string("name"), v.string("locale"),
                        if (v.has("instruction")) v.string("instruction") else "",
                        (v.get("volume") as? Number)?.toFloat() ?: error("音量需要数字"), v.boolean("enabled"),
                        if (v.has("speed")) (v.get("speed") as? Number)?.toFloat() ?: error("语速需要数字") else 1f,
                        if (v.has("pitch")) (v.get("pitch") as? Number)?.toFloat() ?: error("音调需要数字") else 1f,
                        if (v.has("gender")) (v.get("gender") as? Int) ?: error("声音分类需要整数") else -1)
                }).validate()
        }
        require(result.map { it.id }.distinct().size == result.size) { "在线服务标识重复" }
        return result
    }

    private fun JSONObject.string(key: String): String = get(key) as? String ?: error("$key 需要字符串")
    private fun JSONObject.boolean(key: String): Boolean = get(key) as? Boolean ?: error("$key 需要布尔值")
}
