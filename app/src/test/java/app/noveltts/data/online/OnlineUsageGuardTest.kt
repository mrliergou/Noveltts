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
}
