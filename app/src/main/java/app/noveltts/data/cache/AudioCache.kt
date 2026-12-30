package app.noveltts.data.cache

import app.noveltts.data.AtomicFiles
import app.noveltts.domain.sha256Hex
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

data class CacheMetrics(val hits: Long = 0, val misses: Long = 0)

class CacheReadLease internal constructor(
    val file: File, val input: InputStream, private val protection: AutoCloseable,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try { input.close() } finally { protection.close() }
        }
    }
}

/** PCM16 cache. All instances and manual cleanup share protection for active files. */
class AudioCache(
    val dir: File, @Volatile var maxBytes: Long, @Volatile var enabled: Boolean = true,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = ActiveAudioFiles.lock
    private val pending = mutableMapOf<File, AutoCloseable>()
    private val rootKey = dir.canonicalPath

    fun lookup(key: String): File? = synchronized(lock) {
        val file = fileFor(key)
        val size = file.length()
        val root = rootKey
        val previous = metrics[root] ?: CacheMetrics()
        if (file.isFile && size > 0L && size % 2 == 0L) {
            metrics[root] = previous.copy(hits = previous.hits + 1)
            file.setLastModified(System.currentTimeMillis())
            file
        } else {
            metrics[root] = previous.copy(misses = previous.misses + 1)
            ActiveAudioFiles.deleteIfIdle(file)
            null
        }
    }

    /** 仅用于排队前的完整性初筛。实际读取仍需租约，未采用的探测不计入命中率。 */
    internal fun hasEntry(key: String): Boolean = fileFor(key).isFile

    fun acquireRead(key: String): CacheReadLease? = synchronized(lock) {
        val file = lookup(key) ?: return@synchronized null
        val protection = ActiveAudioFiles.protect(file)
        try { CacheReadLease(file, FileInputStream(file), protection) }
        catch (_: Exception) { protection.close(); null }
    }

    fun beginWrite(key: String): File = synchronized(lock) {
        require(key.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "缓存键格式无效" }
        check(dir.isDirectory || dir.mkdirs()) { "无法创建音频缓存目录" }
        val tmp = File.createTempFile("$key-cache-", ".tmp", dir)
        pending[tmp] = ActiveAudioFiles.protect(tmp)
        tmp
    }

    fun commitWrite(tmp: File, key: String): Boolean = synchronized(lock) {
        val protection = pending.remove(tmp) ?: return@synchronized false
        try {
            if (!enabled || tmp.length() <= 0L || tmp.length() % 2L != 0L) return@synchronized false
            val target = fileFor(key)
            val growth = (tmp.length() - target.length()).coerceAtLeast(0L)
            // Preserve an existing reader's file; two complete writers may safely share the first result.
            if (ActiveAudioFiles.isProtected(target)) return@synchronized false
            val committed = runCatching { AtomicFiles.moveAtomically(tmp, target) }.isSuccess
            if (committed) {
                val state = trimStates.getOrPut(rootKey) { TrimState() }
                // Keep a conservative count across every cache instance; deletion only overestimates it.
                state.bytes = state.bytes?.let { it + growth }
            }
            committed
        } finally { protection.close(); if (tmp.exists()) tmp.delete() }
    }

    fun abortWrite(tmp: File) = synchronized(lock) {
        pending.remove(tmp)?.close()
        ActiveAudioFiles.deleteIfIdle(tmp)
        Unit
    }

    fun invalidate(key: String): Boolean = ActiveAudioFiles.deleteIfIdle(fileFor(key))
    fun totalBytes(): Long = synchronized(lock) { cacheFiles().sumOf { it.length() } }

    fun evictIfNeeded(force: Boolean = true) = synchronized(lock) {
        val now = nowMillis()
        val limit = maxBytes.coerceAtLeast(0L)
        val state = trimStates.getOrPut(rootKey) { TrimState() }
        val previousScan = state.scannedAt
        if (!force && previousScan != null && now - previousScan < RESCAN_INTERVAL_MILLIS &&
            state.bytes?.let { it <= limit } == true) return@synchronized
        val files = cacheFiles().map { EvictionEntry(it, it.length(), it.lastModified()) }
        var bytes = files.sumOf { it.bytes }
        if (bytes > limit) {
            // 超过上限时批量清理至 85% 低水位，为后续写入留出缓冲空间，避免满载态每写必全扫。
            val target = evictionTargetBytes(limit)
            for (entry in files.sortedWith(compareBy({ it.modified }, { it.file.name }))) {
                if (bytes <= target) break
                if (ActiveAudioFiles.deleteIfIdle(entry.file)) bytes -= entry.bytes
            }
        }
        state.scannedAt = now
        state.bytes = bytes
    }

    private fun fileFor(key: String): File {
        require(key.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "缓存键格式无效" }
        return File(dir, "$key.pcm")
    }
    private fun cacheFiles(): List<File> = buildList {
        fun collect(directory: File) {
            directory.listFiles()?.forEach { file ->
                if (file.isDirectory) {
                    if (file.name.lowercase() !in setOf("voicepacks", "spool")) collect(file)
                } else if (file.extension.lowercase() in setOf("pcm", "tmp") &&
                    !(file.extension == "tmp" && ActiveAudioFiles.isProtected(file))) add(file)
            }
        }
        collect(dir)
    }

    companion object {
        const val DIR_NAME = "audiocache"
        internal const val RESCAN_INTERVAL_MILLIS = 5 * 60_000L
        internal const val EVICT_TARGET_PERCENT = 85L
        internal fun evictionTargetBytes(limit: Long): Long {
            val safe = limit.coerceAtLeast(0L)
            return (safe / 100L) * EVICT_TARGET_PERCENT + ((safe % 100L) * EVICT_TARGET_PERCENT) / 100L
        }
        private data class TrimState(var bytes: Long? = null, var scannedAt: Long? = null)
        private data class EvictionEntry(val file: File, val bytes: Long, val modified: Long)
        private val trimStates = mutableMapOf<String, TrimState>()
        private val metrics = mutableMapOf<String, CacheMetrics>()
        fun metrics(dir: File): CacheMetrics = synchronized(ActiveAudioFiles.lock) {
            metrics[dir.canonicalPath] ?: CacheMetrics()
        }
    }
}

internal fun cacheKey(voice: String, rate: Int, pitch: Int, volume: Int, text: String, revision: String = ""): String {
    // Length prefixes avoid ambiguous boundaries even when a field contains NUL.
    val payload = listOf("pcm24-v2", revision, voice, rate.toString(), pitch.toString(), volume.toString(), text)
        .joinToString("") { "${it.length}:$it" }
    return payload.sha256Hex()
}
