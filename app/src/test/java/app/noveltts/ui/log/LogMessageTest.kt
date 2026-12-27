package app.noveltts.ui.log

import app.noveltts.engine.Category
import app.noveltts.engine.Level
import app.noveltts.engine.LogEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class LogMessageTest {
    @Test
    fun timeoutWithLimitKeepsItsBudgetAndRawMessage() {
        val raw = "请求 abc · segment:0:0 · edge-first-frame-timeout · limit=5000ms"
        val event = LogEntry(1L, Level.WARN, Category.ENGINE, raw, "phase=edge-wait-reused elapsed=5020ms")
        assertEquals("请求 abc · segment:0:0 · Edge 等待首帧超时 · 上限 5000 ms · 耗时 5020 ms", event.displayMessage())
        assertEquals(raw, event.message)
    }

    @Test
    fun keyTimingsExplainAudioDeliveryAndCancellationWithoutChangingExportData() {
        val message = "请求 abc · null · system-first-delivery"
        val event = LogEntry(1L, Level.DEBUG, Category.ENGINE, message, "elapsed=144ms")
        assertEquals("请求 abc · 首次向系统交付音频 · 耗时 144 ms", event.displayMessage())
        assertEquals(message, event.message)
        val cancelled = event.copy(
            message = "请求 abc · segment:0:0 · mimo-error--6",
            detail = "phase=mimo-sse-read elapsed=676ms · queue-finished=0ms",
        )
        assertEquals("请求 abc · segment:0:0 · MiMo 合成已取消 · 耗时 676 ms", cancelled.displayMessage())
        assertEquals("其他事件", event.copy(message = "其他事件").displayMessage())
    }

    @Test
    fun resumeAndPlaybackKeyEventsHaveChineseLabelsAndKeepRawMessage() {
        val cases = listOf(
            Triple(Category.ENGINE, "请求 abc · segment:0:0 · edge-resume-start", "请求 abc · segment:0:0 · Edge 续传开始"),
            Triple(Category.ENGINE, "请求 abc · segment:0:0 · edge-resume-success", "请求 abc · segment:0:0 · Edge 续传成功"),
            Triple(Category.ENGINE, "请求 abc · segment:0:0 · edge-resume-fail", "请求 abc · segment:0:0 · Edge 续传失败"),
            Triple(Category.ENGINE, "请求 abc · segment:0:0 · edge-resume-cache-skip", "请求 abc · segment:0:0 · Edge 续传跳过缓存"),
            Triple(Category.SPEECH, "playback-service-start", "播放服务启动"),
            Triple(Category.SPEECH, "playback-warm-schedule", "播放服务进入保温"),
            Triple(Category.SPEECH, "playback-warm-reuse", "播放服务保温复用"),
            Triple(Category.SPEECH, "playback-warm-expire", "播放服务保温到期"),
            Triple(Category.SPEECH, "playback-restart-pending", "播放服务等待重启"),
            Triple(Category.SPEECH, "playback-stop-requested", "播放服务请求停止"),
            Triple(Category.SPEECH, "playback-stop-release-locks", "播放服务停止并释放锁"),
            Triple(Category.ENGINE, "forward-guard-timeout", "保活定时任务开始执行"),
            Triple(Category.ENGINE, "forward-guard-stop-return", "静音轨停止调用返回"),
        )
        cases.forEach { (category, raw, expected) ->
            val event = LogEntry(1L, Level.INFO, category, raw, "attempt=2")
            assertEquals(expected, event.displayMessage())
            assertEquals(raw, event.message)
        }
    }
}
