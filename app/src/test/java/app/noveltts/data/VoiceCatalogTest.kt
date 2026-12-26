package app.noveltts.data

import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.data.config.configurationLazy
import app.noveltts.data.voicepack.VoiceCatalog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCatalogTest {
    @Test fun emptyResultsAreCachedAndRevisionAndExpiryReload() {
        var reads = 0
        var revision = 0L
        var clock = 0L
        val catalog = VoiceCatalog(load = { reads++; emptyList() }, revision = { revision }, now = { clock })
        repeat(10) { catalog.voices() }
        assertEquals(1, reads)
        // 5 秒内不应再误触发热路径重扫
        clock = 5_000_000_000L
        catalog.voices()
        assertEquals(1, reads)
        // 应用内变更事件仍毫秒级立即失效
        revision++
        catalog.voices()
        assertEquals(2, reads)
        // 60 秒兜底 TTL 过期后重新扫描
        clock += VoiceCatalog.DEFAULT_TTL_NANOS
        catalog.voices()
        assertEquals(3, reads)
    }

    @Test fun mutationDuringScanDoesNotPublishAsCurrent() {
        var reads = 0
        var revision = 0L
        val catalog = VoiceCatalog(load = { reads++; revision++; emptyList() }, revision = { revision })
        catalog.voices()
        catalog.voices()
        assertEquals(2, reads)
    }

    @Test fun configurationLazyAndVoiceCatalogDoNotDeadlockUnderConcurrentColdStart() {
        // 复现真机 NovelTtsService 冷启动竞态：
        // 线程 A 经 VoiceCatalog.voices() 持有 CONFIGURATION_LOCK 后首次读取 settings；
        // 线程 B 同时直接读取 settings（其初始化内部获取 CONFIGURATION_LOCK，对应 AppPreferences.open）。
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(64) { round ->
                val startGate = CountDownLatch(1)
                var settingsInitCount = 0
                val settings by configurationLazy {
                    synchronized(CONFIGURATION_LOCK) {
                        settingsInitCount++
                        "settings-$round"
                    }
                }
                val catalog = VoiceCatalog(
                    load = {
                        // 在 CONFIGURATION_LOCK 内首次触发 settings 初始化
                        check(settings == "settings-$round")
                        emptyList()
                    },
                )
                val f1 = pool.submit {
                    startGate.await()
                    catalog.voices()
                }
                val f2 = pool.submit {
                    startGate.await()
                    check(settings == "settings-$round")
                }
                startGate.countDown()
                f1.get(5, TimeUnit.SECONDS)
                f2.get(5, TimeUnit.SECONDS)
                assertEquals(1, settingsInitCount)
            }
            assertTrue(true)
        } finally {
            pool.shutdownNow()
        }
    }
}