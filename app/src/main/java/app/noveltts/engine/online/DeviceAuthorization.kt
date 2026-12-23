package app.noveltts.engine.online

import app.noveltts.data.JsonInput
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.data.voicepack.PackInput
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** RFC 8628 native public client; the issuer supplies the two same-origin endpoints. */
internal class DeviceAuthorization(private val client: OkHttpClient = onlineClient) {
    class Challenge(val deviceCode: String, val userCode: String, val verificationUri: String,
        val expiresAtNanos: Long, val intervalSeconds: Long)
    class OAuthError(val reason: String) : IOException("授权服务返回 " + when (reason) {
        "access_denied" -> "用户拒绝授权"
        "expired_token" -> "设备码已过期"
        "invalid_grant" -> "授权已撤销，请重新登录"
        else -> "授权未完成"
    })

    fun begin(c: OnlineConnection): Challenge {
        val spec = requireNotNull(c.device)
        val result = form(c.origin + spec.devicePath, mapOf("client_id" to spec.clientId, "scope" to spec.scope))
        val uri = result.getString("verification_uri").toHttpUrl()
        val origin = c.origin.toHttpUrl()
        require(OnlinePack.isAllowedOrigin(uri) && uri.scheme == origin.scheme &&
            uri.username.isEmpty() && uri.password.isEmpty() &&
            uri.host == origin.host && uri.port == origin.port) { "验证页面必须属于已配置服务" }
        val ttl = result.getLong("expires_in")
        require(ttl in 1..86400)
        return Challenge(result.getString("device_code"), result.getString("user_code"), uri.toString(),
            System.nanoTime() + TimeUnit.SECONDS.toNanos(ttl), result.optLong("interval", 5).coerceIn(1, 300))
    }

    fun poll(c: OnlineConnection, challenge: Challenge): String {
        val spec = requireNotNull(c.device)
        val result = form(c.origin + spec.tokenPath, mapOf("client_id" to spec.clientId, "device_code" to challenge.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
        return tokenRecord(result, null)
    }

    fun refresh(c: OnlineConnection, previous: JSONObject): String {
        val spec = requireNotNull(c.device)
        val result = form(c.origin + spec.tokenPath, mapOf("client_id" to spec.clientId,
            "grant_type" to "refresh_token", "refresh_token" to previous.getString("refresh")))
        return tokenRecord(result, previous)
    }

    private fun tokenRecord(result: JSONObject, previous: JSONObject?): String {
        require(result.getString("token_type").equals("bearer", true)) { "只支持 Bearer 令牌" }
        val token = result.getString("access_token")
        require(token.length in 1..8192 && token.all { it.code in 33..126 }) { "无效令牌" }
        val life = if (result.has("expires_in")) result.getLong("expires_in").also { require(it in 1..31536000) } else null
        return JSONObject().apply {
            put("session", previous?.getString("session") ?: UUID.randomUUID().toString())
            put("access", token)
            put("expires", life?.let { System.currentTimeMillis() + it * 1000 } ?: Long.MAX_VALUE)
            put("refresh", result.optString("refresh_token").ifBlank { previous?.optString("refresh").orEmpty() })
        }.toString()
    }

    private fun form(url: String, values: Map<String, String>): JSONObject {
        val body = FormBody.Builder().apply { values.forEach { (k, v) -> add(k, v) } }.build()
        val call = client.newCall(Request.Builder().url(url).post(body).build())
        call.timeout().timeout(10, TimeUnit.SECONDS)
        return call.execute().use { response ->
            val stream = response.body?.byteStream() ?: throw IOException("授权服务无响应")
            val text = PackInput.readBytes(stream, 65536).toString(Charsets.UTF_8)
            val data = runCatching { JsonInput.parseObject(text) }.getOrElse { throw IOException("授权响应格式无效") }
            if (!response.isSuccessful || data.has("error")) throw OAuthError(data.optString("error"))
            data
        }
    }
}
