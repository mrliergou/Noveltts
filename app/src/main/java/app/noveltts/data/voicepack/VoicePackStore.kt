package app.noveltts.data.voicepack

import android.content.Context
import android.util.Log
import app.noveltts.data.stringOrDefault
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

internal class PackUpdateCancelled : IOException("已取消更新，旧语音包保持不变")

/** 计算文件 SHA-256（小写十六进制）。 */
internal fun File.sha256(): String = inputStream().use { stream ->
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
    }
    digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * 语音包的本地仓库。
 *
 * 同时支持原版 zip（config.yaml + engines.yaml）和旧版 pack.json。安装采用
 * 临时目录 + 解析校验 + 旧目录备份替换，任何一步失败都保留已安装版本。
 */
class VoicePackStore(context: Context) {
    private val appContext = context.applicationContext
    private val root: File = File(appContext.filesDir, DIR).apply { mkdirs() }

    init {
        synchronized(INSTALL_LOCK) {
            if (preparedRoots.add(root.canonicalPath)) PackInstallRecovery.recover(root) { directory ->
                runCatching { readPack(directory) }.isSuccess
            }
        }
    }

    fun installed(): List<VoicePack> = synchronized(INSTALL_LOCK) {
        val dirs = root.listFiles { file -> file.isDirectory && VoicePack.isValidId(file.name) }
            ?: return emptyList()
        return dirs.mapNotNull { dir ->
            runCatching { readPack(dir) }
                .onFailure { Log.w(TAG, "跳过损坏的语音包 ${dir.name}: ${it.message}") }
                .getOrNull()
        }.sortedWith(compareByDescending<VoicePack> { it.installedAt }.thenBy { it.name })
    }

    fun problems(): List<String> = synchronized(INSTALL_LOCK) { root.listFiles { file -> file.isDirectory && VoicePack.isValidId(file.name) }
        .orEmpty().mapNotNull { directory ->
            runCatching { readPack(directory) }.exceptionOrNull()?.let { "${directory.name}：${it.message ?: "清单损坏"}；请重新导入同 ID 语音包恢复" }
        } + root.listFiles { file -> file.isDirectory && file.name.startsWith(".backup-") }.orEmpty()
            .map { "${it.name}：保留了安装恢复副本，请导出诊断并检查原语音包" } }

    fun find(id: String): VoicePack? = installed().firstOrNull { it.id == id }

    internal fun matchesRevision(id: String, expected: String): Boolean {
        if (!VoicePack.isValidId(id)) return false
        return synchronized(INSTALL_LOCK) {
            val dir = directoryOf(id)
            if (!dir.isDirectory) return@synchronized false
            val revision = readMetadata(dir)?.optString("contentRevision").orEmpty()
            (revision.ifBlank { readPack(dir).contentRevision }) == expected
        }
    }

    fun directoryOf(id: String): File = File(root, id)

    fun delete(id: String): Boolean {
        if (!VoicePack.isValidId(id)) return false
        return synchronized(INSTALL_LOCK) {
            val directory = File(root, id)
            val connection = runCatching { readPack(directory).connection }.getOrNull()
            directory.deleteRecursively().also { removed ->
                if (removed) {
                    if (connection != null && connection.auth != "none") OnlineAccounts(appContext).save(id, connection, null)
                    OnlineVoiceAccess.clear(id)
                    VoicePackEvents.invalidate()
                }
            }
        }
    }

    /** 从任意 zip 字节流安装。校验 sha256（若提供），失败抛 [IOException]。 */
    fun install(input: InputStream, expectedSha256: String?, sourceUrl: String?,
        approveUpdate: ((VoicePack, VoicePack) -> Boolean)? = null): VoicePack {
        val work = File(root, TEMP_PREFIX + UUID.randomUUID())
        if (!work.mkdirs()) throw IOException("无法创建语音包临时目录")
        val zipFile = File(work, "pack.zip")
        try {
            FileOutputStream(zipFile).use { out -> input.use { PackInput.copy(it, out, PackInput.MAX_ARCHIVE_BYTES) } }
            if (zipFile.length() == 0L) throw IOException("下载到的语音包为空")

            if (root.usableSpace in 1 until zipFile.length() * 3) {
                throw IOException("可用存储空间不足")
            }
            val actual = zipFile.sha256()
            if (expectedSha256 != null) {
                if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                    throw IOException("语音包校验失败：期望 $expectedSha256，实际 $actual")
                }
            }

            val payload = File(work, "payload").apply { mkdirs() }
            unzip(zipFile, payload)
            val detected = detect(payload, sourceUrl)
            val installedAt = System.currentTimeMillis()
            val pack = detected.copy(
                installedAt = installedAt,
                contentRevision = actual,
                sourceUrl = sourceUrl ?: detected.sourceUrl,
            )
            writeMetadata(payload, pack)

            val target = File(root, pack.id)
            val existed = target.isDirectory
            val previous = if (existed) runCatching { readPack(target) }.getOrNull() else null
            if (previous != null && (pack.format == VoicePackFormat.ONLINE_YAML || previous.format == VoicePackFormat.ONLINE_YAML)) {
                require(previous.format == pack.format) { "包 ID 已被另一种格式使用，请选择新的 packId" }
                require(pack.engines.single().code == previous.engines.single().code &&
                    pack.connection?.origin == previous.connection?.origin && pack.connection?.auth == previous.connection?.auth &&
                    pack.connection?.device == previous.connection?.device) {
                    "提供商、来源或授权方式已变化，请使用新的 packId"
                }
                require(pack.version.toInt() > previous.version.toInt() ||
                    (pack.version == previous.version && actual == previous.contentRevision)) { "内容变化时请递增 revision" }
            }
            val previousStamp = target.lastModified()
            val previousMetadata = if (existed) runCatching { readMetadata(target)?.toString() }.getOrNull() else null
            if (existed && approveUpdate != null && !approveUpdate(pack,
                    previous ?: VoicePack(pack.id, pack.name, version = "损坏/未知")))
                throw PackUpdateCancelled()
            synchronized(INSTALL_LOCK) {
                val current = if (target.isDirectory) runCatching { readPack(target) }.getOrNull() else null
                if (target.isDirectory != existed || target.lastModified() != previousStamp ||
                    (existed && runCatching { readMetadata(target)?.toString() }.getOrNull() != previousMetadata) ||
                    (previous != null && (current == null || current.contentRevision != previous.contentRevision || current.installedAt != previous.installedAt)))
                    throw IOException("确认期间语音包已变化，请重新导入并核对")
                val backup = File(root, ".backup-${pack.id}-${UUID.randomUUID()}")
                if (target.exists() && !target.renameTo(backup)) throw IOException("无法备份已安装的语音包 ${pack.id}")
                if (!payload.renameTo(target)) {
                    if (backup.exists() && !backup.renameTo(target))
                        throw IOException("安装 ${pack.id} 失败且无法回滚；旧包保留在 ${backup.name}，重启后将重试恢复")
                    throw IOException("安装 ${pack.id} 失败")
                }
                if (backup.exists() && !backup.deleteRecursively())
                    DiagnosticsLog.warn(Category.PACK, "旧语音包备份清理未完成，将在下次启动重试")
                VoicePackEvents.invalidate()
                DiagnosticsLog.info(Category.PACK, "音色包导入成功：${pack.name}", "包 ${pack.id} · 格式 ${pack.format} · ${pack.voices.size} 个音色")
                Log.i(TAG, "installed ${pack.format} pack ${pack.id} (${pack.voices.size} voices)")
                return pack
            }
        } catch (cancelled: PackUpdateCancelled) {
            throw cancelled
        } catch (error: Exception) {
            DiagnosticsLog.error(Category.PACK, "音色包导入失败", error.message?.take(200))
            throw error
        } finally {
            work.deleteRecursively()
        }
    }

    private fun detect(payload: File, sourceUrl: String?): VoicePack = when {
        File(payload, OnlinePack.FILE).isFile -> {
            require(!File(payload, LEGACY_MANIFEST).exists() && !File(payload, OriginalPackParser.CONFIG_NAME).exists() &&
                !File(payload, OriginalPackParser.ENGINES_NAME).exists()) { "online.yaml 必须是唯一包清单" }
            OnlinePack.parse(PackInput.readFile(File(payload, OnlinePack.FILE)).toString(Charsets.UTF_8))
        }
        OriginalPackParser.isOriginalPack(payload) ->
            OriginalPackParser.parse(payload, sourceUrl)
        File(payload, LEGACY_MANIFEST).isFile ->
            VoicePack.fromJson(PackInput.readJson(File(payload, LEGACY_MANIFEST))).copy(format = VoicePackFormat.LEGACY_JSON)
        else -> throw IOException("缺少 online.yaml、原版双清单或 pack.json")
    }

    private fun readPack(dir: File): VoicePack {
        val metadata = readMetadata(dir)
        val pack = when {
            File(dir, OnlinePack.FILE).isFile -> OnlinePack.parse(PackInput.readFile(File(dir, OnlinePack.FILE)).toString(Charsets.UTF_8)).also {
                require(it.id == metadata?.stringOrDefault("id") || metadata == null) { "包身份与安装记录不一致" }
            }
            OriginalPackParser.isOriginalPack(dir) -> OriginalPackParser.parse(
                directory = dir,
                sourceUrl = metadata?.stringOrDefault("sourceUrl")?.takeIf { it.isNotBlank() },
                installedAt = metadata?.optLong("installedAt", dir.lastModified()) ?: dir.lastModified(),
            )
            File(dir, LEGACY_MANIFEST).isFile ->
                VoicePack.fromJson(PackInput.readJson(File(dir, LEGACY_MANIFEST))).copy(format = VoicePackFormat.LEGACY_JSON)
            else -> throw IOException("缺少可识别的语音包清单")
        }
        return pack.copy(
            contentRevision = metadata?.stringOrDefault("contentRevision")?.takeIf { it.isNotBlank() }
                ?: "legacy:${pack.version}:${metadata?.optLong("installedAt", pack.installedAt) ?: pack.installedAt}",
            installedAt = metadata?.optLong("installedAt", pack.installedAt) ?: pack.installedAt,
            sourceUrl = metadata?.stringOrDefault("sourceUrl")?.takeIf { it.isNotBlank() } ?: pack.sourceUrl,
        )
    }

    private fun writeMetadata(payload: File, pack: VoicePack) {
        val json = JSONObject().apply {
            put("schema", METADATA_SCHEMA)
            put("id", pack.id)
            put("format", pack.format.name)
            put("installedAt", pack.installedAt)
            put("contentRevision", pack.contentRevision)
            pack.sourceUrl?.let { put("sourceUrl", it) }
            put("engines", pack.engines.joinToString(",") { it.code })
        }
        File(payload, METADATA).writeText(json.toString(2))
    }

    private fun readMetadata(dir: File): JSONObject? {
        val file = File(dir, METADATA)
        if (!file.isFile) return null
        return runCatching { PackInput.readJson(file) }
            .onFailure { Log.w(TAG, "读取 ${dir.name}/$METADATA 失败", it) }
            .getOrNull()
    }

    private fun unzip(zipFile: File, dest: File) {
        val destPath = dest.canonicalPath + File.separator
        var entries = 0
        var totalBytes = 0L
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                if (entries > MAX_ENTRIES) throw IOException("语音包文件过多（上限 $MAX_ENTRIES）")
                val name = entry.name
                val ignored = name.startsWith("__MACOSX") || name.endsWith(".DS_Store")
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                    throw IOException("语音包包含非法路径：$name")
                }
                val out = File(dest, name)
                if (!out.canonicalPath.startsWith(destPath)) {
                    throw IOException("语音包包含越界路径：$name")
                }
                PackInput.checkLength(entry.size, MAX_UNCOMPRESSED_BYTES - totalBytes)
                val fileOut = when {
                    ignored -> null
                    entry.isDirectory -> { out.mkdirs(); null }
                    else -> { out.parentFile?.mkdirs(); FileOutputStream(out) }
                }
                fileOut.use {
                    totalBytes += PackInput.copy(zip, it, MAX_UNCOMPRESSED_BYTES - totalBytes)
                }
                zip.closeEntry()
            }
        }
        if (entries == 0) throw IOException("语音包为空")
    }

    private companion object {
        private val INSTALL_LOCK = Any()
        private val preparedRoots = HashSet<String>()
        const val TAG = "VoicePackStore"
        const val DIR = "voicepacks"
        const val LEGACY_MANIFEST = "pack.json"
        const val METADATA = "installed.json"
        const val METADATA_SCHEMA = 1
        const val TEMP_PREFIX = ".tmp-"
        const val MAX_ENTRIES = 5_000

        const val MAX_UNCOMPRESSED_BYTES = 1_610_612_736L
    }
}
