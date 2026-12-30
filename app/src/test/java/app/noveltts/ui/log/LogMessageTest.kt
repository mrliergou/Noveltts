package app.noveltts.ui.log

import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.DiagnosticsLogger
import app.noveltts.engine.Level
import app.noveltts.engine.LogCursor
import app.noveltts.engine.LogEntry
import app.noveltts.engine.LogVerbosity
import app.noveltts.ui.MainUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogMessageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun settingsAndIndexReflectTheSameModeWithoutResettingTheLimit() {
        val initial = MainUiState()
        assertEquals(LogVerbosity.BASIC, initial.logVerbosity)
        assertEquals(2, initial.logDiskMiB)
        assertEquals("基础记录 · 上限 2 MiB", initial.logVerbosity.settingsSummary(initial.logDiskMiB))
        val detailed = initial.copy(logVerbosity = LogVerbosity.VERBOSE, logDiskMiB = 32)
        assertEquals("详细记录 · 上限 32 MiB", detailed.logVerbosity.settingsSummary(detailed.logDiskMiB))
        val basic = detailed.copy(logVerbosity = LogVerbosity.BASIC)
        assertEquals("基础记录 · 上限 32 MiB", basic.logVerbosity.settingsSummary(basic.logDiskMiB))
        assertTrue(basic.logVerbosity.recordingHint().contains("警告和错误"))
        val off = basic.copy(logVerbosity = LogVerbosity.OFF)
        assertEquals("已关闭记录 · 可查看和导出历史", off.logVerbosity.settingsSummary(off.logDiskMiB))
        assertTrue(off.logVerbosity.recordingHint().contains("保留"))
        assertNull(off.logVerbosity.storageHint(off.logDiskMiB))
        assertEquals(32, off.logDiskMiB)
        for (mode in listOf(LogVerbosity.BASIC, LogVerbosity.VERBOSE)) {
            val hints = DiagnosticsLog.diskOptionsMiB.map { mode.storageHint(it)!! }
            assertEquals(3, hints.distinct().size)
            assertTrue(hints.all { it.contains("删除最早") })
        }
    }

    @Test
    fun shrinkingOnlyNeedsConfirmationWhenItWouldDiscardHistory() {
        val twoMiB = 2L * 1024 * 1024
        assertFalse(requiresLogTrimConfirmation(32, 2, twoMiB))
        assertTrue(requiresLogTrimConfirmation(32, 2, twoMiB + 1))
        assertFalse(requiresLogTrimConfirmation(2, 8, twoMiB + 1))
    }

    @Test
    fun changingRecordingModePreservesOlderHistoryAndKeepsLegacyDetailsHidden() {
        val logger = DiagnosticsLogger()
        try {
            logger.setVerbosity(LogVerbosity.VERBOSE)
            logger.attachStore(temp.root)
            logger.debug(Category.PIPELINE, "角色归属明细", "SYNTHETIC_SWITCH_27")
            logger.setVerbosity(LogVerbosity.BASIC)
            logger.debug(Category.UI, "ignored")
            logger.warn(Category.UI, "warning")
            assertEquals(listOf(Level.DEBUG, Level.WARN), logger.entries().map { it.level })
            logger.setVerbosity(LogVerbosity.OFF)
            logger.error(Category.UI, "ignored")
            assertTrue(logger.entries().isEmpty())
            val history = logger.history()
            val page = history.selection(history.page(LogCursor()) { true }, 1) { true }
            assertEquals(listOf(Level.WARN, Level.DEBUG), page.visible.map { it.level })
            val copied = buildString { writeLogs(page.visible.asSequence()) }
            val exported = buildString { writeLogs(page.export) }
            for (text in listOf(copied, exported)) {
                assertFalse(text.contains("SYNTHETIC_SWITCH_27"))
                assertTrue(text.contains("旧版角色归属明细已隐藏"))
                assertTrue(text.contains("warning"))
            }
        } finally {
            logger.reset()
        }
    }

    @Test
    fun onlyMultiPageExportsNeedConfirmationIncludingOnTheLastPage() {
        val dir = File(temp.root, "diagnostics").apply { mkdirs() }
        File(dir, "diagnostics-20261201.jsonl").bufferedWriter().use { writer ->
            repeat(500) { writer.appendLine("""{"t":$it,"l":"WARN","c":"UI","m":"row-$it"}""") }
            writer.appendLine("""{"t":500,"l":"ERROR","c":"UI","m":"error"}""")
            writer.appendLine("""{"t":501,"l":"DEBUG","c":"PIPELINE","m":"角色归属明细","d":"SYNTHETIC_27"}""")
        }
        val logger = DiagnosticsLogger()
        try {
            logger.attachStore(temp.root)
            val history = logger.history()
            val warnings = { entry: LogEntry -> entry.level == Level.WARN }
            val single = history.selection(history.page(LogCursor(), warnings), 1, warnings)
            assertFalse(single.spansPages)
            assertEquals(500, single.visible.size)
            assertEquals(single.visible, single.export.toList())
            val matches = { entry: LogEntry -> entry.level >= Level.WARN }
            val page = history.page(LogCursor(), matches)
            val first = history.selection(page, 1, matches)
            val last = history.selection(history.page(page.next!!, matches), 2, matches)
            logger.error(Category.UI, "later")
            assertTrue(logger.awaitWrites())
            assertTrue(first.spansPages)
            assertTrue(last.spansPages)
            assertEquals(500, first.visible.size)
            assertEquals(listOf("row-0"), last.visible.map { it.message })
            assertEquals(first.visible + last.visible, last.export.toList())
            assertEquals(last.export.toList(), first.export.toList())
            val all = history.selection(history.page(LogCursor()) { true }, 1) { true }
            assertFalse(buildString { writeLogs(all.export) }.contains("SYNTHETIC_27"))
            val live = LogSelection(first.visible + last.visible)
            assertFalse(live.spansPages)
            assertEquals(live.visible, live.export.toList())
        } finally {
            logger.reset()
        }
    }

    @Test
    fun clipboardAndFileWriterHideLegacyDetailsAndKeepOtherRecords() {
        val old = LogEntry(1L, Level.DEBUG, Category.PIPELINE, "请求 abc 角色归属明细",
            "Attribution(kind=LEAD_IN, evidence=UNIQUE_EXPORT_27)=3 · truncated")
        val current = old.copy(message = "请求 xyz 角色归属统计", detail = "LEAD_IN(HIGH=3)")
        val timing = LogEntry(3L, Level.INFO, Category.ENGINE, "forward-guard-timeout", "lateE=50 lateU=50")
        val cached = LogEntry(4L, Level.INFO, Category.SPEECH, "请求 cache · segment:0:0 已输出", "缓存 · 等待 2 ms · 耗时 3 ms")
        val synthesized = cached.copy(message = "请求 synth · segment:0:0 已输出", detail = "合成 · 等待 20 ms · 耗时 30 ms")
        assertEquals("${cached.message} · NovelTTS 缓存", cached.displayMessage())
        assertEquals("${synthesized.message} · 合成", synthesized.displayMessage())
        assertEquals(cached.message, cached.copy(detail = "来源未知").displayMessage())
        val text = buildString { assertEquals(5, writeLogs(sequenceOf(old, current, timing, cached, synthesized))) }
        assertFalse(text.contains("UNIQUE_EXPORT_27"))
        assertFalse(text.contains("已脱敏"))
        assertTrue(text.contains("旧版角色归属明细已隐藏"))
        assertTrue(text.contains("LEAD_IN(HIGH=3)"))
        assertTrue(text.contains("forward-guard-timeout — lateE=50 lateU=50"))
        assertTrue(text.contains("${cached.message} — ${cached.detail}"))
        assertTrue(text.contains("${synthesized.message} — ${synthesized.detail}"))
        assertFalse(text.contains("NovelTTS 缓存"))
        assertTrue(text.contains("共 5 条"))
        assertTrue(old.detail!!.contains("UNIQUE_EXPORT_27"))
    }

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
