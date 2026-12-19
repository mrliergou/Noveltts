package app.noveltts.engine

import java.io.File
import java.nio.file.Files

internal const val MIB = 1024L * 1024L

/** 文件名会在轮转时改变。快照指向同一分片，读取长度固定在打开历史的时刻。 */
internal class LogSegment(var file: File, var bytes: Long = file.length()) {
    private var removed = false

    @Synchronized fun rename(target: File) {
        Files.move(file.toPath(), target.toPath())
        file = target
    }

    @Synchronized fun delete(): Boolean {
        removed = file.delete() || !file.exists()
        return removed
    }

    fun lines(length: Long): List<String> {
        val stream = synchronized(this) {
            check(!removed) { "历史日志已过期，请重新打开历史" }
            file.inputStream()
        }
        return stream.use { input ->
            check(length <= MIB) { "日志分片过大" }
            val data = ByteArray(length.toInt())
            var offset = 0
            while (offset < data.size) {
                val count = input.read(data, offset, data.size - offset)
                check(count > 0) { "日志文件已变更，请重新打开历史" }
                offset += count
            }
            data.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList().asReversed()
        }
    }
}

internal data class LogCursor(val fileIndex: Int = 0, val lineIndex: Int = 0)
internal data class LogPageResult(val entries: List<LogEntry>, val next: LogCursor?)

internal class LogHistory(
    private val files: List<Pair<LogSegment, Long>>,
    private val decode: (String) -> LogEntry?,
) {
    // 读取和解码在调用方的 IO 线程完成，不占用写入队列。
    private fun records(start: LogCursor) = sequence {
        for (index in start.fileIndex until files.size) {
            val (segment, length) = files[index]
            val lines = segment.lines(length)
            val first = if (index == start.fileIndex) start.lineIndex else 0
            for (line in first until lines.size) {
                val entry = decode(lines[line]) ?: continue
                yield(LogCursor(index, line) to entry)
            }
        }
    }

    fun entries(): Sequence<LogEntry> = records(LogCursor()).map { it.second }

    fun page(start: LogCursor, accepts: (LogEntry) -> Boolean): LogPageResult {
        val entries = ArrayList<LogEntry>(500)
        for ((cursor, entry) in records(start)) {
            if (!accepts(entry)) continue
            if (entries.size == 500) return LogPageResult(entries, cursor)
            entries.add(entry)
        }
        return LogPageResult(entries, null)
    }
}

/** 仅由诊断日志写线程维护，分片按从新到旧排列。 */
internal class LogFiles(private val dir: File) {
    private val segments = mutableListOf<LogSegment>()
    var bytes = 0L
        private set

    init {
        val pattern = Regex("""diagnostics-(\d{8})(?:-(\d+))?\.jsonl""")
        dir.listFiles().orEmpty().mapNotNull { file ->
            val match = pattern.matchEntire(file.name) ?: return@mapNotNull null
            if (!file.isFile) return@mapNotNull null
            file to match.groupValues
        }.sortedWith(compareByDescending<Pair<File, List<String>>> { it.second[1] }
            .thenBy { it.second[2].toIntOrNull() ?: 0 })
            .forEach { (file, _) -> segments.add(LogSegment(file)) }
        bytes = segments.sumOf { it.bytes }
    }

    fun snapshot(decode: (String) -> LogEntry?) = LogHistory(segments.map { it to it.bytes }, decode)

    fun active(file: File): LogSegment {
        val current = segments.firstOrNull { it.file == file } ?: LogSegment(file, 0L)
        segments.remove(current)
        segments.add(0, current)
        return current
    }

    fun rotate(base: File): LogSegment {
        val prefix = base.nameWithoutExtension
        val today = segments.filter { it.file == base || it.file.name.startsWith("$prefix-") }
        for (index in today.indices.reversed()) {
            val target = File(dir, "$prefix-${index + 1}.jsonl")
            if (today[index].file != target) today[index].rename(target)
        }
        return active(base)
    }

    fun appended(segment: LogSegment, size: Int) {
        segment.bytes += size
        bytes += size
    }

    fun trim(limit: Long, keep: LogSegment? = null) {
        while (segments.isNotEmpty() && (bytes > limit || limit == 0L)) {
            val oldest = segments.last()
            if (oldest === keep || !oldest.delete()) break
            bytes -= oldest.bytes
            segments.removeAt(segments.lastIndex)
        }
    }
}
