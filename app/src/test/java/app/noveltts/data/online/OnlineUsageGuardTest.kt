package app.noveltts.data.online

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class OnlineUsageGuardTest {
    private val officialService = OnlineService(
        id = "service-mimo-guard",
        name = "小米 MiMo",
        minBalance = 5.0,
        dailyCharLimit = 100,
        dailyTokenLimit = 500,
    )

    @Test fun parsesOfficialMimoBalancePayload() {
        val json = """
            {
              "object": "balance",
              "is_available": true,
              "balance_infos": [
                {
                  "currency": "CNY",
                  "cash_balance": "12.50",
                  "gift_balance": "3.20",
                  "frozen_balance": "0.00",
                  "credit_limit": "0.00",
                  "credit_available": "0.00",
                  "total_available": "15.70"
                }
              ]
            }
        """.trimIndent()
        val parsed = MimoBalanceClient.parse(json, nowMillis = 1234L)
        assertTrue(parsed.isAvailable)
        assertEquals("CNY", parsed.currency)
        assertEquals(15.70, parsed.totalAvailable, 0.001)
        assertTrue(parsed.summary().contains("15.70 CNY"))
        assertTrue(parsed.summary().contains("现金 12.50"))
        assertTrue(parsed.summary().contains("赠金 3.20"))
    }

    @Test fun dailyCharAndTokenLimitsStopSynthesis() {
        val blockedByChars = OnlineBudgetGuard.checkBeforeSynthesis(
            officialService.copy(minBalance = null),
            ServiceDailyUsage(chars = 100, tokens = 10),
            key = "sk-test",
        )
        assertNotNull(blockedByChars)
        assertTrue(blockedByChars!!.contains("字符上限"))

        val blockedByTokens = OnlineBudgetGuard.checkBeforeSynthesis(
            officialService.copy(minBalance = null, dailyCharLimit = 1000),
            ServiceDailyUsage(chars = 50, tokens = 500),
            key = "sk-test",
        )
        assertNotNull(blockedByTokens)
        assertTrue(blockedByTokens!!.contains("Token 上限"))
    }

    @Test fun minimumBalanceThresholdStopsWhenBalanceDropsBelowFloor() {
        val ok = OnlineBudgetGuard.checkBeforeSynthesis(
            officialService.copy(id = "service-mimo-ok", dailyCharLimit = 0, dailyTokenLimit = 0, minBalance = 5.0),
            ServiceDailyUsage(),
            key = "sk-test",
            nowMillis = 1000L,
            balanceFetcher = { _, _ -> ServiceBalance("CNY", 10.0, "10.00", "0.00", "0.00", true, 1000L) },
        )
        assertNull(ok)

        val blocked = OnlineBudgetGuard.checkBeforeSynthesis(
            officialService.copy(id = "service-mimo-low", dailyCharLimit = 0, dailyTokenLimit = 0, minBalance = 5.0),
            ServiceDailyUsage(),
            key = "sk-test",
            nowMillis = 2000L,
            balanceFetcher = { _, _ -> ServiceBalance("CNY", 4.5, "4.50", "0.00", "0.00", true, 2000L) },
        )
        assertNotNull(blocked)
        assertTrue(blocked!!.contains("低于保底阈值"))
    }

    @Test fun usageStorePersistsPerServiceDailyTotalsAndResets() {
        val dir = Files.createTempDirectory("noveltts-usage-").toFile()
        try {
            val store = OnlineUsageStore(dir)
            store.record("service-a", 120, 340, todayDate = "2026-12-02")
            store.record("service-a", 80, 60, todayDate = "2026-12-02")
            val today = store.today("service-a", todayDate = "2026-12-02")
            assertEquals(200L, today.chars)
            assertEquals(400L, today.tokens)
            assertEquals(2, today.requests)
            assertEquals(0L, store.today("service-a", todayDate = "2026-12-03").chars)
            store.resetToday("service-a", todayDate = "2026-12-02")
            assertEquals(0L, store.today("service-a", todayDate = "2026-12-02").chars)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun onlineServiceLimitsRoundTripAndLegacyJsonDefaultsToUnlimited() {
        val encoded = OnlineServiceJson.encode(listOf(officialService))
        assertEquals(listOf(officialService), OnlineServiceJson.decode(encoded))
        val root = org.json.JSONObject(encoded)
        val row = root.getJSONArray("services").getJSONObject(0)
        row.remove("minBalance")
        row.remove("dailyCharLimit")
        row.remove("dailyTokenLimit")
        val decoded = OnlineServiceJson.decode(root.toString()).single()
        assertNull(decoded.minBalance)
        assertEquals(0, decoded.dailyCharLimit)
        assertEquals(0, decoded.dailyTokenLimit)
    }

    @Test fun budgetGuardInvalidatesOnKeyRotationAndBacksOffOnFetchError() {
        val svc = officialService.copy(id = "svc-rotate-test", minBalance = 5.0)
        val usage = ServiceDailyUsage("2026-12-11")
        OnlineBudgetGuard.invalidate(svc.id)
        try {
            val fetches = java.util.concurrent.atomic.AtomicInteger(0)
            // First key has low balance -> blocks
            val blocked = OnlineBudgetGuard.checkBeforeSynthesis(
                svc, usage, key = "old-exhausted-key", nowMillis = 1_000L,
                balanceFetcher = { _, _ ->
                    fetches.incrementAndGet()
                    ServiceBalance("CNY", 1.0, "1.0", "0", "0", isAvailable = true, checkedAtMillis = 1_000L)
                },
            )
            assertNotNull(blocked)
            assertEquals(1, fetches.get())

            // Rotating to a new key immediately refreshes balance without waiting 3 minutes
            val allowed = OnlineBudgetGuard.checkBeforeSynthesis(
                svc, usage, key = "new-funded-key", nowMillis = 2_000L,
                balanceFetcher = { _, _ ->
                    fetches.incrementAndGet()
                    ServiceBalance("CNY", 50.0, "50.0", "0", "0", isAvailable = true, checkedAtMillis = 2_000L)
                },
            )
            assertNull(allowed)
            assertEquals(2, fetches.get())

            // Failing balance fetch enters 30s backoff instead of retrying on every segment
            val failSvc = officialService.copy(id = "svc-backoff-test", minBalance = 5.0)
            OnlineBudgetGuard.invalidate(failSvc.id)
            val failCalls = java.util.concurrent.atomic.AtomicInteger(0)
            repeat(5) { step ->
                assertNull(OnlineBudgetGuard.checkBeforeSynthesis(
                    failSvc, usage, key = "key-x", nowMillis = 10_000L + step * 1_000L,
                    balanceFetcher = { _, _ -> failCalls.incrementAndGet(); error("network timeout") },
                ))
            }
            assertEquals(1, failCalls.get())
            OnlineBudgetGuard.invalidate(failSvc.id)
        } finally {
            OnlineBudgetGuard.invalidate(svc.id)
        }
    }

    @Test fun multiKeySchedulerSupportsRoundRobinFailoverFixedAndPerKeyCooldown() {
        val scheduler = ServiceKeyScheduler()
        val slots = listOf(
            ServiceKeySlot("ka", "Key A", enabled = true),
            ServiceKeySlot("kb", "Key B", enabled = true),
            ServiceKeySlot("kc", "Key C", enabled = true),
        )
        val rrService = officialService.copy(id = "svc-sched-rr", keyStrategy = KeySelectionStrategy.ROUND_ROBIN, keySlots = slots)
        fun pick(svc: OnlineService, now: Long = 10_000L, excluded: Set<String> = emptySet()) = scheduler.select(
            service = svc,
            excludedKeyIds = excluded,
            stampReader = { "stamp-$it" },
            secretReader = { "secret-$it" },
            budgetChecker = { _, _ -> null },
            nowMillis = now,
        )

        // Round-robin A -> B -> C -> A
        assertEquals("ka", (pick(rrService) as KeySelectionResult.Selected).slot.id)
        assertEquals("kb", (pick(rrService) as KeySelectionResult.Selected).slot.id)
        assertEquals("kc", (pick(rrService) as KeySelectionResult.Selected).slot.id)
        assertEquals("ka", (pick(rrService) as KeySelectionResult.Selected).slot.id)

        // Single-key 429 cooldown only affects Key B; C and A stay healthy!
        scheduler.reportRateLimited(rrService.id, "kb", retryAfterSec = 10L, nowMillis = 10_000L)
        assertEquals("kc", (pick(rrService, now = 11_000L) as KeySelectionResult.Selected).slot.id)
        assertEquals("ka", (pick(rrService, now = 11_000L) as KeySelectionResult.Selected).slot.id)
        assertEquals("kc", (pick(rrService, now = 11_000L) as KeySelectionResult.Selected).slot.id)

        // All keys rate-limited -> service pauses cleanly with wait time
        scheduler.reportRateLimited(rrService.id, "ka", retryAfterSec = 8L, nowMillis = 11_000L)
        scheduler.reportRateLimited(rrService.id, "kc", retryAfterSec = 6L, nowMillis = 11_000L)
        val allLimited = pick(rrService, now = 12_000L) as KeySelectionResult.Blocked
        assertEquals(429, allLimited.code)
        assertTrue(allLimited.reason.contains("限流"))

        // Failover always prefers slot 0 once cooldown expires
        val foService = rrService.copy(id = "svc-sched-fo", keyStrategy = KeySelectionStrategy.FAILOVER)
        scheduler.reportRateLimited(foService.id, "ka", retryAfterSec = 5L, nowMillis = 20_000L)
        assertEquals("kb", (pick(foService, now = 21_000L) as KeySelectionResult.Selected).slot.id)
        assertEquals("ka", (pick(foService, now = 26_000L) as KeySelectionResult.Selected).slot.id)

        // Fixed strategy never switches away from the fixed key
        val fixedService = rrService.copy(id = "svc-sched-fix", keyStrategy = KeySelectionStrategy.FIXED, fixedKeyId = "kb")
        scheduler.reportAuthFailed(fixedService.id, "kb", "stamp-kb")
        val blockedFixed = pick(fixedService, now = 30_000L) as KeySelectionResult.Blocked
        assertEquals(401, blockedFixed.code)
    }

    @Test fun dualUsageStoreTracksPerKeyAndPreservesServiceTotalAndInFlightChars() {
        val dir = Files.createTempDirectory("noveltts-dual-usage-").toFile()
        try {
            val store = OnlineUsageStore(dir)
            store.record("svc-dual", 100, 200, keyId = "ka", todayDate = "2026-12-13")
            store.record("svc-dual", 150, 300, keyId = "kb", todayDate = "2026-12-13")
            val total = store.today("svc-dual", todayDate = "2026-12-13")
            assertEquals(250L, total.chars)
            assertEquals(500L, total.tokens)
            assertEquals(100L, total.forKey("ka").chars)
            assertEquals(150L, total.forKey("kb").chars)

            // Resetting single key preserves service total
            store.resetToday("svc-dual", keyId = "ka", todayDate = "2026-12-13")
            val afterSingleReset = store.today("svc-dual", todayDate = "2026-12-13")
            assertEquals(250L, afterSingleReset.chars)
            assertEquals(0L, afterSingleReset.forKey("ka").chars)
            assertEquals(150L, afterSingleReset.forKey("kb").chars)

            // In-memory inFlightChars blocks concurrent overshoot and releases cleanly
            val svc = officialService.copy(id = "svc-inflight", dailyCharLimit = 300, dailyTokenLimit = 0, minBalance = null)
            OnlineBudgetGuard.beginInFlight(svc.id, "ka", 120)
            try {
                assertNotNull(OnlineBudgetGuard.checkServiceTotalCaps(svc, ServiceDailyUsage(chars = 200)))
            } finally {
                OnlineBudgetGuard.endInFlight(svc.id, "ka", 120)
            }
            assertEquals(0L, OnlineBudgetGuard.inFlightCharsForService(svc.id))
            assertNull(OnlineBudgetGuard.checkServiceTotalCaps(svc, ServiceDailyUsage(chars = 200)))
        } finally {
            dir.deleteRecursively()
        }
    }
}
