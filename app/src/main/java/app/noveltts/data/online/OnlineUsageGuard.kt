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
import java.util.concurrent.atomic.AtomicLong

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
    val byKey: Map<String, ServiceDailyUsage> = emptyMap(),
) {
    fun forKey(keyId: String): ServiceDailyUsage = byKey[keyId] ?: ServiceDailyUsage(date = date)
}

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
                throw IllegalStateException("该服务未提供余额查询接口，请通过每日使用上限控制消耗")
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

    /**
     * Records one request's usage into the service total and, when [keyId] is supplied, into that key's counter.
     * Deleting, replacing, or disabling a key never erases the service-level daily total.
     */
    fun record(
        serviceId: String,
        chars: Int,
        tokens: Long,
        keyId: String? = null,
        todayDate: String = LocalDate.now().toString(),
    ): ServiceDailyUsage = synchronized(LOCK) {
        val currentMap = loadAll().filterValues { it.date == todayDate }.toMutableMap()
        val prev = currentMap[serviceId] ?: ServiceDailyUsage(date = todayDate)
        val safeChars = chars.coerceAtLeast(0).toLong()
        val safeTokens = tokens.coerceAtLeast(0L)
        val nextKeys = LinkedHashMap(prev.byKey)
        if (!keyId.isNullOrBlank()) {
            val prevKey = nextKeys[keyId]?.takeIf { it.date == todayDate } ?: ServiceDailyUsage(date = todayDate)
            nextKeys[keyId] = ServiceDailyUsage(
                date = todayDate,
                chars = prevKey.chars + safeChars,
                tokens = prevKey.tokens + safeTokens,
                requests = prevKey.requests + 1,
            )
        }
        val next = ServiceDailyUsage(
            date = todayDate,
            chars = prev.chars + safeChars,
            tokens = prev.tokens + safeTokens,
            requests = prev.requests + 1,
            byKey = nextKeys,
        )
        currentMap[serviceId] = next
        writeAll(currentMap)
        next
    }

    /** When [keyId] is null, clears the service total and all key counters; otherwise clears only that key's counter. */
    fun resetToday(serviceId: String, keyId: String? = null, todayDate: String = LocalDate.now().toString()) = synchronized(LOCK) {
        val currentMap = loadAll().filterValues { it.date == todayDate }.toMutableMap()
        if (keyId == null) {
            currentMap.remove(serviceId)
        } else {
            val existing = currentMap[serviceId] ?: return@synchronized
            currentMap[serviceId] = existing.copy(byKey = existing.byKey - keyId)
        }
        writeAll(currentMap)
    }

    private fun loadAll(): Map<String, ServiceDailyUsage> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            val text = file.inputStream().use { PackInput.readBytes(it, MAX_BYTES).toString(Charsets.UTF_8) }
            JsonInput.checkDepth(text, 7)
            val root = JSONObject(text)
            val entries = root.optJSONObject("services") ?: return@runCatching emptyMap()
            entries.keys().asSequence().associateWith { id ->
                val obj = entries.getJSONObject(id)
                val date = obj.optString("date", "")
                val keysObj = obj.optJSONObject("keys")
                val byKey = if (keysObj != null) {
                    keysObj.keys().asSequence().associateWith { keyId ->
                        val ko = keysObj.getJSONObject(keyId)
                        ServiceDailyUsage(
                            date = ko.optString("date", date),
                            chars = ko.optLong("chars", 0L).coerceAtLeast(0L),
                            tokens = ko.optLong("tokens", 0L).coerceAtLeast(0L),
                            requests = ko.optInt("requests", 0).coerceAtLeast(0),
                        )
                    }.filterValues { it.date == date }
                } else emptyMap()
                ServiceDailyUsage(
                    date = date,
                    chars = obj.optLong("chars", 0L).coerceAtLeast(0L),
                    tokens = obj.optLong("tokens", 0L).coerceAtLeast(0L),
                    requests = obj.optInt("requests", 0).coerceAtLeast(0),
                    byKey = byKey,
                )
            }
        }.onFailure {
            DiagnosticsLog.warn(Category.STORAGE, "在线用量统计读取失败", it.javaClass.simpleName)
        }.getOrDefault(emptyMap())
    }

    private fun writeAll(values: Map<String, ServiceDailyUsage>) {
        val services = JSONObject()
        values.forEach { (id, usage) ->
            val obj = JSONObject()
                .put("date", usage.date)
                .put("chars", usage.chars)
                .put("tokens", usage.tokens)
                .put("requests", usage.requests)
            if (usage.byKey.isNotEmpty()) {
                val keysObj = JSONObject()
                usage.byKey.forEach { (keyId, ku) ->
                    keysObj.put(
                        keyId,
                        JSONObject()
                            .put("date", ku.date)
                            .put("chars", ku.chars)
                            .put("tokens", ku.tokens)
                            .put("requests", ku.requests),
                    )
                }
                obj.put("keys", keysObj)
            }
            services.put(id, obj)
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

    // Keyed by "$serviceId:$keyId" (or "$serviceId" for legacy single-key callers).
    private val cachedBalances = ConcurrentHashMap<String, CachedEntry>()
    private val requestsSinceBalanceCheck = ConcurrentHashMap<String, AtomicInteger>()
    private val lastFailureMillis = ConcurrentHashMap<String, Long>()
    private val inFlightServiceChars = ConcurrentHashMap<String, AtomicLong>()
    private val inFlightKeyChars = ConcurrentHashMap<String, AtomicLong>()

    private fun bucketKey(serviceId: String, keyId: String?): String =
        if (keyId.isNullOrBlank() || keyId == ServiceKeySlot.DEFAULT_ID) serviceId else "$serviceId:$keyId"

    fun cachedBalance(serviceId: String, keyId: String? = null): ServiceBalance? =
        cachedBalances[bucketKey(serviceId, keyId)]?.balance

    fun updateBalance(serviceId: String, balance: ServiceBalance, keyStamp: String? = null, keyId: String? = null) {
        val bucket = bucketKey(serviceId, keyId)
        cachedBalances[bucket] = CachedEntry(balance, keyStamp)
        requestsSinceBalanceCheck.computeIfAbsent(bucket) { AtomicInteger(0) }.set(0)
        lastFailureMillis.remove(bucket)
    }

    fun invalidate(serviceId: String, keyId: String? = null) {
        if (keyId == null) {
            cachedBalances.keys.filter { it == serviceId || it.startsWith("$serviceId:") }.forEach {
                cachedBalances.remove(it)
                requestsSinceBalanceCheck.remove(it)
                lastFailureMillis.remove(it)
            }
        } else {
            val bucket = bucketKey(serviceId, keyId)
            cachedBalances.remove(bucket)
            requestsSinceBalanceCheck.remove(bucket)
            lastFailureMillis.remove(bucket)
        }
    }

    /** Lightweight in-memory in-flight char counter (zero disk I/O); pair with [endInFlight] in try/finally. */
    fun beginInFlight(serviceId: String, keyId: String?, chars: Int) {
        val safe = chars.coerceAtLeast(0).toLong()
        if (safe == 0L) return
        inFlightServiceChars.computeIfAbsent(serviceId) { AtomicLong(0L) }.addAndGet(safe)
        if (!keyId.isNullOrBlank()) {
            inFlightKeyChars.computeIfAbsent("$serviceId:$keyId") { AtomicLong(0L) }.addAndGet(safe)
        }
    }

    fun endInFlight(serviceId: String, keyId: String?, chars: Int) {
        val safe = chars.coerceAtLeast(0).toLong()
        if (safe == 0L) return
        inFlightServiceChars[serviceId]?.updateAndGet { (it - safe).coerceAtLeast(0L) }
        if (!keyId.isNullOrBlank()) {
            inFlightKeyChars["$serviceId:$keyId"]?.updateAndGet { (it - safe).coerceAtLeast(0L) }
        }
    }

    fun inFlightCharsForService(serviceId: String): Long = inFlightServiceChars[serviceId]?.get() ?: 0L
    fun inFlightCharsForKey(serviceId: String, keyId: String): Long = inFlightKeyChars["$serviceId:$keyId"]?.get() ?: 0L

    private fun keyStamp(key: String?): String? =
        key?.takeIf { it.isNotBlank() }?.sha256Hex()?.take(16)

    /** Checks service-level daily total caps (including in-flight characters). */
    fun checkServiceTotalCaps(service: OnlineService, usage: ServiceDailyUsage, pendingChars: Int = 0): String? {
        val projectedChars = usage.chars + inFlightCharsForService(service.id)
        if (service.dailyCharLimit > 0 && (projectedChars >= service.dailyCharLimit || (pendingChars > 0 && projectedChars + pendingChars > service.dailyCharLimit && usage.chars > 0))) {
            return "「${service.name}」已达到今日服务总字符上限（${usage.chars} / ${service.dailyCharLimit} 字），已自动停止朗读；可在声音 → 在线服务中调整上限。"
        }
        if (service.dailyTokenLimit > 0 && usage.tokens >= service.dailyTokenLimit) {
            return "「${service.name}」已达到今日服务总 Token 上限（${usage.tokens} / ${service.dailyTokenLimit}），已自动停止朗读；可在声音 → 在线服务中调整上限。"
        }
        return null
    }

    /**
     * Checks both service-level and per-Key daily limits plus key-isolated minimum balance threshold.
     * Returns null when allowed, or a user-facing stop message when any limit is reached.
     */
    fun checkBeforeSynthesis(
        service: OnlineService,
        usage: ServiceDailyUsage,
        key: String?,
        client: OkHttpClient = onlineClient,
        nowMillis: Long = System.currentTimeMillis(),
        keySlot: ServiceKeySlot? = null,
        pendingChars: Int = 0,
        balanceFetcher: (OnlineConnection, String) -> ServiceBalance = { conn, secret ->
            MimoBalanceClient.fetch(conn, secret, client = client, nowMillis = nowMillis)
        },
    ): String? {
        checkServiceTotalCaps(service, usage, pendingChars)?.let { return it }

        val slotId = keySlot?.id
        if (keySlot != null) {
            val keyUsage = usage.forKey(keySlot.id)
            val keyProjected = keyUsage.chars + inFlightCharsForKey(service.id, keySlot.id)
            if (keySlot.dailyCharLimit > 0 && (keyProjected >= keySlot.dailyCharLimit || (pendingChars > 0 && keyProjected + pendingChars > keySlot.dailyCharLimit && keyUsage.chars > 0))) {
                return "Key「${keySlot.label.ifBlank { keySlot.id }}」已达到今日字符上限（${keyUsage.chars} / ${keySlot.dailyCharLimit} 字）"
            }
            if (keySlot.dailyTokenLimit > 0 && keyUsage.tokens >= keySlot.dailyTokenLimit) {
                return "Key「${keySlot.label.ifBlank { keySlot.id }}」已达到今日 Token 上限（${keyUsage.tokens} / ${keySlot.dailyTokenLimit}）"
            }
        }

        val minBalance = (keySlot?.minBalance ?: service.minBalance)?.takeIf { it > 0.0 } ?: return null
        val connection = service.connection()
        val stamp = keyStamp(key)
        val bucket = bucketKey(service.id, slotId)
        val entry = cachedBalances[bucket]
        // Rotating an API key immediately invalidates any cached balance from the previous key.
        val keyChanged = entry != null && entry.keyStamp != null && stamp != null && entry.keyStamp != stamp
        val cached = if (keyChanged) {
            invalidate(service.id, slotId)
            null
        } else entry?.balance
        val counter = requestsSinceBalanceCheck.computeIfAbsent(bucket) { AtomicInteger(0) }
        val lastFail = lastFailureMillis[bucket]
        val inBackoff = !keyChanged && lastFail != null && nowMillis >= lastFail && (nowMillis - lastFail) < BALANCE_FAILURE_BACKOFF_MS
        val needsRefresh = cached == null ||
            nowMillis < cached.checkedAtMillis ||
            (nowMillis - cached.checkedAtMillis) >= BALANCE_REFRESH_INTERVAL_MS ||
            counter.get() >= BALANCE_REFRESH_REQUESTS

        val effective = if (needsRefresh && !inBackoff && !key.isNullOrBlank() && MimoBalanceClient.isOfficialBalanceEndpoint(service.provider, connection)) {
            runCatching { balanceFetcher(connection, key) }
                .onSuccess { updateBalance(service.id, it, stamp, slotId) }
                .onFailure {
                    lastFailureMillis[bucket] = nowMillis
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
