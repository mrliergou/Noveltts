package app.noveltts.data.config

import android.content.Context
import app.noveltts.data.AtomicFiles
import app.noveltts.data.voicepack.PackInput
import java.io.File
import java.util.zip.CRC32

/**
 * 背景音乐歌单仓库（`files/config/bgm-playlist.json`）。
 *
 * 与规则/书籍仓库共用 [CONFIGURATION_LOCK] 与内容戳缓存；首次读取时若歌单文件尚不存在，
 * 会把旧版单曲 `bgmUri` 自动迁移进歌单。
 */
class BgmPlaylistRepository(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))

    private val file get() = File(directory, FILE)

    fun load(legacyUri: String = ""): BgmPlaylist = synchronized(CONFIGURATION_LOCK) {
        val target = file
        val key = target.canonicalPath
        if (!target.exists()) {
            cache.remove(key)
            val trimmedLegacy = legacyUri.trim()
            if (trimmedLegacy.isEmpty()) return@synchronized BgmPlaylist()
            val migrated = BgmPlaylist(
                tracks = listOf(
                    BgmTrack(
                        uri = trimmedLegacy,
                        displayName = BgmTrack.fallbackDisplayName(trimmedLegacy),
                    ).normalized(),
                ),
            )
            return@synchronized runCatching { saveLocked(migrated) }.getOrDefault(migrated)
        }
        val bytes = target.inputStream().use { PackInput.readBytes(it, BgmPlaylistJson.MAX_BYTES.toLong()) }
        val stamp = FileStamp(bytes.size, target.lastModified(), CRC32().apply { update(bytes) }.value)
        val cached = cache[key]
        if (cached != null && cached.stamp == stamp) return@synchronized cached.value
        val decoded = BgmPlaylistJson.decode(bytes.toString(Charsets.UTF_8))
        if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
        cache[key] = CachedPlaylist(stamp, decoded)
        decoded
    }

    fun save(playlist: BgmPlaylist): BgmPlaylist = synchronized(CONFIGURATION_LOCK) {
        saveLocked(playlist)
    }

    private fun saveLocked(playlist: BgmPlaylist): BgmPlaylist {
        val normalized = normalize(playlist)
        val encoded = BgmPlaylistJson.encode(normalized)
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        AtomicFiles.writeBytes(file, bytes)
        val key = file.canonicalPath
        val stamp = FileStamp(bytes.size, file.lastModified(), CRC32().apply { update(bytes) }.value)
        if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
        cache[key] = CachedPlaylist(stamp, normalized)
        return normalized
    }

    private fun normalize(playlist: BgmPlaylist): BgmPlaylist {
        val seenTracks = LinkedHashSet<String>()
        val tracks = playlist.tracks.mapNotNull { raw ->
            val t = raw.normalized()
            if (t.uri.isEmpty() || !seenTracks.add(t.uri)) null else t
        }.take(BgmPlaylistJson.MAX_TRACKS)
        val seenFolders = LinkedHashSet<String>()
        val folders = playlist.folders.mapNotNull { raw ->
            val f = raw.normalized()
            if (f.uri.isEmpty() || !seenFolders.add(f.uri)) null else f
        }.take(BgmPlaylistJson.MAX_FOLDERS)
        return BgmPlaylist(tracks = tracks, folders = folders)
    }

    companion object {
        const val FILE = "bgm-playlist.json"
        private const val MAX_CACHE_ENTRIES = 8

        private data class FileStamp(val size: Int, val mtime: Long, val crc32: Long)
        private data class CachedPlaylist(val stamp: FileStamp, val value: BgmPlaylist)

        private val cache = HashMap<String, CachedPlaylist>()
    }
}
