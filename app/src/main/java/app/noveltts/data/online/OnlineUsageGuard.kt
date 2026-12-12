package app.noveltts.data.online

import android.content.Context
import app.noveltts.data.AtomicFiles
import app.noveltts.data.JsonInput
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.data.voicepack.PackInput
import app.noveltts.domain.sha256Hex
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.online.OnlineRequests
import app.noveltts.engine.online.onlineClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ServiceBalance(
    val currency: String,
    val totalAvailable: Double,
    val cashBalance: String,
    val giftBalance: String,
    val frozenBalance: String,
    val isAvailable: Boolean,
    val checkedAtMillis: Long,
) {
    fun summary(): String {
        val available = String.format(Locale.US, "%.2f", totalAvailable)
        val unit = currency.ifBlank { "CNY" }
        val details = buildList {
            if (cashBalance.isNotBlank()) add("现金 $cashBalance")
            if (giftBalance.isNotBlank()) add("赠金 $giftBalance")
            if (frozenBalance.isNotBlank() && frozenBalance != "0.00" && frozenBalance != "0") add("冻结 $frozenBalance")
        }.joinToString(" · ")
        return if (details.isEmpty()) "可用余额 $available $unit" else "可用余额 $available $unit（$details）"
    }
}

data class ServiceDailyUsage(
    val date: String = LocalDate.now().toString(),
    val chars: Long = 0L,
    val tokens: Long = 0L,
    val requests: Int = 0,
)

internal object MimoBalanceClient {
    const val BALANCE_PATH = "/v1/platform/balance"

    fun isOfficialBalanceEndpoint(provider: String, connection: OnlineConnection?): Boolean {
        val origin = connection?.origin?.toHttpUrlOrNull() ?: return false
        return provider == OnlinePack.MIMO &&
            connection.auth == "mimo-key" &&
            origin.isHttps &&
            origin.port == 443 &&
            origin.host == "api.xiaomimimo.com"
    }

    fun fetch(
        connection: OnlineConnection,
        key: String,
        timeoutSec: Int = 15,
        client: OkHttpClient = onlineClient,
        nowMillis: Long = System.currentTimeMillis(),
    ): ServiceBalance {
        val request = OnlineRequests.authorized(connection.origin + BALANCE_PATH, connection, key).get().build()
        val callClient = client.newBuilder()
            .readTimeout(timeoutSec.coerceIn(5, 60).toLong(), TimeUnit.SECONDS)
            .build()
        val call = callClient.newCall(request)
        call.timeout().timeout(timeoutSec.coerceIn(5, 60).toLong(), TimeUnit.SECONDS)
        call.execute().use { response ->
            if (response.code == 404 || response.code == 405 || response.code == 501) {
                throw IllegalStateException("该服务未提供余额查询接口，请通过单 Key 每日使用上限控制消耗")
            }
            if (response.code == 401 || response.code == 403) {
                throw IllegalStateException("当前 Key 无权查询余额或已失效（普通 API Key 才支持查询余额）")
            }
            check(response.isSuccessful) { "余额查询失败（HTTP ${response.code}）" }
            val body = requireNotNull(response.body) { "余额响应为空" }
            val text = PackInput.readBytes(body.byteStream(), 256L * 1024L).toString(Charsets.UTF_8)
            return parse(text, nowMillis)
        }
    }

    fun parse(text: String, nowMillis: Long = System.currentTimeMillis()): ServiceBalance {
        JsonInput.checkDepth(text)
        val root = JSONObject(text)
        if (root.has("error")) throw IllegalStateException("余额接口返回错误，请检查普通 API Key 权限")
        val isAvailable = root.optBoolean("is_available", false)
        val infos = root.optJSONArray("balance_infos")
        require(infos != null && infos.length() > 0) { "余额响应缺少 balance_infos 字段" }
        val info = infos.getJSONObject(0)
        val currency = info.optString("currency", "CNY")
        val cash = info.optString("cash_balance", "")
        val gift = info.optString("gift_balance", "")
        val frozen = info.optString("frozen_balance", "")
        val totalText = info.optString("total_available", "").trim()
        val total = totalText.toDoubleOrNull()
            ?: ((cash.toDoubleOrNull() ?: 0.0) + (gift.toDoubleOrNull() ?: 0.0))
        require(total.isFinite()) { "余额数值无效" }
        return ServiceBalance(
            currency = currency,
            totalAvailable = total,
            cashBalance = cash,
            giftBalance = gift,
            frozenBalance = frozen,
            isAvailable = isAvailable,
            checkedAtMillis = nowMillis,
        )
    }
}

internal class OnlineUsageStore(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))

    private val file get() = File(directory, FILE)

    fun today(serviceId: String, todayDate: String = LocalDate.now().toString()): ServiceDailyUsage = synchronized(LOCK) {
        val all = loadAll()
        val existing = all[serviceId]
        if (existing != null && existing.date == todayDate) existing else ServiceDailyUsage(date = todayDate)
    }

    fun allToday(todayDate: String = LocalDate.now().toString()): Map<String, ServiceDailyUsage> = synchronized(LOCK) {
        loadAll().filterValues { it.date == todayDate }
    }

    fun record(serviceId: String, chars: Int, tokens: Long, todayDate: String = LocalDate.now().toString()): ServiceDailyUsage = synchronized(LOCK) {
        val currentMap = loadAll().filterValues { it.date == todayDate }.toMutableMap()
        val prev = currentMap[serviceId] ?: ServiceDailyUsage(date = todayDate)
        val next = ServiceDailyUsage(
            date = todayDate,
            chars = prev.chars + chars.coerceAtLeast(0),
            tokens = prev.tokens + tokens.coerceAtLeast(0L),
            requests = prev.requests + 1,
        )
        currentMap[serviceId] = next
        writeAll(currentMap)
        next
    }

    fun resetToday(serviceId: String, todayDate: String = LocalDate.now().toString()) = synchronized(LOCK) {
        val currentMap = loadAll().filterValues { it.date == todayDate }.toMutableMap()
        currentMap.remove(serviceId)
        writeAll(currentMap)
    }

    private fun loadAll(): Map<String, ServiceDailyUsage> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            val text = file.inputStream().use { PackInput.readBytes(it, MAX_BYTES).toString(Charsets.UTF_8) }
            JsonInput.checkDepth(text, 5)
            val root = JSONObject(text)
            val entries = root.optJSONObject("services") ?: return@runCatching emptyMap()
            entries.keys().asSequence().associateWith { id ->
                val obj = entries.getJSONObject(id)
                ServiceDailyUsage(
                    date = obj.optString("date", ""),
                    chars = obj.optLong("chars", 0L).coerceAtLeast(0L),
                    tokens = obj.optLong("tokens", 0L).coerceAtLeast(0L),
                    requests = obj.optInt("requests", 0).coerceAtLeast(0),
                )
            }
        }.onFailure {
            DiagnosticsLog.warn(Category.STORAGE, "在线用量统计读取失败", it.javaClass.simpleName)
        }.getOrDefault(emptyMap())
    }

    private fun writeAll(values: Map<String, ServiceDailyUsage>) {
        val services = JSONObject()
        values.forEach { (id, usage) ->
            services.put(
                id,
                JSONObject()
                    .put("date", usage.date)
                    .put("chars", usage.chars)
                    .put("tokens", usage.tokens)
                    .put("requests", usage.requests),
            )
        }
        val bytes = JSONObject().put("schema", 1).put("services", services).toString().toByteArray(Charsets.UTF_8)
        AtomicFiles.writeBytes(file, bytes)
    }

    companion object {
        const val FILE = "online-usage.json"
        private const val MAX_BYTES = 256L * 1024L
        private val LOCK = Any()
    }
}

internal object OnlineBudgetGuard {
    private const val BALANCE_REFRESH_INTERVAL_MS = 3L * 60L * 1000L
    private const val BALANCE_FAILURE_BACKOFF_MS = 30L * 1000L
    private const val BALANCE_REFRESH_REQUESTS = 10

    private data class CachedEntry(val balance: ServiceBalance, val keyStamp: String?)

    private val cachedBalances = ConcurrentHashMap<String, CachedEntry>()
    private val requestsSinceBalanceCheck = ConcurrentHashMap<String, AtomicInteger>()
    private val lastFailureMillis = ConcurrentHashMap<String, Long>()

    fun cachedBalance(serviceId: String): ServiceBalance? = cachedBalances[serviceId]?.balance

    fun updateBalance(serviceId: String, balance: ServiceBalance, keyStamp: String? = null) {
        cachedBalances[serviceId] = CachedEntry(balance, keyStamp)
        requestsSinceBalanceCheck.computeIfAbsent(serviceId) { AtomicInteger(0) }.set(0)
        lastFailureMillis.remove(serviceId)
    }

    fun invalidate(serviceId: String) {
        cachedBalances.remove(serviceId)
        requestsSinceBalanceCheck.remove(serviceId)
        lastFailureMillis.remove(serviceId)
    }

    private fun keyStamp(key: String?): String? =
        key?.takeIf { it.isNotBlank() }?.sha256Hex()?.take(16)

    /**
     * Returns null when allowed, or a user-facing stop message when any limit is reached.
     */
    fun checkBeforeSynthesis(
        service: OnlineService,
        usage: ServiceDailyUsage,
        key: String?,
        client: OkHttpClient = onlineClient,
        nowMillis: Long = System.currentTimeMillis(),
        balanceFetcher: (OnlineConnection, String) -> ServiceBalance = { conn, secret ->
            MimoBalanceClient.fetch(conn, secret, client = client, nowMillis = nowMillis)
        },
    ): String? {
        if (service.dailyCharLimit > 0 && usage.chars >= service.dailyCharLimit) {
            return "「${service.name}」已达到今日单 Key 字符上限（${usage.chars} / ${service.dailyCharLimit} 字），已自动停止朗读；可在声音 → 在线服务中调整上限。"
        }
        if (service.dailyTokenLimit > 0 && usage.tokens >= service.dailyTokenLimit) {
            return "「${service.name}」已达到今日单 Key Token 上限（${usage.tokens} / ${service.dailyTokenLimit}），已自动停止朗读；可在声音 → 在线服务中调整上限。"
        }
        val minBalance = service.minBalance?.takeIf { it > 0.0 } ?: return null
        val connection = service.connection()
        val stamp = keyStamp(key)
        val entry = cachedBalances[service.id]
        // Rotating an API key immediately invalidates any cached balance from the previous key.
        val keyChanged = entry != null && entry.keyStamp != null && stamp != null && entry.keyStamp != stamp
        val cached = if (keyChanged) {
            invalidate(service.id)
            null
        } else entry?.balance
        val counter = requestsSinceBalanceCheck.computeIfAbsent(service.id) { AtomicInteger(0) }
        val lastFail = lastFailureMillis[service.id]
        val inBackoff = !keyChanged && lastFail != null && nowMillis >= lastFail && (nowMillis - lastFail) < BALANCE_FAILURE_BACKOFF_MS
        val needsRefresh = cached == null ||
            nowMillis < cached.checkedAtMillis ||
            (nowMillis - cached.checkedAtMillis) >= BALANCE_REFRESH_INTERVAL_MS ||
            counter.get() >= BALANCE_REFRESH_REQUESTS

        val effective = if (needsRefresh && !inBackoff && !key.isNullOrBlank() && MimoBalanceClient.isOfficialBalanceEndpoint(service.provider, connection)) {
            runCatching { balanceFetcher(connection, key) }
                .onSuccess { updateBalance(service.id, it, stamp) }
                .onFailure {
                    lastFailureMillis[service.id] = nowMillis
                    counter.set(0)
                }
                .getOrElse { cached }
        } else {
            cached
        }
        if (effective != null) {
            counter.incrementAndGet()
            if (!effective.isAvailable || effective.totalAvailable <= minBalance) {
                val currentText = String.format(Locale.US, "%.2f", effective.totalAvailable)
                val limitText = String.format(Locale.US, "%.2f", minBalance)
                return "「${service.name}」账号可用余额（$currentText ${effective.currency}）已低于保底阈值（$limitText），已自动停止朗读。"
            }
        }
        return null
    }
}
