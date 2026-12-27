package app.noveltts.engine

import app.noveltts.data.backup.RestoreTransaction
import app.noveltts.data.cache.ActiveAudioFiles
import app.noveltts.data.voicepack.PackYaml
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.domain.Attribution
import app.noveltts.domain.AttributionKind
import app.noveltts.domain.Confidence
import app.noveltts.ui.log.writeLogs
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsLogTest {
    @get:Rule val temp = TemporaryFolder()

    @Before
    fun setUp() = DiagnosticsLog.reset()

    @After
    fun tearDown() = DiagnosticsLog.reset()

    @Test
    fun ordinaryLogBurstDoesNotHideKeyEventsOrBypassVerbosity() {
        val logger = DiagnosticsLogger(infoRatePerSecond = 0)
        try {
            logger.attachStore(temp.newFolder("limited"))
            repeat(35) { logger.debug(Category.ENGINE, "phase-$it") }
            logger.key(Category.SPEECH, "系统请求 abc 已接收")
            logger.key(Category.SPEECH, "请求 abc 合成完成")
            logger.warn(Category.ENGINE, "timeout")
            val saved = logger.history().entries().toList()
            assertEquals(listOf("timeout", "请求 abc 合成完成", "系统请求 abc 已接收"),
                saved.filter { it.category != Category.STORAGE }.map { it.message })
            assertTrue(saved.any { it.message.contains("未写入 35 条") })
            logger.setVerbosity(LogVerbosity.BASIC)
            logger.key(Category.SPEECH, "basic")
            logger.setVerbosity(LogVerbosity.OFF)
            logger.key(Category.SPEECH, "off")
            assertEquals(saved, logger.history().entries().toList())
        } finally {
            logger.reset()
        }
    }

    @Test
    fun timeoutMetricsSurviveLongTimelines() {
        val timing = RequestTiming("slow", "segment:0:0")
        repeat(35) { timing.mark("network-stage-$it") }
        timing.add("budget-ms", 5000)
        timing.add("lock-ms", 12)
        timing.add("late-ms", 27)
        timing.add("finish-ms", 3)
        timing.failure("spool-deadline · timer")
        val detail = DiagnosticsLog.entries().last().detail!!
        for (field in listOf("budget-ms=5000", "lock-ms=12", "late-ms=27", "finish-ms=3")) {
            assertTrue(field, detail.contains(field))
        }
    }

    @Test
    fun ringBufferHintsSanitizationAndSensitiveRedaction() {
        val cap = DiagnosticsLog.verbosity().maxMemoryEntries
        val total = cap + 20
        repeat(total) { index -> DiagnosticsLog.info(Category.UI, "第 $index 条") }
        val entries = DiagnosticsLog.entries()
        assertEquals(cap, entries.size)
        assertEquals("第 20 条", entries.first().message)
        assertEquals("第 ${total - 1} 条", entries.last().message)
        assertEquals(cap, DiagnosticsLog.entriesFlow.value.size)

        val secretText = "这是很长的朗读正文，绝不应该出现在诊断日志里。"
        val hint = DiagnosticsLog.textHint(secretText)
        assertFalse(hint.contains(secretText))
        assertTrue(hint.contains("长度 ${secretText.length}"))
        assertEquals(DiagnosticsLog.textHint("重复段落"), DiagnosticsLog.textHint("重复段落"))
        assertEquals("…/packs/abc123", DiagnosticsLog.pathHint("/data/user/0/app.noveltts/files/packs/abc123"))

        val logger = DiagnosticsLogger()
        logger.warn(Category.STORAGE, "读取失败", "/data/user/0/app.noveltts/files/config/roles.json: open failed: ENOENT")
        assertTrue(logger.entries().last().detail!!.startsWith("…/config/roles.json"))
        logger.warn(Category.ENGINE, "堆栈", "x".repeat(900))
        assertEquals(300, logger.entries().last().detail!!.length)
        logger.warn(Category.ENGINE, "无明细", "   ")
        assertNull(logger.entries().last().detail)

        logger.registerSensitiveValue("private-license-123")
        logger.warn(
            Category.ENGINE,
            "失败 private-license-123 token=token-secret-456",
            "https://user:pass@example.com/tts?text=私密正文&token=abc123",
        )
        val redacted = logger.entries().last()
        assertFalse(redacted.message.contains("private-license-123"))
        assertFalse(redacted.message.contains("token-secret-456"))
        assertFalse(redacted.detail!!.contains("私密正文"))
        assertFalse(redacted.detail.contains("user:pass"))
        assertTrue(redacted.detail.contains("example.com"))
    }

    @Test
    fun attributionSummaryKeepsCountsWithoutEvidenceInMemoryFilesOrExport() {
        val marker = "UNIQUE_DIALOGUE_27"
        val attribution = Attribution(AttributionKind.LEAD_IN, Confidence.HIGH, marker)
        val summary = DiagnosticsLog.attributionSummary(sequenceOf(
            attribution,
            attribution.copy(evidence = "另一段测试旁白"),
            Attribution(AttributionKind.NEARBY, Confidence.LOW, marker),
        ))
        assertEquals("LEAD_IN(HIGH=2) · NEARBY(LOW=1)", summary)
        assertEquals(marker, attribution.evidence)
        assertEquals("", DiagnosticsLog.attributionSummary(emptySequence()))
        val root = temp.newFolder("attribution-summary")
        val logger = DiagnosticsLogger()
        try {
            logger.attachStore(root)
            logger.debug(Category.PIPELINE, "请求 abc 角色归属统计", summary)
            assertTrue(logger.awaitWrites())
            val entries = logger.entries()
            assertEquals(summary, entries.single().detail)
            assertEquals(entries, logger.history().entries().toList())
            val persisted = File(root, "diagnostics").listFiles()!!.joinToString("\n") { it.readText() }
            val exported = buildString { writeLogs(entries.asSequence()) }
            for (text in listOf(entries.toString(), persisted, exported)) {
                assertFalse(text.contains(marker))
                assertFalse(text.contains("另一段测试旁白"))
                assertTrue(text.contains("LEAD_IN(HIGH=2)"))
            }
            val allKinds = DiagnosticsLog.attributionSummary(AttributionKind.entries.asSequence().flatMap { kind ->
                Confidence.entries.asSequence().map { Attribution(kind, it, marker) }
            })
            logger.debug(Category.PIPELINE, "请求 all 角色归属统计", allKinds)
            assertEquals(allKinds, logger.entries().last().detail)
            AttributionKind.entries.forEach { assertTrue(allKinds.contains(it.name)) }
        } finally {
            logger.reset()
        }
    }

    @Test
    fun legacyAttributionDetailsAreHiddenBeforeNewWritesIncludingTruncatedPayloads() {
        val marker = "UNIQUE_LEGACY_27"
        val root = temp.newFolder("legacy-writes")
        val logger = DiagnosticsLogger()
        try {
            logger.attachStore(root)
            val payloads = listOf(
                "Attribution(kind=LEAD_IN, confidence=HIGH, evidence=$marker)=2",
                "Attribution(kind=NEARBY, confidence=LOW, evidence=)=9 · $marker\nunfinished",
                "x".repeat(400) + marker,
            )
            payloads.forEach { logger.debug(Category.PIPELINE, "请求 abc 角色归属明细", it) }
            assertTrue(logger.awaitWrites())
            assertTrue(logger.entries().all { it.detail == "[旧版角色归属明细已隐藏]" })
            val persisted = File(root, "diagnostics").listFiles()!!.joinToString("\n") { it.readText() }
            assertFalse(persisted.contains(marker))
            assertFalse(persisted.contains("evidence="))
            assertEquals(3, logger.history().entries().count())
        } finally {
            logger.reset()
        }
    }

    @Test
    fun legacyHistoryIsSafeWhenRestoredPagedOrExportedWithoutRewritingOriginals() {
        val marker = "UNIQUE_SAVED_27"
        val root = temp.newFolder("legacy-history")
        val dir = File(root, "diagnostics").apply { mkdirs() }
        val original = File(dir, "diagnostics-20260101.jsonl")
        val lines = listOf(
            JSONObject().put("t", 1).put("l", "DEBUG").put("c", "PIPELINE")
                .put("m", "请求 old 角色归属明细").put("d", "Attribution(kind=LEAD_IN, evidence=$marker\n)=1 · incomplete"),
            JSONObject().put("t", 2).put("l", "DEBUG").put("c", "PIPELINE")
                .put("m", "请求 new 角色归属统计").put("d", "LEAD_IN(HIGH=2)"),
        ).joinToString("\n") + "\n"
        original.writeText(lines)
        val reader = DiagnosticsLogger()
        try {
            reader.attachStore(root)
            reader.restoreRecent(10)
            assertTrue(reader.awaitWrites())
            val restored = reader.entries()
            assertEquals(2, restored.size)
            assertEquals("[旧版角色归属明细已隐藏]", restored.first().detail)
            assertEquals("LEAD_IN(HIGH=2)", restored.last().detail)
            val history = reader.history()
            val page = history.page(LogCursor()) { true }
            assertEquals(restored.asReversed(), page.entries)
            assertNull(page.next)
            for (selection in listOf(restored.asSequence(), page.entries.asSequence(), history.entries())) {
                val exported = buildString { writeLogs(selection) }
                assertFalse(exported.contains(marker))
                assertTrue(exported.contains("LEAD_IN(HIGH=2)"))
                assertTrue(exported.contains("旧版角色归属明细已隐藏"))
            }
            reader.setVerbosity(LogVerbosity.BASIC)
            assertFalse(reader.history().entries().toList().toString().contains(marker))
            reader.setVerbosity(LogVerbosity.OFF)
            assertFalse(buildString { writeLogs(reader.history().entries()) }.contains(marker))
            assertEquals(lines, original.readText())
        } finally {
            reader.reset()
        }
    }

    @Test
    fun persistenceRestoreClearAndRotationUseIndependentLoggerQuotas() {
        val root = temp.newFolder("persist")
        val storeDir = File(root, "diagnostics")
        val todayBase = "diagnostics-" + SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date()) + ".jsonl"

        val logger = DiagnosticsLogger(maxFileBytes = 128L)
        try {
            logger.setDiskLimit(1024L)
            logger.attachStore(root)
            logger.warn(Category.SPEECH, "合成失败", detail = "长度 12")
            assertTrue(logger.awaitWrites())
            val firstJson = JSONObject(File(storeDir, todayBase).readLines().single())
            assertEquals("WARN", firstJson.getString("l"))
            assertEquals("合成失败", firstJson.getString("m"))

            repeat(40) { i -> logger.warn(Category.UI, "第 $i 条消息填充内容") }
            repeat(40) { i -> logger.warn(Category.UI, "第二批 $i 条") }
            assertTrue(logger.awaitWrites(6000L))
            val files = storeDir.listFiles()!!
            assertTrue(files.size > 1)
            assertTrue(files.sumOf { it.length() } in 896L..1024L)
            assertEquals(files.sumOf { it.length() }, logger.diskBytes.value)
            assertEquals("第二批 39 条", logger.history().entries().first().message)

            logger.clear()
            assertTrue(logger.awaitWrites())
            assertTrue(storeDir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") }.isNullOrEmpty())
        } finally {
            logger.reset()
        }

        val restoreRoot = temp.newFolder("restore")
        File(restoreRoot, "diagnostics").apply {
            mkdirs()
            File(this, "diagnostics-20260101.jsonl").writeText(
                listOf(
                    "{\"t\":1,\"l\":\"BOGUS\",\"c\":\"ENGINE\",\"m\":\"未知级别\"}",
                    "{\"t\":3,\"l\":\"WARN\",\"c\":\"UI\",\"m\":\"正常条目\"}",
                    "not json at all",
                ).joinToString("\n") + "\n",
            )
        }
        val reader = DiagnosticsLogger()
        try {
            reader.attachStore(restoreRoot)
            reader.restoreRecent(10)
            assertTrue(reader.awaitWrites())
            assertEquals(listOf("正常条目"), reader.entries().map { it.message })
            reader.warn(Category.ENGINE, "新增条目")
            reader.restoreRecent(10)
            assertTrue(reader.awaitWrites())
            assertEquals(listOf("正常条目", "新增条目"), reader.entries().map { it.message })
        } finally {
            reader.reset()
        }
    }

    @Test
    fun historyPagesAcrossDaysAndTiedTimestampsKeepTheirSnapshotWhileWriting() {
        val root = temp.newFolder("history")
        val dir = File(root, "diagnostics").apply { mkdirs() }
        fun seed(name: String, range: IntRange) {
            File(dir, "diagnostics-$name.jsonl").bufferedWriter().use { output ->
                for (index in range) {
                    val level = if (index % 2 == 0) "ERROR" else "INFO"
                    output.appendLine("""{"t":123,"c":"UI","l":"$level","m":"$index"}""")
                }
                output.appendLine("damaged")
            }
        }
        seed("20250101", 0..700)
        seed("20250102-1", 701..1500)
        seed("20250102", 1501..2200)
        val logger = DiagnosticsLogger(maxFileBytes = 128L)
        try {
            logger.attachStore(root)
            logger.warn(Category.ENGINE, "最新")
            val history = logger.history()
            repeat(12) { logger.warn(Category.ENGINE, "追加 $it") }
            assertTrue(logger.awaitWrites())
            assertEquals("最新", history.entries().first().message)
            assertEquals("追加 11", logger.history().entries().first().message)
            val messages = mutableListOf<Int>()
            var cursor = LogCursor()
            while (true) {
                val page = history.page(cursor) { it.level == Level.ERROR }
                messages.addAll(page.entries.map { it.message.toInt() })
                cursor = page.next ?: break
                assertEquals(500, page.entries.size)
            }
            assertEquals((2200 downTo 0 step 2).toList(), messages)
            logger.clear()
            assertTrue(logger.awaitWrites())
            assertTrue(logger.history().entries().none())
            assertThrows(IllegalStateException::class.java) { history.entries().first() }
        } finally {
            logger.reset()
        }
    }

    @Test
    fun defaultBudgetUsesSmallSegmentsAndKeepsMostOfTwoMiB() {
        assertEquals(2, DiagnosticsLog.DEFAULT_DISK_MIB)
        assertEquals(listOf(2, 8, 32), DiagnosticsLog.diskOptionsMiB)
        val root = temp.newFolder("default-budget")
        val dir = File(root, "diagnostics")
        val logger = DiagnosticsLogger(queueCapacity = 3000)
        try {
            logger.attachStore(root)
            val message = "文".repeat(450)
            repeat(1600) { logger.warn(Category.UI, "$it $message") }
            assertTrue(logger.awaitWrites(10000L))
            val files = dir.listFiles()!!
            assertTrue(files.all { it.length() <= 128 * 1024L })
            assertTrue(files.sumOf { it.length() } in (2 * MIB - 128 * 1024L)..(2 * MIB))
            assertTrue(logger.history().entries().first().message.startsWith("1599 "))
        } finally {
            logger.reset()
        }
    }

    @Test
    fun diskLimitCountsBytesAcrossDatesAndIgnoresUnrelatedFiles() {
        val root = temp.newFolder("budget")
        val dir = File(root, "diagnostics").apply { mkdirs() }
        val other = File(dir, "diagnostics-manual.jsonl").apply { writeText("unrelated") }
        repeat(20) { i -> File(dir, "diagnostics-202501${i + 10}.jsonl").writeText("文".repeat(100)) }
        val logger = DiagnosticsLogger()
        try {
            logger.setDiskLimit(4600L)
            logger.attachStore(root)
            assertTrue(logger.awaitWrites())
            assertEquals(4500L, logger.diskBytes.value)
            logger.setVerbosity(LogVerbosity.OFF)
            logger.setDiskLimit(650L)
            assertTrue(logger.awaitWrites())
            assertEquals(600L, logger.diskBytes.value)
            assertTrue(File(dir, "diagnostics-20250128.jsonl").exists())
            assertFalse(File(dir, "diagnostics-20250127.jsonl").exists())
            logger.clear()
            assertTrue(logger.awaitWrites())
            assertEquals(0L, logger.diskBytes.value)
            assertTrue(other.exists())
        } finally {
            logger.reset()
        }
    }

    @Test
    fun spoolJournalYamlAndOverrideRecoveryBoundaries() {
        val spoolRoot = Files.createTempDirectory("spool-recovery").toFile()
        val orphan = File(spoolRoot, "segment-old.pcm").apply { writeText("old") }
        val active = File(spoolRoot, "segment-active.pcm").apply { writeText("active") }
        val other = File(spoolRoot, "important.pcm").apply { writeText("keep") }
        ActiveAudioFiles.protect(active).use { SpoolFiles.prepare(spoolRoot) }
        assertFalse(orphan.exists())
        assertTrue(active.exists() && other.exists())

        val journalRoot = Files.createTempDirectory("journal-recovery").toFile()
        val journal = File(journalRoot, "journal").apply { mkdirs() }
        val target = File(journalRoot, "value").apply { writeText("current") }
        File(journal, "0.bak").writeText("old")
        File(journal, "manifest.json").writeText("""{"schema":1,"phase":"prepared","entries":[{"path":"value","backup":"0.bak","existed":true},{"path":"other","backup":"1.bak","existed":true}]}""")
        val tx = RestoreTransaction(journalRoot, journal)
        assertThrows(IllegalArgumentException::class.java) { tx.recover() }
        assertEquals("current", target.readText())
        tx.run(listOf(target)) { target.writeText("new") }
        assertEquals("new", target.readText())

        assertThrows(IllegalArgumentException::class.java) { PackYaml.parse("edgetts:\n - code: same\n - code: same", "engines: []") }
        assertThrows(IllegalArgumentException::class.java) { PackYaml.parse("- invalid", "engines: []") }

        val voiceRoot = Files.createTempDirectory("voice-reset").toFile()
        File(voiceRoot, VoiceOverrides.FILE).writeText("broken")
        val backup = File(voiceRoot, "${VoiceOverrides.FILE}.bak").apply { writeText(VoiceOverrides.encode(emptyMap())) }
        VoiceOverrides(voiceRoot).resetCorrupt()
        assertTrue(VoiceOverrides(voiceRoot).load().isEmpty() && backup.exists())
    }
}
