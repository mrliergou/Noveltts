package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.data.online.MimoDefaults
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.ServiceVoice
import app.noveltts.data.voicepack.PackInput
import app.noveltts.data.voicepack.SpeakerCatalogSpec
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class ServiceDiscoveryResult(val voices: List<ServiceVoice>, val message: String)

internal object ServiceDiscovery {
    suspend fun fetch(service: OnlineService, key: String, client: OkHttpClient = onlineClient): ServiceDiscoveryResult {
        val checked = service.validate()
        val connection = checked.connection()
        val modelsPath = connection.path.removeSuffix("/chat/completions") + "/models"
        val request = OnlineRequests.authorized(connection.origin + modelsPath, connection, key).build()
        val text = get(request, client, checked.timeoutSec)
        JsonInput.checkDepth(text)
        val rows = JSONObject(text).getJSONArray("data")
        require(rows.length() <= 5000) { "模型目录过大" }
        require((0 until rows.length()).any { rows.getJSONObject(it).optString("id") == checked.model }) {
            "服务模型列表中没有 ${checked.model}，请核对 URL、模型和账号"
        }
        if (checked.catalogPath.isEmpty()) return ServiceDiscoveryResult(MimoDefaults.voices,
            "连接成功；已载入 MiMo 官方内置目录（${MimoDefaults.voices.size} 个音色）。各音色仍需试听确认。")
        val catalog = get(OnlineRequests.authorized(connection.origin + checked.catalogPath, connection, key).build(), client, checked.timeoutSec)
        val voices = SpeakerDirectory.parse(catalog, SpeakerCatalogSpec(checked.catalogPath, "voices",
            mapOf("id" to "id", "name" to "name", "locale" to "locale")))
        require(voices.isNotEmpty() && voices.size <= 128) { "目录需要 1–128 个音色" }
        return ServiceDiscoveryResult(voices.map { s ->
            val known = MimoDefaults.voices.firstOrNull { it.remoteId == s.id }
            known?.copy(name = s.name, locale = s.locale) ?: ServiceVoice(
                "v-" + MessageDigest.getInstance("SHA-256").digest(s.id.toByteArray()).take(12).joinToString("") { "%02x".format(it) },
                s.id, s.name, s.locale)
        }, "连接成功；已从服务获取 ${voices.size} 个音色，已有预设和参数已保留。")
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
