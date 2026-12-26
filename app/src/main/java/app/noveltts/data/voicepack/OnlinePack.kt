package app.noveltts.data.voicepack

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.Locale

/** Validated, declarative connection. Credentials are attached by the user to this origin. */
data class OnlineConnection(
    val origin: String,
    val auth: String,
    val path: String,
    val method: String = "POST",
    val fields: Map<String, Any> = emptyMap(),
    val format: String = "wav",
    val catalog: SpeakerCatalogSpec? = null,
    val device: DeviceAuthSpec? = null,
    val inverseRate: Boolean = false,
    val model: String? = null,
    val timeoutSec: Int? = null,
    val bodyEncoding: String = "json",
)

data class DeviceAuthSpec(val devicePath: String, val tokenPath: String, val clientId: String, val scope: String)

data class SpeakerCatalogSpec(val path: String, val items: String, val fields: Map<String, String>)

object OnlinePack {
    const val FILE = "online.yaml"
    const val HTTP = "http-audio"
    const val AZURE = "azure-speech"
    const val AISPEECH = "http_aispeech"
    const val BAIDU = "bdotts"
    const val MIMO = "mimo-tts"
    const val HUOSHAN = "huoshan"
    private val ALLOWED_PLACEHOLDERS = setOf("text", "providerVoiceId", "rate", "pitch", "volume")

    val baidu = OnlineConnection("https://tsn.baidu.com", "baidu-token", "/text2audio")
    val aispeech = OnlineConnection("https://dds.dui.ai", "none", "/runtime/v1/synthesize", "GET",
        mapOf("text" to "{text}", "voiceId" to "{providerVoiceId}", "speed" to "{rate}",
            "volume" to 100, "audioType" to "mp3", "mp3Quality" to "high", "sampleRate" to 16000),
        "mp3", inverseRate = true)
    val huoshan = OnlineConnection("https://translate.volcengine.com", "none", "/crx/tts/v1/", "POST", format = "wav")

    fun azure(region: String = "eastasia"): OnlineConnection {
        require(region.matches(Regex("[a-z][a-z0-9]{1,31}"))) { "Azure 区域无效" }
        return OnlineConnection(
            "https://$region.tts.speech.microsoft.com",
            "azure-key",
            "/cognitiveservices/v1",
            catalog = SpeakerCatalogSpec("/cognitiveservices/voices/list", "",
                mapOf("id" to "ShortName", "name" to "LocalName", "locale" to "Locale", "styles" to "StyleList")),
        )
    }

    fun parse(text: String): VoicePack {
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 0
            nestingDepthLimit = 16
        }
        val root = try { Yaml(SafeConstructor(options)).load<Any?>(text).obj() }
        catch (e: org.yaml.snakeyaml.error.YAMLException) { throw IllegalArgumentException("online.yaml 语法或类型无效") }
        root.only("schemaVersion", "packId", "revision", "provider", "name", "voices", "connection")
        require(root["schemaVersion"] == 1) { "需要 schemaVersion 1" }
        val id = root.str("packId")
        require(VoicePack.isValidId(id) && !id.matches(Regex("vp-[0-9a-f]{16}"))) { "packId 非法或与旧格式保留 ID 冲突" }
        val rev = root["revision"] as? Int
        require(rev != null && rev > 0) { "revision 必须是正整数" }
        val provider = root.str("provider")
        val connection = when (provider) {
            HTTP -> http(root["connection"].obj())
            AISPEECH -> aispeech.also { require("connection" !in root) { "思必驰使用内置服务地址" } }
            BAIDU -> baidu.also { require("connection" !in root) { "百度使用内置服务地址" } }
            HUOSHAN -> huoshan.also { require("connection" !in root) { "火山翻译使用内置服务地址" } }
            AZURE -> {
                val cfg = if ("connection" in root) root["connection"].obj() else emptyMap<String, Any>()
                cfg.only("region")
                val region = if ("region" in cfg) cfg.str("region") else "eastasia"
                azure(region)
            }
            "edgetts" -> null.also { require("connection" !in root) { "Edge 使用应用配置" } }
            else -> throw IllegalArgumentException("未接入的在线提供商")
        }
        val names = HashSet<String>()
        val entries = root["voices"] as? List<*> ?: error("需要 voices 列表")
        require(entries.size in 1..5000) { "需要 1 至 5000 个音色" }
        val voices = entries.map { row ->
            val v = row.obj()
            v.only("code", "providerVoiceId", "name", "locale", "defaults", "styles")
            val code = v.str("code")
            require(VoicePack.isValidId(code) && names.add(code)) { "音色 code 非法或重复" }
            val remote = v.str("providerVoiceId")
            if (provider == BAIDU) require(remote.matches(Regex("0|[1-9][0-9]{0,8}"))) { "百度音色需要数字 per" }
            val locale = v.str("locale")
            try { Locale.Builder().setLanguageTag(locale) }
            catch (_: Exception) { throw IllegalArgumentException("音色语言标签无效：$locale") }
            val defaults = if ("defaults" in v) v["defaults"].obj() else emptyMap<String, Any>()
            defaults.only("rate", "pitch", "volume", "style")
            val styles = if ("styles" in v) {
                require(provider == AZURE) { "此服务未实现风格参数" }
                checkedStyles(v["styles"] as? List<*> ?: error("styles 需要列表"))
            } else emptyList()
            val style = if ("style" in defaults) defaults.str("style").also { require(it in styles) { "风格需要出现在音色能力列表" } } else null
            fun multiplier(key: String, range: ClosedFloatingPointRange<Float>): Float {
                if (key !in defaults) return 1f
                val value = (defaults[key] as? Number)?.toFloat()
                require(value != null && value in range) { "$key 超出范围" }
                return value
            }
            PackVoice(id = "$provider:$code", name = v.str("name"), locale = locale, engineCode = provider,
                code = code, param = remote, isOnline = true,
                speed = multiplier("rate", 0.25f..4f), pitch = multiplier("pitch", 0.25f..2f),
                volume = multiplier("volume", 0f..1f), styles = styles, style = style)
        }
        return VoicePack(id = id, name = if ("name" in root) root.str("name") else id,
            version = rev.toString(), format = VoicePackFormat.ONLINE_YAML, voices = voices,
            engines = listOf(PackEngine(provider, provider, supported = true)), connection = connection)
    }

    internal fun checkedStyles(items: List<*>): List<String> {
        require(items.size <= 128) { "风格过多" }
        return items.map {
            require(it is String && it.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "风格标识无效" }
            it
        }.distinct()
    }

    internal fun isAllowedOrigin(url: HttpUrl): Boolean =
        url.isHttps || (url.scheme == "http" && isLocalOrLanHost(url.host))

    internal fun isLocalOrLanHost(host: String): Boolean {
        val normalized = host.lowercase(Locale.ROOT)
        if (normalized == "localhost" || normalized == "::1") return true
        if (normalized.endsWith(".local") && normalized.length > ".local".length &&
            !normalized.startsWith(".") && ".." !in normalized) return true
        val parts = normalized.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return when (octets[0]) {
            127, 10 -> true
            172 -> octets[1] in 16..31
            192 -> octets[1] == 168
            else -> false
        }
    }

    internal fun extractPlaceholders(template: String): Set<String> {
        val found = LinkedHashSet<String>()
        var index = 0
        while (index < template.length) {
            when (template[index]) {
                '}' -> throw IllegalArgumentException("占位符语法无效")
                '{' -> {
                    val end = template.indexOf('}', index + 1)
                    require(end > index + 1) { "占位符语法无效" }
                    val token = template.substring(index + 1, end)
                    require('{' !in token && token in ALLOWED_PLACEHOLDERS) { "未知占位符" }
                    found += token
                    index = end + 1
                }
                else -> index++
            }
        }
        return found
    }

    private fun http(cfg: Map<*, *>): OnlineConnection {
        cfg.only("origin", "auth", "synthesis", "catalog", "device")
        val origin = try { cfg.str("origin").toHttpUrl() }
        catch (_: IllegalArgumentException) { throw IllegalArgumentException("origin 不是合法的 URL") }
        require(isAllowedOrigin(origin) && origin.username.isEmpty() && origin.password.isEmpty() &&
            origin.encodedPath == "/" && origin.query == null && origin.fragment == null) { "需要 HTTPS 服务来源，或本机/局域网 HTTP 来源" }
        val auth = cfg.str("auth")
        require(auth in setOf("none", "bearer", "device-code")) { "不支持的认证方式" }
        require(("device" in cfg) == (auth == "device-code")) { "device-code 需要专用授权配置" }
        val device = cfg["device"]?.obj()?.let {
            it.only("devicePath", "tokenPath", "clientId", "scope")
            DeviceAuthSpec(path(it.str("devicePath")), path(it.str("tokenPath")), it.str("clientId"), it.str("scope"))
        }
        val synth = cfg["synthesis"].obj()
        synth.only("path", "method", "query", "json", "form", "response")
        val method = synth.str("method")
        require(method == "GET" || method == "POST") { "需要 GET 或 POST" }
        val presentKeys = listOf("query", "json", "form").filter { it in synth }
        require(presentKeys.size == 1) { "请求参数节点必须且只能包含 query、json 或 form 之一" }
        val fieldKey = presentKeys.single()
        require((method == "GET" && fieldKey == "query") || (method == "POST" && (fieldKey == "json" || fieldKey == "form"))) {
            "请求方法与字段不匹配"
        }
        val bodyEncoding = if (fieldKey == "form") "form" else "json"
        val usedPlaceholders = HashSet<String>()
        val fields = synth[fieldKey].obj().map { (k, v) ->
            require(k is String && k.matches(Regex("[A-Za-z0-9_.-]{1,96}"))) { "无效的请求字段名" }
            require(!k.matches(Regex("authorization|cookie|password|secret|client_secret|api[-_]?key|access[-_]?token|refresh[-_]?token|subscription[-_]?key", RegexOption.IGNORE_CASE))) {
                "凭据不能放在请求字段中"
            }
            require(v is String || v is Boolean || (v is Number && v.toDouble().isFinite())) { "请求参数仅支持字符串、数字或布尔值" }
            if (v is String) usedPlaceholders += extractPlaceholders(v)
            k to v
        }.toMap()
        require("text" in usedPlaceholders && "providerVoiceId" in usedPlaceholders) { "缺少正文或音色占位符" }
        val response = synth["response"].obj()
        response.only("format")
        val format = response.str("format")
        require(format in setOf("wav", "mp3")) { "需要 WAV 或 MP3" }
        val catalog = cfg["catalog"]?.obj()?.let { cat ->
            cat.only("path", "items", "fields")
            val mapping = cat["fields"].obj()
            mapping.only("id", "name", "locale")
            SpeakerCatalogSpec(path(cat.str("path")), cat["items"] as? String ?: "",
                listOf("id", "name", "locale").associateWith { mapping.str(it) })
        }
        return OnlineConnection(origin.toString().removeSuffix("/"), auth, path(synth.str("path")), method,
            fields, format, catalog, device, bodyEncoding = bodyEncoding)
    }

    private fun path(value: String): String {
        require(value.matches(Regex("/[a-zA-Z0-9_./~-]*")) && "//" !in value &&
            value.split('/').none { it == "." || it == ".." }) { "需要同来源绝对路径" }
        return value
    }
    private fun Any?.obj(): Map<*, *> = this as? Map<*, *> ?: throw IllegalArgumentException("配置节点必须是键值对对象")
    private fun Map<*, *>.str(key: String): String = (this[key] as? String)?.takeIf {
        it.isNotBlank() && it.length <= 512 && it.none { ch -> ch.isISOControl() }
    } ?: throw IllegalArgumentException("字段 $key 需要非空字符串")
    private fun Map<*, *>.only(vararg keys: String) {
        require(this.keys.all { it in keys }) { "在线清单包含未知字段" }
    }
}
