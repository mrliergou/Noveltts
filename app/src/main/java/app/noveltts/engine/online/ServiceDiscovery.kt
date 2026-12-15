package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.data.online.MimoDefaults
import app.noveltts.data.online.ModelTier
import app.noveltts.data.online.OnlineModelAdvisor
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.ServiceVoice
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.data.voicepack.PackInput
import app.noveltts.data.voicepack.SpeakerCatalogSpec
import app.noveltts.domain.sha256Hex
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DiscoveredModel(
    val id: String,
    val tier: ModelTier,
    val note: String,
)

internal data class ServiceDiscoveryResult(
    val voices: List<ServiceVoice>,
    val message: String,
    val models: List<DiscoveredModel> = emptyList(),
)

internal data class ConnectionTestResult(
    val models: List<DiscoveredModel>,
    val modelFound: Boolean,
    val voices: List<ServiceVoice>,
    val message: String,
)

internal object ServiceDiscovery {
    /**
     * Read-only GET /models query that works even when the draft model is blank or mistyped.
     * Never requests voice catalogs or invokes speech synthesis; all models remain selectable.
     */
    suspend fun fetchModels(
        endpoint: String,
        key: String,
        timeoutSec: Int = 30,
        client: OkHttpClient = onlineClient,
        provider: String = OnlinePack.MIMO,
    ): List<DiscoveredModel> {
        val normalized = MimoDefaults.endpoint(endpoint)
        val url = normalized.toHttpUrl()
        val origin = url.newBuilder().encodedPath("/").build().toString().removeSuffix("/")
        val connection = OnlineConnection(origin, "mimo-key", url.encodedPath, timeoutSec = timeoutSec.coerceIn(10, 300))
        return fetchModels(connection, normalized, key, timeoutSec.coerceIn(10, 300), client, provider)
    }

    private suspend fun fetchModels(
        connection: OnlineConnection,
        normalizedEndpoint: String,
        key: String,
        timeoutSec: Int,
        client: OkHttpClient,
        provider: String,
    ): List<DiscoveredModel> {
        val modelsPath = connection.path.removeSuffix("/chat/completions") + "/models"
        val request = OnlineRequests.authorized(connection.origin + modelsPath, connection, key).build()
        val text = get(request, client, timeoutSec)
        JsonInput.checkDepth(text)
        val rows = JSONObject(text).getJSONArray("data")
        require(rows.length() <= 5000) { "模型目录过大" }
        val seen = LinkedHashSet<String>()
        val result = ArrayList<DiscoveredModel>(rows.length().coerceAtMost(256))
        for (i in 0 until rows.length()) {
            val id = rows.getJSONObject(i).optString("id").trim()
            if (id.isNotEmpty() && seen.add(id)) {
                val advice = OnlineModelAdvisor.advise(id, provider, normalizedEndpoint)
                result += DiscoveredModel(id = id, tier = advice.tier, note = advice.note)
            }
        }
        return result.sortedWith(
            compareBy<DiscoveredModel> {
                when (it.tier) {
                    ModelTier.RECOMMENDED -> 0
                    ModelTier.NEUTRAL -> 1
                    ModelTier.CAUTION -> 2
                }
            }.thenByDescending { it.id == MimoDefaults.MODEL }.thenBy { it.id },
        )
    }

    /** Dry-run draft check: verifies endpoint, model presence, and optional voice catalog without saving or synthesizing. */
    suspend fun testConnection(
        service: OnlineService,
        key: String,
        client: OkHttpClient = onlineClient,
    ): ConnectionTestResult {
        val checked = service.validate()
        val connection = checked.connection()
        val models = fetchModels(connection, checked.endpoint, key, checked.timeoutSec, client, checked.provider)
        val found = models.any { it.id == checked.model }
        require(found) {
            "连接已通，但服务模型列表中未找到「${checked.model}」；请点击「获取模型列表」选择或核对模型 ID"
        }
        val voices = fetchCatalogVoices(checked, connection, key, client)
        val catalogNote = if (checked.catalogPath.isEmpty()) {
            "已匹配内置目录（${voices.size} 个音色）"
        } else {
            "已读取 ${voices.size} 个音色（保存后合并）"
        }
        val advice = OnlineModelAdvisor.advise(checked.model, checked.provider, checked.endpoint)
        val warn = if (advice.tier != ModelTier.RECOMMENDED) "；建议保存后试听确认语音输出" else ""
        return ConnectionTestResult(
            models = models,
            modelFound = true,
            voices = voices,
            message = "连接与目录检查通过（未发起语音合成）：共发现 ${models.size} 个模型，$catalogNote$warn。",
        )
    }

    suspend fun fetch(service: OnlineService, key: String, client: OkHttpClient = onlineClient): ServiceDiscoveryResult {
        val checked = service.validate()
        val connection = checked.connection()
        val models = fetchModels(connection, checked.endpoint, key, checked.timeoutSec, client, checked.provider)
        require(models.any { it.id == checked.model }) {
            "服务模型列表中没有 ${checked.model}，请核对 URL、模型和账号"
        }
        val voices = fetchCatalogVoices(checked, connection, key, client)
        val msg = if (checked.catalogPath.isEmpty()) {
            "连接成功；已载入 MiMo 官方内置目录（${voices.size} 个音色）。各音色仍需试听确认。"
        } else {
            "连接成功；已从服务获取 ${voices.size} 个音色，已有预设和参数已保留。"
        }
        return ServiceDiscoveryResult(voices, msg, models)
    }

    private suspend fun fetchCatalogVoices(
        checked: OnlineService,
        connection: OnlineConnection,
        key: String,
        client: OkHttpClient,
    ): List<ServiceVoice> {
        if (checked.catalogPath.isEmpty()) return MimoDefaults.voices
        val catalog = get(
            OnlineRequests.authorized(connection.origin + checked.catalogPath, connection, key).build(),
            client,
            checked.timeoutSec,
        )
        val voices = SpeakerDirectory.parse(
            catalog,
            SpeakerCatalogSpec(checked.catalogPath, "voices", mapOf("id" to "id", "name" to "name", "locale" to "locale")),
        )
        require(voices.isNotEmpty() && voices.size <= 128) { "目录需要 1–128 个音色" }
        return voices.map { s ->
            val known = MimoDefaults.voices.firstOrNull { it.remoteId == s.id }
            known?.copy(name = s.name, locale = s.locale) ?: ServiceVoice("v-" + s.id.sha256Hex(12), s.id, s.name, s.locale)
        }
    }

    private suspend fun get(request: Request, client: OkHttpClient, timeoutSec: Int): String = suspendCancellableCoroutine { cont ->
        val call = client.newBuilder().readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS).build().newCall(request)
        call.timeout().timeout(timeoutSec.toLong(), TimeUnit.SECONDS)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(IOException("服务连接失败，请检查地址和网络"))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        check(it.isSuccessful) { httpStatus(it.code) }
                        val body = requireNotNull(it.body) { "目录响应为空" }
                        PackInput.readBytes(body.byteStream(), PackInput.MAX_CATALOG_BYTES).toString(Charsets.UTF_8)
                    }
                }
                if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
            }
        })
    }
}
