package app.noveltts.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.noveltts.data.config.BgmFolder
import app.noveltts.data.config.BgmPlaylist
import app.noveltts.data.config.BgmPlaylistJson
import app.noveltts.data.config.BgmTrack

internal data class BgmImportResult(
    val tracks: List<BgmTrack>,
    val folder: BgmFolder? = null,
    val permissionGranted: Boolean,
    val warning: String? = null,
)

/**
 * 背景音乐 SAF（文件 / 文件夹）授权、扫描与权限校验工具。
 */
internal object BgmSafHelper {
    private const val MAX_SCAN_DEPTH = 4
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "wma", "mid", "midi",
    )

    fun importFiles(context: Context, uris: List<Uri>): BgmImportResult {
        if (uris.isEmpty()) return BgmImportResult(emptyList(), permissionGranted = true)
        val resolver = context.contentResolver
        var missingCount = 0
        val tracks = uris.map { uri ->
            val persisted = runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
            if (!persisted) missingCount++
            BgmTrack(
                uri = uri.toString(),
                displayName = queryDisplayName(context, uri),
            ).normalized()
        }
        val warning = if (missingCount > 0) {
            "有 $missingCount 个音乐文件未能保留持久读取权限，重启后可能无法播放，建议通过系统文件选择器重新授权"
        } else null
        return BgmImportResult(tracks = tracks, permissionGranted = missingCount == 0, warning = warning)
    }

    fun importFolder(context: Context, treeUri: Uri): BgmImportResult {
        val resolver = context.contentResolver
        val persisted = runCatching {
            resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        val folderName = queryTreeDisplayName(context, treeUri)
        val folder = BgmFolder(uri = treeUri.toString(), displayName = folderName).normalized()
        val tracks = runCatching { scanFolder(context, treeUri) }.getOrElse { error ->
            val detail = if (error is SecurityException) {
                "没有该文件夹的读取权限，请重新选择具体音乐子文件夹并点击允许访问"
            } else {
                "读取文件夹失败：${error.message ?: error.javaClass.simpleName}"
            }
            return BgmImportResult(emptyList(), folder = null, permissionGranted = false, warning = detail)
        }
        val warning = when {
            !persisted -> "未能保留文件夹的持久读取权限，请重新选择具体音乐子文件夹并点击允许访问"
            tracks.isEmpty() -> "所选文件夹「$folderName」中未找到音频文件"
            else -> null
        }
        return BgmImportResult(tracks = tracks, folder = folder, permissionGranted = persisted, warning = warning)
    }

    fun scanFolder(context: Context, treeUri: Uri, maxTracks: Int = BgmPlaylistJson.MAX_TRACKS): List<BgmTrack> {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val results = ArrayList<BgmTrack>()
        val treeText = treeUri.toString()
        scanDocumentNode(context, treeUri, rootDocId, treeText, depth = 0, maxTracks = maxTracks, out = results)
        return results
    }

    /** 返回缺少持久读取权限的曲目 URI 集合（文件夹来源的曲目检查其所属 treeUri）。 */
    fun missingPermissionUris(context: Context, playlist: BgmPlaylist): Set<String> {
        val persisted = runCatching {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .mapTo(HashSet()) { it.uri.toString() }
        }.getOrDefault(emptySet())
        val missing = LinkedHashSet<String>()
        for (track in playlist.tracks) {
            val requiredUri = track.treeUri ?: track.uri
            if (requiredUri !in persisted) {
                missing.add(track.uri)
            }
        }
        return missing
    }

    fun missingFolderUris(context: Context, playlist: BgmPlaylist): Set<String> {
        val persisted = runCatching {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .mapTo(HashSet()) { it.uri.toString() }
        }.getOrDefault(emptySet())
        return playlist.folders.mapNotNull { folder -> folder.uri.takeIf { it !in persisted } }.toSet()
    }

    private fun scanDocumentNode(
        context: Context,
        treeUri: Uri,
        documentId: String,
        treeText: String,
        depth: Int,
        maxTracks: Int,
        out: MutableList<BgmTrack>,
    ) {
        if (depth > MAX_SCAN_DEPTH || out.size >= maxTracks) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext() && out.size < maxTracks) {
                val childId = if (idCol >= 0) cursor.getString(idCol).orEmpty() else ""
                if (childId.isEmpty()) continue
                val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    scanDocumentNode(context, treeUri, childId, treeText, depth + 1, maxTracks, out)
                } else if (isAudioDocument(mime, name)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    out.add(
                        BgmTrack(
                            uri = docUri.toString(),
                            displayName = name.ifBlank { BgmTrack.fallbackDisplayName(docUri.toString()) },
                            treeUri = treeText,
                        ).normalized(),
                    )
                }
            }
        }
    }

    internal fun isAudioDocument(mimeType: String?, displayName: String?): Boolean {
        val mime = mimeType?.trim()?.lowercase().orEmpty()
        if (mime.startsWith("audio/")) return true
        val ext = displayName?.substringAfterLast('.', "")?.trim()?.lowercase().orEmpty()
        return ext.isNotEmpty() && ext in AUDIO_EXTENSIONS
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        }.getOrNull()
        return queried?.trim()?.takeIf { it.isNotEmpty() } ?: BgmTrack.fallbackDisplayName(uri.toString())
    }

    private fun queryTreeDisplayName(context: Context, treeUri: Uri): String {
        val docUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        }.getOrNull()
        if (docUri != null) {
            val queried = runCatching {
                context.contentResolver.query(
                    docUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { c ->
                    val idx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                }
            }.getOrNull()
            if (!queried.isNullOrBlank()) return queried.trim()
        }
        return BgmTrack.fallbackDisplayName(treeUri.toString())
    }
}
