package app.noveltts.data.online

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal sealed interface KeySelectionResult {
    data class Selected(
        val slot: ServiceKeySlot,
        val secret: String,
        val stamp: String,
    ) : KeySelectionResult

    data class Blocked(val reason: String, val code: Int) : KeySelectionResult
}

internal enum class KeyHealthKind {
    HEALTHY,
    DISABLED,
    MISSING,
    COOLDOWN,
    AUTH_FAILED,
    QUOTA_EXHAUSTED,
}

internal data class KeyRuntimeStatus(
    val kind: KeyHealthKind,
    val label: String,
    val cooldownRemainingSec: Long = 0L,
)

/**
 * Process-shared multi-Key scheduler for independent online services.
 * Supports ROUND_ROBIN (default), FAILOVER, and FIXED strategies with per-Key 429 cooldown
 * and isolated 401/402 failure states so one degraded key never freezes healthy sibling keys.
 */
internal class ServiceKeyScheduler {
    private data class KeyState(
        val cooldownUntilMillis: Long = 0L,
        val rateLimitStrikes: Int = 0,
        val authFailedStamp: String? = null,
        val quotaExhaustedStamp: String? = null,
    )

    private val cursors = ConcurrentHashMap<String, AtomicInteger>()
    private val keyStates = ConcurrentHashMap<String, KeyState>()
    private val locks = ConcurrentHashMap<String, Any>()

    private fun lockFor(serviceId: String): Any = locks.computeIfAbsent(serviceId) { Any() }
    private fun stateKey(serviceId: String, keyId: String): String = "$serviceId|$keyId"

    fun statusFor(
        serviceId: String,
        slot: ServiceKeySlot,
        currentStamp: String?,
        nowMillis: Long = System.currentTimeMillis(),
    ): KeyRuntimeStatus {
        if (!slot.enabled) return KeyRuntimeStatus(KeyHealthKind.DISABLED, "已停用")
        if (currentStamp == null) return KeyRuntimeStatus(KeyHealthKind.MISSING, "未填 Key")
        val state = keyStates[stateKey(serviceId, slot.id)] ?: return KeyRuntimeStatus(KeyHealthKind.HEALTHY, "正常")
        if (state.authFailedStamp != null && state.authFailedStamp == currentStamp) {
            return KeyRuntimeStatus(KeyHealthKind.AUTH_FAILED, "鉴权失效")
        }
        if (state.quotaExhaustedStamp != null && state.quotaExhaustedStamp == currentStamp) {
            return KeyRuntimeStatus(KeyHealthKind.QUOTA_EXHAUSTED, "额度不足")
        }
        if (state.cooldownUntilMillis > nowMillis) {
            val sec = ((state.cooldownUntilMillis - nowMillis) + 999L) / 1000L
            return KeyRuntimeStatus(KeyHealthKind.COOLDOWN, "冷却中（${sec}s）", sec)
        }
        return KeyRuntimeStatus(KeyHealthKind.HEALTHY, "正常")
    }

    /**
     * Atomically selects the next healthy key slot for a synthesis request and advances the
     * round-robin cursor without holding any configuration/network lock.
     */
    fun select(
        service: OnlineService,
        excludedKeyIds: Set<String> = emptySet(),
        stampReader: (String) -> String?,
        secretReader: (String) -> String?,
        budgetChecker: (ServiceKeySlot, String) -> String?,
        nowMillis: Long = System.currentTimeMillis(),
    ): KeySelectionResult {
        if (!service.enabled) {
            return KeySelectionResult.Blocked("在线服务已停用", app.noveltts.engine.api.SynthesisError.SERVICE_ACCESS)
        }
        val slots = service.effectiveKeySlots
        val ordered: List<Pair<Int, ServiceKeySlot>> = synchronized(lockFor(service.id)) {
            when (service.keyStrategy) {
                KeySelectionStrategy.FIXED -> {
                    val target = slots.firstOrNull { it.id == service.fixedKeyId } ?: slots.first()
                    listOf(slots.indexOf(target) to target)
                }
                KeySelectionStrategy.FAILOVER -> slots.mapIndexed { idx, s -> idx to s }
                KeySelectionStrategy.ROUND_ROBIN -> {
                    val cursor = cursors.computeIfAbsent(service.id) { AtomicInteger(0) }
                    val start = (cursor.get() and Int.MAX_VALUE) % slots.size
                    List(slots.size) { offset ->
                        val idx = (start + offset) % slots.size
                        idx to slots[idx]
                    }
                }
            }
        }

        var firstReason: String? = null
        var firstCode: Int = app.noveltts.engine.api.SynthesisError.SERVICE_ACCESS
        var minCooldownSec = Long.MAX_VALUE
        var enabledConfiguredCount = 0
        var cooldownCount = 0

        for ((index, slot) in ordered) {
            if (slot.id in excludedKeyIds) continue
            if (!slot.enabled) {
                if (firstReason == null) firstReason = "所选 Key 已停用"
                continue
            }
            val stamp = stampReader(slot.id)
            if (stamp == null) {
                if (firstReason == null) {
                    firstReason = "尚未配置可用的 API Key，请在服务设置中填写"
                    firstCode = 401
                }
                continue
            }
            enabledConfiguredCount++
            val status = statusFor(service.id, slot, stamp, nowMillis)
            when (status.kind) {
                KeyHealthKind.AUTH_FAILED -> {
                    if (firstReason == null) { firstReason = "Key「${slot.displayLabel(index)}」已失效，请更换"; firstCode = 401 }
                    continue
                }
                KeyHealthKind.QUOTA_EXHAUSTED -> {
                    if (firstReason == null) { firstReason = "Key「${slot.displayLabel(index)}」余额或额度不足"; firstCode = 402 }
                    continue
                }
                KeyHealthKind.COOLDOWN -> {
                    cooldownCount++
                    if (status.cooldownRemainingSec < minCooldownSec) minCooldownSec = status.cooldownRemainingSec
                    if (firstReason == null) { firstReason = "Key 触发限流，请等待 ${status.cooldownRemainingSec} 秒后重试"; firstCode = 429 }
                    continue
                }
                KeyHealthKind.DISABLED, KeyHealthKind.MISSING -> continue
                KeyHealthKind.HEALTHY -> Unit
            }
            val secret = secretReader(slot.id)
            if (secret.isNullOrBlank()) {
                if (firstReason == null) { firstReason = "API Key 读取失败，请重新填写"; firstCode = 401 }
                continue
            }
            val blocked = budgetChecker(slot, secret)
            if (blocked != null) {
                if (firstReason == null) {
                    firstReason = blocked
                    firstCode = app.noveltts.engine.api.SynthesisError.SERVICE_ACCESS
                }
                continue
            }
            if (service.keyStrategy == KeySelectionStrategy.ROUND_ROBIN) {
                synchronized(lockFor(service.id)) {
                    cursors.computeIfAbsent(service.id) { AtomicInteger(0) }.set((index + 1) % slots.size)
                }
            }
            return KeySelectionResult.Selected(slot, secret, stamp)
        }

        if (enabledConfiguredCount > 0 && cooldownCount == enabledConfiguredCount && minCooldownSec < Long.MAX_VALUE) {
            return KeySelectionResult.Blocked("全部可用 Key 均已触发限流，请等待 $minCooldownSec 秒后重试", 429)
        }
        return KeySelectionResult.Blocked(firstReason ?: "当前没有可用的 API Key，请检查服务设置", firstCode)
    }

    fun reportSuccess(serviceId: String, keyId: String) {
        keyStates.computeIfPresent(stateKey(serviceId, keyId)) { _, prev ->
            if (prev.cooldownUntilMillis == 0L && prev.rateLimitStrikes == 0 &&
                prev.authFailedStamp == null && prev.quotaExhaustedStamp == null
            ) prev else KeyState()
        }
    }

    fun reportRateLimited(serviceId: String, keyId: String, retryAfterSec: Long? = null, nowMillis: Long = System.currentTimeMillis()) {
        keyStates.compute(stateKey(serviceId, keyId)) { _, prev ->
            val nextStrikes = ((prev?.rateLimitStrikes ?: 0) + 1).coerceAtMost(4)
            val waitSec = retryAfterSec?.coerceIn(1L, 120L) ?: when (nextStrikes) {
                1 -> 5L
                2 -> 15L
                3 -> 30L
                else -> 60L
            }
            (prev ?: KeyState()).copy(
                cooldownUntilMillis = nowMillis + waitSec * 1000L,
                rateLimitStrikes = nextStrikes,
            )
        }
    }

    fun reportAuthFailed(serviceId: String, keyId: String, keyStamp: String) {
        keyStates.compute(stateKey(serviceId, keyId)) { _, prev ->
            (prev ?: KeyState()).copy(authFailedStamp = keyStamp)
        }
    }

    fun reportQuotaExhausted(serviceId: String, keyId: String, keyStamp: String) {
        keyStates.compute(stateKey(serviceId, keyId)) { _, prev ->
            (prev ?: KeyState()).copy(quotaExhaustedStamp = keyStamp)
        }
    }

    fun clearKey(serviceId: String, keyId: String) {
        keyStates.remove(stateKey(serviceId, keyId))
    }

    fun clearService(serviceId: String) {
        cursors.remove(serviceId)
        val prefix = "$serviceId|"
        keyStates.keys.filter { it.startsWith(prefix) }.forEach { keyStates.remove(it) }
    }

    companion object {
        const val MAX_PRE_BILLING_FAILOVER = 2
        val shared = ServiceKeyScheduler()
    }
}
