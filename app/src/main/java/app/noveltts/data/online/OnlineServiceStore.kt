package app.noveltts.data.online

import android.content.Context
import app.noveltts.data.AtomicFiles
import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.voicepack.PackInput
import app.noveltts.data.voicepack.VoiceCurationPatch
import app.noveltts.domain.sha256Hex
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.CRC32

class OnlineServiceStore(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))
    private val file get() = File(directory, FILE)
    fun files(): List<File> = listOf(file, File(directory, "$FILE.bak"))

    fun fingerprint(): String = synchronized(CONFIGURATION_LOCK) {
        files().joinToString(":") { target ->
            if (!target.exists()) "missing" else target.sha256Hex()
        }
    }

    /** Invoked within the application's restore journal, without importing credentials. */
    fun restore(incoming: List<OnlineService>, strategy: RuleImportStrategy, expectedFingerprint: String?, repairCorrupt: Boolean) =
        synchronized(CONFIGURATION_LOCK) {
            check(fingerprint() == expectedFingerprint) { "在线服务配置已变化，请重新预览备份" }
            val current = runCatching { load() }
            check(current.isSuccess || repairCorrupt) { "在线服务配置无法读取，请先确认使用备份修复" }
            val merged = merge(current.getOrDefault(emptyList()), incoming, strategy)
            if (current.isFailure && file.exists()) Files.copy(file.toPath(), File(directory, "$FILE.before-recovery-${UUID.randomUUID()}").toPath())
            write(merged, backupCurrent = current.isSuccess)
        }

    fun load(): List<OnlineService> = synchronized(CONFIGURATION_LOCK) {
        val target = file
        val key = target.canonicalPath
        if (!target.exists()) {
            cache.remove(key)
            emptyList()
        } else try {
            val bytes = target.inputStream().use { PackInput.readBytes(it, OnlineServiceJson.MAX_BYTES.toLong()) }
            val stamp = ServiceFileStamp(bytes.size, target.lastModified(), CRC32().apply { update(bytes) }.value)
            val cached = cache[key]
            if (cached != null && cached.stamp == stamp) return@synchronized cached.value
            val decoded = OnlineServiceJson.decode(bytes.toString(Charsets.UTF_8))
            if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
            cache[key] = CachedServices(stamp, decoded)
            decoded
        } catch (e: Exception) {
            cache.remove(key)
            throw IllegalStateException("在线服务配置无法读取，原文件已保留，请从备份恢复", e)
        }
    }

    fun current(id: String, revision: String): Boolean = runCatching {
        load().any { it.id == id && it.revision == revision && it.enabled }
    }.getOrDefault(false)

    fun save(draft: OnlineService, expectedRevision: String?, transaction: ((() -> Unit) -> Unit) = { it() }): OnlineService =
        synchronized(CONFIGURATION_LOCK) {
            val services = load()
            val old = services.firstOrNull { it.id == draft.id }
            check(old?.revision == expectedRevision) { "服务已被修改或删除，请重新打开后编辑" }
            val saved = draft.validate().copy(revision = UUID.randomUUID().toString())
            write(services.filterNot { it.id == saved.id } + saved, transaction)
            saved
        }

    fun delete(expected: OnlineService, transaction: ((() -> Unit) -> Unit) = { it() }) = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        check(current.firstOrNull { it.id == expected.id }?.revision == expected.revision) { "服务已被修改或删除，请刷新" }
        write(current.filterNot { it.id == expected.id }, transaction)
        OnlineBudgetGuard.invalidate(expected.id)
    }

    internal fun validateCuration(patchesByServiceId: Map<String, Map<String, VoiceCurationPatch>>) = synchronized(CONFIGURATION_LOCK) {
        val (updated, _) = curated(load(), patchesByServiceId)
        OnlineServiceJson.encode(updated)
        Unit
    }

    internal fun curateVoices(patchesByServiceId: Map<String, Map<String, VoiceCurationPatch>>): Int = synchronized(CONFIGURATION_LOCK) {
        if (patchesByServiceId.isEmpty()) return@synchronized 0
        val current = load()
        val (updated, changed) = curated(current, patchesByServiceId)
        if (changed > 0) write(updated)
        changed
    }

    private fun curated(
        current: List<OnlineService>,
        patchesByServiceId: Map<String, Map<String, VoiceCurationPatch>>,
    ): Pair<List<OnlineService>, Int> {
        val byId = current.associateBy { it.id }
        require(patchesByServiceId.keys.all { it in byId }) { "在线服务已变化，请刷新后重试整理" }
        patchesByServiceId.forEach { (serviceId, patches) ->
            val service = byId.getValue(serviceId)
            require(patches.keys.all { id -> service.voices.any { it.id == id } }) { "在线音色已变化，请刷新后重试整理" }
        }
        var changed = 0
        val updated = current.map { service ->
            val patches = patchesByServiceId[service.id].orEmpty()
            if (patches.isEmpty()) return@map service
            var serviceChanged = false
            val voices = service.voices.map voiceMap@ { voice ->
                val patch = patches[voice.id] ?: return@voiceMap voice
                val next = voice.copy(
                    enabled = patch.enabled ?: voice.enabled,
                    favorite = patch.favorite ?: voice.favorite,
                    gender = patch.gender ?: voice.gender,
                )
                if (next != voice) {
                    serviceChanged = true
                    changed++
                }
                next
            }
            if (!serviceChanged) service else service.copy(voices = voices, revision = UUID.randomUUID().toString()).validate()
        }
        return updated to changed
    }

    private fun write(services: List<OnlineService>, transaction: ((() -> Unit) -> Unit) = { it() }, backupCurrent: Boolean = true) {
        val text = OnlineServiceJson.encode(services)
        val key = file.canonicalPath
        cache.remove(key)
        AtomicFiles.writeText(
            target = file,
            text = text,
            backupFile = if (backupCurrent) File(directory, "$FILE.bak") else null,
            transaction = transaction,
        )
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (file.exists()) {
            cache[key] = CachedServices(ServiceFileStamp(bytes.size, file.lastModified(), CRC32().apply { update(bytes) }.value), services)
        }
    }

    private data class ServiceFileStamp(val length: Int, val lastModified: Long, val crc32: Long)
    private data class CachedServices(val stamp: ServiceFileStamp, val value: List<OnlineService>)

    companion object {
        const val FILE = "online-services.json"
        private const val MAX_CACHE_ENTRIES = 16
        private val cache = HashMap<String, CachedServices>()
        fun merge(current: List<OnlineService>, incoming: List<OnlineService>, strategy: RuleImportStrategy): List<OnlineService> {
            val restored = incoming.map { it.validate().copy(revision = UUID.randomUUID().toString()) }
            val merged = when (strategy) {
                RuleImportStrategy.REPLACE_ALL -> restored
                RuleImportStrategy.SKIP -> current + restored.filter { candidate -> current.none { it.id == candidate.id } }
                RuleImportStrategy.OVERWRITE -> current.filter { old -> restored.none { it.id == old.id } } + restored
            }
            require(merged.size <= 32 && merged.map { it.id }.distinct().size == merged.size) { "在线服务数量超限或 ID 重复" }
            return merged
        }
    }
}
