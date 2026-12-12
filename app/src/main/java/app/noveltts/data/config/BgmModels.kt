package app.noveltts.data.config

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** 背景音乐播放模式。 */
enum class BgmPlayMode(val label: String) {
    SEQUENTIAL("顺序播放"),
    SHUFFLE("随机播放"),
    SINGLE_LOOP("单曲循环");

    companion object {
        val DEFAULT: BgmPlayMode = SEQUENTIAL

        fun fromStorage(raw: String?): BgmPlayMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/** 单首背景音乐曲目；支持独立相对音量（0..200%，默认 100%）。 */
data class BgmTrack(
    val id: String = UUID.randomUUID().toString(),
    val uri: String,
    val displayName: String,
    val volumePercent: Int = DEFAULT_VOLUME_PERCENT,
    val treeUri: String? = null,
) {
    fun normalized(): BgmTrack = copy(
        id = id.trim().ifEmpty { UUID.randomUUID().toString() },
        uri = uri.trim(),
        displayName = displayName.trim().ifEmpty { fallbackDisplayName(uri) },
        volumePercent = volumePercent.coerceIn(VOLUME_RANGE),
        treeUri = treeUri?.trim()?.takeIf { it.isNotEmpty() },
    )

    companion object {
        const val DEFAULT_VOLUME_PERCENT = 100
        val VOLUME_RANGE: IntRange = 0..200

        fun fallbackDisplayName(uri: String): String {
            val trimmed = uri.trim()
            if (trimmed.isEmpty()) return "未命名音频"
            val decoded = runCatching { java.net.URLDecoder.decode(trimmed, "UTF-8") }.getOrDefault(trimmed)
            val tail = decoded.substringAfterLast('/').substringAfterLast(':').trim()
            return tail.ifEmpty { trimmed.takeLast(24) }
        }
    }
}

/** 已授权的背景音乐文件夹（SAF Document Tree）。 */
data class BgmFolder(
    val uri: String,
    val displayName: String,
) {
    fun normalized(): BgmFolder = copy(
        uri = uri.trim(),
        displayName = displayName.trim().ifEmpty { BgmTrack.fallbackDisplayName(uri) },
    )
}

/** 背景音乐歌单配置。 */
data class BgmPlaylist(
    val tracks: List<BgmTrack> = emptyList(),
    val folders: List<BgmFolder> = emptyList(),
)

/** `files/config/bgm-playlist.json` 编解码（schema 1）。 */
object BgmPlaylistJson {
    const val SCHEMA = 1
    const val MAX_BYTES = 1024 * 1024
    const val MAX_TRACKS = 500
    const val MAX_FOLDERS = 50

    fun encode(playlist: BgmPlaylist): String {
        val tracksJson = JSONArray()
        playlist.tracks.take(MAX_TRACKS).forEach { raw ->
            val track = raw.normalized()
            if (track.uri.isEmpty()) return@forEach
            val item = JSONObject()
                .put("id", track.id)
                .put("uri", track.uri)
                .put("displayName", track.displayName)
                .put("volumePercent", track.volumePercent)
            if (track.treeUri != null) item.put("treeUri", track.treeUri)
            tracksJson.put(item)
        }
        val foldersJson = JSONArray()
        playlist.folders.take(MAX_FOLDERS).forEach { raw ->
            val folder = raw.normalized()
            if (folder.uri.isEmpty()) return@forEach
            foldersJson.put(
                JSONObject()
                    .put("uri", folder.uri)
                    .put("displayName", folder.displayName),
            )
        }
        return JSONObject()
            .put("schema", SCHEMA)
            .put("tracks", tracksJson)
            .put("folders", foldersJson)
            .toString()
    }

    fun decode(raw: String): BgmPlaylist {
        val root = JSONObject(raw)
        val schema = root.optInt("schema", -1)
        require(schema == SCHEMA) { "不支持的背景音乐歌单版本：$schema" }

        val seenTrackUris = LinkedHashSet<String>()
        val tracks = ArrayList<BgmTrack>()
        val tracksJson = root.optJSONArray("tracks") ?: JSONArray()
        for (i in 0 until minOf(tracksJson.length(), MAX_TRACKS)) {
            val item = tracksJson.optJSONObject(i) ?: continue
            val uri = item.optString("uri").trim()
            if (uri.isEmpty() || !seenTrackUris.add(uri)) continue
            val track = BgmTrack(
                id = item.optString("id"),
                uri = uri,
                displayName = item.optString("displayName"),
                volumePercent = item.optInt("volumePercent", BgmTrack.DEFAULT_VOLUME_PERCENT),
                treeUri = item.optString("treeUri").takeIf { it.isNotBlank() },
            ).normalized()
            tracks.add(track)
        }

        val seenFolderUris = LinkedHashSet<String>()
        val folders = ArrayList<BgmFolder>()
        val foldersJson = root.optJSONArray("folders") ?: JSONArray()
        for (i in 0 until minOf(foldersJson.length(), MAX_FOLDERS)) {
            val item = foldersJson.optJSONObject(i) ?: continue
            val uri = item.optString("uri").trim()
            if (uri.isEmpty() || !seenFolderUris.add(uri)) continue
            folders.add(
                BgmFolder(
                    uri = uri,
                    displayName = item.optString("displayName"),
                ).normalized(),
            )
        }
        return BgmPlaylist(tracks = tracks, folders = folders)
    }
}
