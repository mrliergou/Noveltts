package app.noveltts.engine

import app.noveltts.domain.sha256Hex
import java.io.File
import java.io.FileOutputStream
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** 日志级别，数值越大越严重，便于筛选“警告及以上”。 */
enum class Level { DEBUG, INFO, WARN, ERROR }

/** 诊断日志详细程度与留存配额：普通用户默认基础，开发者可切详细保留更多历史。 */
enum class LogVerbosity(
    val label: String,
    val maxMemoryEntries: Int,
    val maxHistoryFiles: Int,
    val fileBytesCap: Long,
) {
    OFF("关闭", maxMemoryEntries = 0, maxHistoryFiles = 0, fileBytesCap = 0L),
    BASIC("基础", maxMemoryEntries = 300, maxHistoryFiles = 2, fileBytesCap = 256L * 1024L),
    VERBOSE("详细", maxMemoryEntries = 2_000, maxHistoryFiles = 11, fileBytesCap = 1024L * 1024L);

    fun accepts(level: Level): Boolean = when (this) {
        OFF -> false
        BASIC -> level == Level.WARN || level == Level.ERROR
        VERBOSE -> true
    }

    companion object {
        val DEFAULT: LogVerbosity = BASIC

        fun fromStorage(raw: String?): LogVerbosity =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/** 日志来源分类，对应应用里几个关键子系统。 */
enum class Category { ENGINE, PACK, PIPELINE, SPEECH, UI, STORAGE }

/**
 * 一条诊断日志。
 *
 * 隐私约束：[message] 与 [detail] 只允许写“长度 N”“前缀哈希”或异常摘要，
 * 绝不允许写入朗读原文、完整语音包路径（含用户名）或许可证/令牌。写日志前请先用
 * [DiagnosticsLog.textHint]、[DiagnosticsLog.pathHint] 做脱敏。
 */
data class LogEntry(
    val timeMillis: Long,
    val level: Level,
    val category: Category,
    val message: String,
    val detail: String? = null,
)

/**
 * 进程内环形诊断日志实例；默认单例由 [DiagnosticsLog] 暴露，单测可直接用不同配额参数构造独立实例。
 */
internal class DiagnosticsLogger(
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val infoRatePerSecond: Int = DEFAULT_INFO_RATE_PER_SECOND,
    private val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY,
) {
    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(DiagnosticsLog.MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entriesFlow: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val sensitiveValues = ConcurrentHashMap.newKeySet<String>()
    private val storeLock = Any()
    private val restoredDirectories = HashSet<String>()
    private val rateLock = Any()

    @Volatile private var storeDir: File? = null
    @Volatile private var storeQueue: LinkedBlockingQueue<Any>? = null
    @Volatile private var storeExecutor: ExecutorService? = null
    @Volatile private var storeAttached: Boolean = false
    @Volatile private var verbosity: LogVerbosity = LogVerbosity.VERBOSE

    private val droppedLines = AtomicInteger(0)
    private var rateWindowStart = 0L
    private var rateWindowCount = 0

    private val dateStampFormat = SimpleDateFormat("yyyyMMdd", Locale.ROOT)

    fun setVerbosity(value: LogVerbosity) {
        verbosity = value
        synchronized(lock) {
            while (buffer.size > value.maxMemoryEntries) buffer.removeFirst()
            _entries.value = buffer.toList()
        }
    }

    fun verbosity(): LogVerbosity = verbosity

    fun log(level: Level, category: Category, message: String, detail: String? = null) {
        if (!verbosity.accepts(level)) return
        val entry = LogEntry(
            timeMillis = System.currentTimeMillis(),
            level = level,
            category = category,
            message = sanitize(message).take(500),
            detail = sanitizeDetail(detail),
        )
        appendToMemory(entry)
        persist(entry)
    }

    fun debug(category: Category, message: String, detail: String? = null) =
        log(Level.DEBUG, category, message, detail)

    fun info(category: Category, message: String, detail: String? = null) =
        log(Level.INFO, category, message, detail)

    fun warn(category: Category, message: String, detail: String? = null) =
        log(Level.WARN, category, message, detail)

    fun error(category: Category, message: String, detail: String? = null) =
        log(Level.ERROR, category, message, detail)

    fun entries(): List<LogEntry> = synchronized(lock) { buffer.toList() }

    fun registerSensitiveValue(value: String?) {
        if (!value.isNullOrBlank() && value.length >= 4 && sensitiveValues.size < 64) {
            sensitiveValues.add(value)
        }
    }

    fun awaitWrites(timeoutMs: Long = 4000): Boolean {
        val queue = storeQueue ?: return true
        val command = FlushCommand()
        return queue.offer(command) && command.done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun clear() {
        synchronized(lock) { buffer.clear(); _entries.value = emptyList() }
        droppedLines.set(0)
        val queue = storeQueue
        if (!storeAttached || queue == null) return
        val drained = mutableListOf<Any>()
        queue.drainTo(drained)
        // Never leave waiting FlushCommand latches hung when clearing the queue.
        drained.forEach { if (it is FlushCommand) it.done.countDown() }
        queue.offer(ClearCommand)
    }

    fun attachStore(dir: File) {
        val target = File(dir, STORE_SUBDIR)
        var oldExecutor: ExecutorService? = null
        synchronized(storeLock) {
            if (storeAttached && storeDir == target) return
            storeAttached = false
            storeQueue?.let { q ->
                val drained = mutableListOf<Any>()
                q.drainTo(drained)
                drained.forEach { if (it is FlushCommand) it.done.countDown() }
            }
            storeQueue = null
            storeDir = null
            oldExecutor = storeExecutor
            storeExecutor = null

            val capacity = queueCapacity.coerceIn(8, 100_000)
            val queue = LinkedBlockingQueue<Any>(capacity)
            val executor = try {
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, WRITER_THREAD_NAME).apply { isDaemon = true }
                }
            } catch (_: Exception) {
                oldExecutor?.let { runCatching { it.shutdownNow() } }
                return
            }
            storeDir = target
            storeQueue = queue
            storeExecutor = executor
            storeAttached = true
            try {
                executor.execute { writerLoop(target, queue) }
            } catch (_: RejectedExecutionException) {
                storeAttached = false
                storeDir = null
                storeQueue = null
                storeExecutor = null
                runCatching { executor.shutdownNow() }
            }
        }
        oldExecutor?.let { runCatching { it.shutdownNow() } }
    }

    fun detachStore() {
        val executor: ExecutorService?
        synchronized(storeLock) {
            storeAttached = false
            storeQueue?.let { q ->
                val drained = mutableListOf<Any>()
                q.drainTo(drained)
                drained.forEach { if (it is FlushCommand) it.done.countDown() }
            }
            storeQueue = null
            storeDir = null
            executor = storeExecutor
            storeExecutor = null
        }
        if (executor != null) runCatching { executor.shutdownNow() }
    }

    fun isStoreAttached(): Boolean = storeAttached

    fun restoreRecent(limit: Int = 200) {
        if (limit <= 0) return
        synchronized(storeLock) {
            if (!storeAttached) return
            val directory = storeDir?.absolutePath ?: return
            if (directory in restoredDirectories) return
            if (storeQueue?.offer(RestoreCommand(limit)) == true) restoredDirectories.add(directory)
        }
    }

    fun reset() {
        detachStore()
        synchronized(lock) { buffer.clear(); _entries.value = emptyList() }
        droppedLines.set(0)
        synchronized(rateLock) {
            rateWindowStart = 0L
            rateWindowCount = 0
        }
        sensitiveValues.clear()
        synchronized(storeLock) { restoredDirectories.clear() }
    }

    private fun sanitizeDetail(detail: String?): String? {
        if (detail.isNullOrBlank()) return null
        return sanitize(detail).take(MAX_DETAIL_CHARS)
    }

    private fun sanitize(value: String): String {
        var safe = value.take(16_384)
        sensitiveValues.sortedByDescending { it.length }.forEach { secret ->
            safe = safe.replace(secret, "[已隐藏]")
        }
        safe = CREDENTIAL_PATTERN.replace(safe) { it.groupValues[1] + "[已隐藏]" }
        safe = URL_PATTERN.replace(safe) { match ->
            runCatching {
                val uri = java.net.URI(match.value)
                "${uri.scheme}://${uri.host ?: "endpoint"}" + (if (uri.port >= 0) ":${uri.port}" else "") + "/…"
            }.getOrDefault("[地址已隐藏]")
        }
        safe = WINDOWS_PATH_PATTERN.replace(safe) { DiagnosticsLog.pathHint(it.value).orEmpty() }
        return PATH_PATTERN.replace(safe) { DiagnosticsLog.pathHint(it.value).orEmpty() }
    }

    private fun appendToMemory(entry: LogEntry) {
        val cap = verbosity.maxMemoryEntries
        if (cap <= 0) return
        synchronized(lock) {
            buffer.addLast(entry)
            while (buffer.size > cap) buffer.removeFirst()
            _entries.value = buffer.toList()
        }
    }

    private fun persist(entry: LogEntry) {
        if (!storeAttached) return
        if (entry.level == Level.INFO || entry.level == Level.DEBUG) {
            if (!allowLowPriority(entry.timeMillis)) return
        }
        val queue = storeQueue ?: return
        val line = try {
            encode(entry)
        } catch (_: Exception) {
            return
        }
        if (!queue.offer(line)) droppedLines.incrementAndGet()
    }

    private fun allowLowPriority(nowMillis: Long): Boolean = synchronized(rateLock) {
        if (nowMillis < rateWindowStart || nowMillis - rateWindowStart >= 1000L) {
            rateWindowStart = nowMillis
            rateWindowCount = 0
        }
        if (rateWindowCount >= infoRatePerSecond.coerceAtLeast(0)) return@synchronized false
        rateWindowCount++
        true
    }

    private fun encode(entry: LogEntry): String {
        val json = JSONObject()
            .put("t", entry.timeMillis)
            .put("l", entry.level.name)
            .put("c", entry.category.name)
            .put("m", entry.message)
        entry.detail?.let { json.put("d", it) }
        return json.toString()
    }

    private fun decode(line: String): LogEntry? {
        return try {
            val json = JSONObject(line)
            val level = Level.entries.firstOrNull { it.name == json.optString("l") } ?: return null
            val category = Category.entries.firstOrNull { it.name == json.optString("c") } ?: return null
            LogEntry(
                timeMillis = json.optLong("t"),
                level = level,
                category = category,
                message = sanitize(json.optString("m")).take(500),
                detail = if (json.has("d") && !json.isNull("d")) sanitizeDetail(json.optString("d")) else null,
            )
        } catch (_: Exception) {
            null
        }
    }

    private class FileSink {
        var file: File? = null
        var stream: Writer? = null
        var bytes: Long = 0L

        fun close() {
            runCatching { stream?.flush() }
            runCatching { stream?.close() }
            stream = null
        }
    }

    private object ClearCommand
    private class RestoreCommand(val limit: Int)
    private class FlushCommand(val done: CountDownLatch = CountDownLatch(1))

    private fun writerLoop(dir: File, queue: LinkedBlockingQueue<Any>) {
        val sink = FileSink()
        try {
            if (!dir.exists()) dir.mkdirs()
            while (true) {
                when (val item = queue.take()) {
                    is ClearCommand -> handleClear(dir, sink)
                    is RestoreCommand -> restoreFromDisk(dir, item.limit)
                    is FlushCommand -> { sink.stream?.flush(); item.done.countDown() }
                    is String -> appendLine(dir, sink, item)
                }
            }
        } catch (_: InterruptedException) {
            // detachStore 正常退出
        } catch (_: Exception) {
            // 目录不可写时退化为内存日志
        } finally {
            sink.close()
        }
    }

    private fun appendLine(dir: File, sink: FileSink, line: String) {
        val dropped = droppedLines.getAndSet(0)
        if (dropped > 0) {
            val notice = LogEntry(
                timeMillis = System.currentTimeMillis(),
                level = Level.WARN,
                category = Category.STORAGE,
                message = "日志写入队列已满，丢弃 $dropped 条",
            )
            appendToMemory(notice)
            runCatching { writeLine(dir, sink, encode(notice)) }
        }
        runCatching { writeLine(dir, sink, line) }
    }

    private fun writeLine(dir: File, sink: FileSink, line: String) {
        try {
            val today = File(dir, baseName(System.currentTimeMillis()))
            if (sink.file?.name != today.name) {
                sink.close()
                if (!dir.exists() && !dir.mkdirs()) return
                sink.file = today
                sink.bytes = today.length()
                pruneHistory(dir, today)
            }
            if (sink.stream == null) {
                sink.stream = FileOutputStream(today, true).bufferedWriter(Charsets.UTF_8)
                sink.bytes = today.length()
            }
            val payload = line.toByteArray(Charsets.UTF_8)
            val configuredMax = if (maxFileBytes == DEFAULT_MAX_FILE_BYTES && verbosity.fileBytesCap > 0L) {
                verbosity.fileBytesCap
            } else {
                maxFileBytes
            }
            val maxBytes = configuredMax.coerceAtLeast(MIN_WRITABLE_FILE_BYTES)
            if (sink.bytes > 0L && sink.bytes + payload.size + 1 > maxBytes) rotate(dir, sink)
            val stream = sink.stream ?: return
            stream.write(line)
            stream.write("\n")
            stream.flush()
            sink.bytes += payload.size + 1
        } catch (_: Exception) {
            sink.close()
        }
    }

    private fun rotate(dir: File, sink: FileSink) {
        val base = sink.file ?: return
        sink.close()
        val name = base.name
        val historyCap = verbosity.maxHistoryFiles.coerceAtLeast(1)
        val oldest = File(dir, historyName(name, historyCap))
        if (oldest.exists()) check(oldest.delete()) { "无法淘汰历史日志" }
        for (index in historyCap - 1 downTo 1) {
            val from = File(dir, historyName(name, index))
            if (from.exists()) Files.move(from.toPath(), File(dir, historyName(name, index + 1)).toPath(), REPLACE_EXISTING)
        }
        Files.move(base.toPath(), File(dir, historyName(name, 1)).toPath(), REPLACE_EXISTING)
        sink.bytes = 0L
        sink.stream = FileOutputStream(base, false).bufferedWriter(Charsets.UTF_8)
        pruneHistory(dir, base)
    }

    private fun pruneHistory(dir: File, current: File) {
        val candidates = dir.listFiles { file ->
            file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX) &&
                file.name != current.name
        } ?: return
        val historyCap = verbosity.maxHistoryFiles.coerceAtLeast(1)
        if (candidates.size <= historyCap) return
        candidates.sortedByDescending { it.lastModified() }
            .drop(historyCap)
            .forEach { it.delete() }
    }

    private fun handleClear(dir: File, sink: FileSink) {
        sink.close()
        sink.file = null
        sink.bytes = 0L
        droppedLines.set(0)
        runCatching {
            dir.listFiles { file ->
                file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
            }?.forEach { it.delete() }
        }
    }

    private fun restoreFromDisk(dir: File, limit: Int) {
        try {
            val newest = dir.listFiles { file ->
                file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
            }?.maxByOrNull { it.lastModified() } ?: return
            val lines = newest.bufferedReader(Charsets.UTF_8).use { reader -> reader.readLines() }
            if (lines.isEmpty()) return
            val restored = lines.takeLast(limit).mapNotNull { decode(it) }
            if (restored.isEmpty()) return
            synchronized(lock) {
                val merged = (restored + buffer).distinct().sortedBy { it.timeMillis }.takeLast(DiagnosticsLog.MAX_ENTRIES)
                buffer.clear()
                buffer.addAll(merged)
                _entries.value = buffer.toList()
            }
        } catch (_: Exception) {
            // 恢复失败静默退化
        }
    }

    private fun baseName(nowMillis: Long): String =
        FILE_PREFIX + dateStampFormat.format(Date(nowMillis)) + FILE_SUFFIX

    private fun historyName(base: String, index: Int): String =
        base.removeSuffix(FILE_SUFFIX) + "-" + index + FILE_SUFFIX

    companion object {
        const val DEFAULT_MAX_FILE_BYTES = 512L * 1024L
        const val DEFAULT_QUEUE_CAPACITY = 2000
        const val DEFAULT_INFO_RATE_PER_SECOND = 20
        private const val MAX_HISTORY_FILES = 3
        private const val MIN_WRITABLE_FILE_BYTES = 64L
        private const val STORE_SUBDIR = "diagnostics"
        private const val FILE_PREFIX = "diagnostics-"
        private const val FILE_SUFFIX = ".jsonl"
        private const val WRITER_THREAD_NAME = "noveltts-diagnostics-writer"
        private const val MAX_DETAIL_CHARS = 300

        private val PATH_PATTERN = Regex("""(/[\w.\-]+){2,}/?""")
        private val WINDOWS_PATH_PATTERN = Regex("""(?i)\b[A-Z]:\\(?:[^\\\r\n<>:"|?*]+\\)+[^\\\r\n<>:"|?*]*""")
        private val URL_PATTERN = Regex("""(?i)\b(?:https?|wss?)://[^\s"'<>\]\)]+""")
        private val CREDENTIAL_PATTERN = Regex("""(?i)(\b(?:[a-z_]*token|authorization|[a-z_]*license|api[-_]?key|secret|password|X-Token)\b["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|Bearer\s+[^\s,;]+|[^\s,;]+)""")
    }
}

/**
 * 进程级默认诊断日志入口。
 */
object DiagnosticsLog {
    const val MAX_ENTRIES: Int = 500

    private val defaultLogger = DiagnosticsLogger()

    val entriesFlow: StateFlow<List<LogEntry>> get() = defaultLogger.entriesFlow

    fun debug(category: Category, message: String, detail: String? = null) =
        defaultLogger.debug(category, message, detail)

    fun info(category: Category, message: String, detail: String? = null) =
        defaultLogger.info(category, message, detail)

    fun warn(category: Category, message: String, detail: String? = null) =
        defaultLogger.warn(category, message, detail)

    fun error(category: Category, message: String, detail: String? = null) =
        defaultLogger.error(category, message, detail)

    fun entries(): List<LogEntry> = defaultLogger.entries()

    fun setVerbosity(value: LogVerbosity) = defaultLogger.setVerbosity(value)

    fun verbosity(): LogVerbosity = defaultLogger.verbosity()

    fun registerSensitiveValue(value: String?) = defaultLogger.registerSensitiveValue(value)

    fun clear() = defaultLogger.clear()

    fun attachStore(dir: File) = defaultLogger.attachStore(dir)

    fun isStoreAttached(): Boolean = defaultLogger.isStoreAttached()

    fun restoreRecent(limit: Int = 200) = defaultLogger.restoreRecent(limit)

    internal fun reset() = defaultLogger.reset()

    fun textHint(text: String): String {
        val length = text.length
        if (length == 0) return "长度 0"
        return "长度 $length · 前缀哈希 ${text.take(12).sha256Hex(8)}"
    }

    fun pathHint(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val parts = path.replace('\\', '/').trimEnd('/')
            .split('/')
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return path
        return "…/" + parts.takeLast(2).joinToString("/")
    }
}
