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

enum class ModelTier {
    RECOMMENDED,
    NEUTRAL,
    CAUTION,
}

data class ModelAdvice(
    val tier: ModelTier,
    val note: String,
)

/**
 * Protocol-extensible soft advisor for model selection:
 * never locks out future models, proxy aliases, or new providers (e.g. Google TTS);
 * only ranks likely preset-voice TTS models first and surfaces gentle caution hints.
 */
object OnlineModelAdvisor {
    private val cautionTokens = listOf(
        "voiceclone", "voicedesign",
        "embedding", "rerank", "moderation",
        "dall-e", "gpt-image", "flux", "stable-diffusion", "sdxl", "midjourney", "imagen",
        "whisper", "transcribe", "-asr", "_asr", "-stt", "_stt",
        "-image", "_image", "-vision", "_vision", "-video", "_video", "sora", "kling",
    )

    private val knownNonTtsMimoIds = setOf(
        "mimo-v2-flash", "mimo-v2-pro", "mimo-v2-omni", "mimo-v2-vl",
        "mimo-7b-rl", "mimo-7b-base", "mimo-7b-sft", "mimo-vl-7b",
    )

    private val recommendedTokens = listOf("tts", "speech", "voice", "audio", "chirp", "journey")

    fun isOfficialMimoEndpoint(endpoint: String): Boolean {
        val host = runCatching { MimoDefaults.endpoint(endpoint).toHttpUrl().host }.getOrNull() ?: return false
        return host.equals("api.xiaomimimo.com", ignoreCase = true)
    }

    fun advise(model: String, provider: String = OnlinePack.MIMO, endpoint: String = ""): ModelAdvice {
        val raw = model.trim()
        val id = raw.lowercase(Locale.US)
        if (id.isEmpty()) {
            return ModelAdvice(ModelTier.NEUTRAL, "请填写或从列表选择语音模型")
        }
        if (id.endsWith("-voiceclone") || id.endsWith("-voicedesign") ||
            "voiceclone" in id || "voicedesign" in id
        ) {
            return ModelAdvice(ModelTier.CAUTION, "名称疑似声音克隆/设计模型，可能不兼容当前预置音色协议；仍可保存并试听确认")
        }
        if (cautionTokens.any { it in id }) {
            return ModelAdvice(ModelTier.CAUTION, "名称疑似非语音合成模型，仍可选用；建议先试听确认以免产生无效消费")
        }
        if (provider == OnlinePack.MIMO && (id in knownNonTtsMimoIds || id.startsWith("mimo-vl"))) {
            return ModelAdvice(ModelTier.CAUTION, "名称疑似通用对话/多模态模型，可能仅返回文本；仍可选用并试听确认")
        }
        if (provider == OnlinePack.MIMO && id == MimoDefaults.MODEL) {
            val official = endpoint.isBlank() || isOfficialMimoEndpoint(endpoint)
            return ModelAdvice(
                ModelTier.RECOMMENDED,
                if (official) "官方已验证预置音色语音模型（支持流式播报）" else "预置音色语音合成模型",
            )
        }
        if (recommendedTokens.any { it in id }) {
            return ModelAdvice(ModelTier.RECOMMENDED, "语音合成推荐模型（新版本或代理别名建议试听确认）")
        }
        return ModelAdvice(
            ModelTier.NEUTRAL,
            "新模型或自定义别名，均可选用保存；首次使用建议试听确认",
        )
    }
}

enum class KeySelectionStrategy(val label: String, val shortLabel: String) {
    ROUND_ROBIN("轮询（默认）", "轮询"),
    FAILOVER("顺序备用", "备用"),
    FIXED("固定使用", "固定");

    companion object {
        fun decode(raw: String): KeySelectionStrategy =
            entries.firstOrNull { it.name == raw } ?: error("不支持的 Key 调度策略：$raw")
    }
}

/** Non-sensitive metadata for one API Key slot inside an independent OnlineService; secrets stay in SecretStore. */
data class ServiceKeySlot(
    val id: String = DEFAULT_ID,
    val label: String = "",
    val enabled: Boolean = true,
    val dailyCharLimit: Int = 0,
    val dailyTokenLimit: Int = 0,
    val minBalance: Double? = null,
) {
    fun displayLabel(index: Int): String = label.trim().ifEmpty {
        if (id == DEFAULT_ID && index == 0) "默认 Key" else "Key ${index + 1}"
    }

    companion object {
        const val DEFAULT_ID = "default"
        const val MAX_KEYS = 10
    }
}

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
    val favorite: Boolean = false,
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
    // Service-level total daily local usage caps; 0 disables.
    val dailyCharLimit: Int = 0,
    val dailyTokenLimit: Int = 0,
    // Multi-Key pool metadata (empty in legacy single-key JSON -> implicitly single DEFAULT_ID slot).
    val keyStrategy: KeySelectionStrategy = KeySelectionStrategy.ROUND_ROBIN,
    val fixedKeyId: String = "",
    val keySlots: List<ServiceKeySlot> = emptyList(),
) {
    val effectiveKeySlots: List<ServiceKeySlot>
        get() = keySlots.ifEmpty { listOf(ServiceKeySlot(ServiceKeySlot.DEFAULT_ID, "默认 Key", enabled = true)) }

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
        require(model.matches(Regex("[A-Za-z0-9._-]{1,128}"))) {
            "模型 ID 仅支持 1–128 位字母、数字、点、下划线或连字符"
        }
        require(timeoutSec in 10..300) { "超时需要在 10–300 秒之间" }
        require(minBalance == null || (minBalance.isFinite() && minBalance in 0.0..1_000_000.0)) { "保底余额需要在 0–1000000 之间" }
        require(dailyCharLimit in 0..10_000_000) { "每日字符上限需要在 0–10000000 之间" }
        require(dailyTokenLimit in 0..100_000_000) { "每日 Token 上限需要在 0–100000000 之间" }
        require(keySlots.size <= ServiceKeySlot.MAX_KEYS && keySlots.map { it.id }.distinct().size == keySlots.size) {
            "每个在线服务最多配置 ${ServiceKeySlot.MAX_KEYS} 个不重复的 API Key"
        }
        keySlots.forEach { slot ->
            require(VoicePack.isValidId(slot.id)) { "Key 标识无效" }
            require(slot.label.length <= 40 && slot.label.none(Char::isISOControl)) { "Key 备注不能超过 40 字或含控制字符" }
            require(slot.dailyCharLimit in 0..10_000_000) { "单 Key 每日字符上限需要在 0–10000000 之间" }
            require(slot.dailyTokenLimit in 0..100_000_000) { "单 Key 每日 Token 上限需要在 0–100000000 之间" }
            require(slot.minBalance == null || (slot.minBalance.isFinite() && slot.minBalance in 0.0..1_000_000.0)) {
                "单 Key 保底余额需要在 0–1000000 之间"
            }
        }
        require(fixedKeyId.isEmpty() || effectiveKeySlots.any { it.id == fixedKeyId }) { "固定使用的 Key 不存在" }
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
                    .apply {
                        if (s.keyStrategy != KeySelectionStrategy.ROUND_ROBIN) put("keyStrategy", s.keyStrategy.name)
                        if (s.fixedKeyId.isNotEmpty()) put("fixedKeyId", s.fixedKeyId)
                        if (s.keySlots.isNotEmpty()) {
                            put("keySlots", JSONArray().apply {
                                s.keySlots.forEach { k ->
                                    put(JSONObject().put("id", k.id).put("label", k.label).put("enabled", k.enabled)
                                        .put("dailyCharLimit", k.dailyCharLimit)
                                        .put("dailyTokenLimit", k.dailyTokenLimit)
                                        .apply { k.minBalance?.let { put("minBalance", it) } })
                                }
                            })
                        }
                    }
                    .put("voices", JSONArray().apply { s.voices.forEach { v ->
                        put(JSONObject().put("id", v.id).put("remoteId", v.remoteId).put("name", v.name).put("locale", v.locale)
                            .put("instruction", v.instruction).put("volume", v.volume.toDouble()).put("enabled", v.enabled)
                            .put("speed", v.speed.toDouble()).put("pitch", v.pitch.toDouble()).put("gender", v.gender)
                            .put("favorite", v.favorite))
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
                keyStrategy = if (s.has("keyStrategy")) KeySelectionStrategy.decode(s.string("keyStrategy")) else KeySelectionStrategy.ROUND_ROBIN,
                fixedKeyId = if (s.has("fixedKeyId")) s.string("fixedKeyId") else "",
                keySlots = if (s.has("keySlots")) {
                    val slots = s.getJSONArray("keySlots")
                    require(slots.length() <= ServiceKeySlot.MAX_KEYS) { "API Key 数量超过上限" }
                    List(slots.length()) { k ->
                        val ko = slots.getJSONObject(k)
                        ServiceKeySlot(
                            id = ko.string("id"),
                            label = if (ko.has("label")) ko.string("label") else "",
                            enabled = if (ko.has("enabled")) ko.boolean("enabled") else true,
                            dailyCharLimit = if (ko.has("dailyCharLimit")) (ko.get("dailyCharLimit") as? Int) ?: error("单 Key 字符上限需要整数") else 0,
                            dailyTokenLimit = if (ko.has("dailyTokenLimit")) (ko.get("dailyTokenLimit") as? Int) ?: error("单 Key Token 上限需要整数") else 0,
                            minBalance = if (ko.has("minBalance") && !ko.isNull("minBalance")) (ko.get("minBalance") as? Number)?.toDouble() ?: error("单 Key 保底余额需要数字") else null,
                        )
                    }
                } else emptyList(),
                voices = List(voices.length()) { j ->
                    val v = voices.getJSONObject(j)
                    ServiceVoice(v.string("id"), v.string("remoteId"), v.string("name"), v.string("locale"),
                        if (v.has("instruction")) v.string("instruction") else "",
                        (v.get("volume") as? Number)?.toFloat() ?: error("音量需要数字"), v.boolean("enabled"),
                        if (v.has("speed")) (v.get("speed") as? Number)?.toFloat() ?: error("语速需要数字") else 1f,
                        if (v.has("pitch")) (v.get("pitch") as? Number)?.toFloat() ?: error("音调需要数字") else 1f,
                        if (v.has("gender")) (v.get("gender") as? Int) ?: error("声音分类需要整数") else -1,
                        if (v.has("favorite")) v.boolean("favorite") else false)
                }).validate()
        }
        require(result.map { it.id }.distinct().size == result.size) { "在线服务标识重复" }
        return result
    }

    private fun JSONObject.string(key: String): String = get(key) as? String ?: error("$key 需要字符串")
    private fun JSONObject.boolean(key: String): Boolean = get(key) as? Boolean ?: error("$key 需要布尔值")
}
