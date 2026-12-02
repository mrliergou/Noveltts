package app.noveltts.data.online

import android.content.Context
import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.voicepack.PackInput
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

class OnlineServiceStore(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))
    private val file get() = File(directory, FILE)
    fun files(): List<File> = listOf(file, File(directory, "$FILE.bak"))

    fun fingerprint(): String = synchronized(CONFIGURATION_LOCK) {
        files().joinToString(":") { target ->
            if (!target.exists()) "missing" else {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                target.inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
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
        if (!file.exists()) emptyList() else try {
            file.inputStream().use { OnlineServiceJson.decode(PackInput.readBytes(it, OnlineServiceJson.MAX_BYTES.toLong()).toString(Charsets.UTF_8)) }
        } catch (e: Exception) { throw IllegalStateException("在线服务配置无法读取，原文件已保留，请从备份恢复", e) }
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
    }

    private fun write(services: List<OnlineService>, transaction: ((() -> Unit) -> Unit) = { it() }, backupCurrent: Boolean = true) {
        val text = OnlineServiceJson.encode(services)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建配置目录" }
        val pending = File.createTempFile("online-services-", ".tmp", directory)
        try {
            FileOutputStream(pending).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            check(OnlineServiceJson.decode(pending.readText()) == services)
            transaction {
                if (backupCurrent && file.exists()) Files.copy(file.toPath(), File(directory, "$FILE.bak").toPath(), REPLACE_EXISTING)
                try { Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
                catch (_: AtomicMoveNotSupportedException) { Files.move(pending.toPath(), file.toPath(), REPLACE_EXISTING) }
            }
        } finally { pending.delete() }
    }

    companion object {
        const val FILE = "online-services.json"
        fun merge(current: List<OnlineService>, incoming: List<OnlineService>, strategy: RuleImportStrategy): List<OnlineService> {
            OnlineServiceJson.encode(incoming)
            val restored = incoming.map { it.validate().copy(revision = UUID.randomUUID().toString()) }
            return when (strategy) {
                RuleImportStrategy.REPLACE_ALL -> restored
                RuleImportStrategy.SKIP -> current + restored.filter { candidate -> current.none { it.id == candidate.id } }
                RuleImportStrategy.OVERWRITE -> current.filter { old -> restored.none { it.id == old.id } } + restored
            }.also { OnlineServiceJson.encode(it) }
        }
    }
}
