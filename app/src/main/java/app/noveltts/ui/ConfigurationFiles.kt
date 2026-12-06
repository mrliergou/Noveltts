package app.noveltts.ui

import android.app.Application
import android.net.Uri
import app.noveltts.data.backup.BackupManager
import app.noveltts.data.config.RulesImport

internal class ConfigurationFiles(private val application: Application) {
    fun readBackupText(uri: Uri): String {
        val resolver = application.contentResolver
        val stream = resolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        return stream.use { BackupManager.readText(it) }
    }

    fun readImportText(uri: Uri): String {
        val resolver = application.contentResolver
        val stream = resolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        return stream.use { RulesImport.readText(it) }
    }

    fun writeJsonTo(uri: Uri, json: String) {
        val resolver = application.contentResolver
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IllegalStateException("无法写入所选文件")
        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
    }
}
