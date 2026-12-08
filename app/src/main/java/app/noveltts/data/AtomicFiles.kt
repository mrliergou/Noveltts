package app.noveltts.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * 统一的原子文件写入：同目录临时文件 -> fsync -> 可选保留 .bak -> 原子替换。
 */
internal object AtomicFiles {
    fun writeText(
        target: File,
        text: String,
        backupFile: File? = null,
        transaction: ((() -> Unit) -> Unit) = { it() },
    ) = writeBytes(target, text.toByteArray(Charsets.UTF_8), backupFile, transaction)

    fun writeBytes(
        target: File,
        bytes: ByteArray,
        backupFile: File? = null,
        transaction: ((() -> Unit) -> Unit) = { it() },
    ) {
        val dir = target.parentFile ?: error("目标文件缺少父目录：${target.path}")
        check(dir.isDirectory || dir.mkdirs()) { "无法创建目录：${dir.name}" }
        val temp = File.createTempFile("${target.name}.", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            transaction {
                if (backupFile != null && target.exists()) {
                    Files.copy(target.toPath(), backupFile.toPath(), REPLACE_EXISTING)
                }
                moveAtomically(temp, target)
            }
        } finally {
            temp.delete()
        }
    }

    fun moveAtomically(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), REPLACE_EXISTING)
        }
    }
}
