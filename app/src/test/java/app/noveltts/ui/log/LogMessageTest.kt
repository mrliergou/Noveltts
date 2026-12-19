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
}
