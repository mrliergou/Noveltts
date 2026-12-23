package app.noveltts.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardFreezeGuardTest {

    private class FakeDriver(var startResult: Boolean = true) : SilentAudioDriver {
        var starts = 0
        var stops = 0
        var running = false

        override fun start(): Boolean {
            starts++
            if (!startResult) return false
            running = true
            return true
        }

        override fun stop() {
            stops++
            running = false
        }
    }

    @Test
    fun disabledOrStoppedNeverStartsAndRequestRefreshesFiveMinuteWindow() {
        val driver = FakeDriver()
        val mediaChanges = mutableListOf<Boolean>()
        val guard = ForwardFreezeGuard(driver = driver, idleTimeoutMs = 300_000L, onMediaActiveChanged = mediaChanges::add)

        // 默认开关关闭或未运行转发时不启动
        guard.onRequestActivity(enabled = false, forwardRunning = true, independentMusicPlaying = false, nowMs = 1_000L)
        guard.onRequestActivity(enabled = true, forwardRunning = false, independentMusicPlaying = false, nowMs = 2_000L)
        assertFalse(guard.isActive)
        assertEquals(0, driver.starts)
        assertTrue(mediaChanges.isEmpty())

        // 开启并收到请求 -> 启动静音保活
        guard.onRequestActivity(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 10_000L)
        assertTrue(guard.isActive)
        assertTrue(driver.running)
        assertEquals(1, driver.starts)
        assertEquals(listOf(true), mediaChanges)

        // 4 分钟后再来一次请求 -> 刷新 5 分钟空闲窗口，不重复启动
        guard.onRequestActivity(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 250_000L)
        guard.sync(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 549_999L)
        assertTrue(guard.isActive)
        assertEquals(1, driver.starts)

        // 满 5 分钟无新请求 -> 自动停轨降级
        guard.sync(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 550_000L)
        assertFalse(guard.isActive)
        assertFalse(driver.running)
        assertEquals(listOf(true, false), mediaChanges)
    }

    @Test
    fun yieldsToIndependentBgmAndResumesWhenMusicStopsInsideActiveWindow() {
        val driver = FakeDriver()
        val mediaChanges = mutableListOf<Boolean>()
        val guard = ForwardFreezeGuard(driver = driver, idleTimeoutMs = 300_000L, onMediaActiveChanged = mediaChanges::add)

        guard.onRequestActivity(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 10_000L)
        assertTrue(guard.isActive)

        // 独立背景音乐开播 -> 静音轨立即让位停用，不叠加双音轨
        guard.sync(enabled = true, forwardRunning = true, independentMusicPlaying = true, nowMs = 20_000L)
        assertFalse(guard.isActive)
        assertFalse(driver.running)
        assertEquals(listOf(true, false), mediaChanges)

        // 独立音乐停播且仍在 5 分钟活跃窗口内 -> 自动接管保活
        guard.sync(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 100_000L)
        assertTrue(guard.isActive)
        assertTrue(driver.running)
        assertEquals(2, driver.starts)
        assertEquals(listOf(true, false, true), mediaChanges)

        // 停止转发或关闭开关 -> 立即释放并清除历史窗口
        guard.sync(enabled = true, forwardRunning = false, independentMusicPlaying = false, nowMs = 110_000L)
        assertFalse(guard.isActive)
        guard.sync(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 120_000L)
        assertFalse("停服后无新请求不应自动重启静音轨", guard.isActive)
    }

    @Test
    fun failedAudioTrackStartRollsBackStateSoNextRequestCanRetry() {
        val driver = FakeDriver(startResult = false)
        val mediaChanges = mutableListOf<Boolean>()
        val guard = ForwardFreezeGuard(driver = driver, idleTimeoutMs = 300_000L, onMediaActiveChanged = mediaChanges::add)

        guard.onRequestActivity(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 1_000L)
        assertFalse(guard.isActive)
        assertTrue(mediaChanges.isEmpty())

        driver.startResult = true
        guard.onRequestActivity(enabled = true, forwardRunning = true, independentMusicPlaying = false, nowMs = 2_000L)
        assertTrue(guard.isActive)
        assertEquals(2, driver.starts)
        assertEquals(listOf(true), mediaChanges)

        guard.shutdown()
        assertFalse(guard.isActive)
        assertFalse(driver.running)
    }
}
