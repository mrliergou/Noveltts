package app.noveltts.data.voicepack

import app.noveltts.data.stringOrDefault
import org.json.JSONObject

enum class VoicePackFormat {
    ORIGINAL_YAML,
    ONLINE_YAML,
}

data class PackEngine(
    val code: String,
    val name: String,
    val supported: Boolean = SupportedOriginalEngines.isSupported(code),
)

data class PackVoice(
    val id: String,
    val name: String,
    val locale: String = "zh-CN",
    val engineCode: String? = null,
    val code: String = id,
    val param: String = "",
    val gender: Int = -1,
    val isOnline: Boolean = false,
    val sampleRate: Int = 24_000,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val volume: Float = 1f,
    val description: String = "",
    val styles: List<String> = emptyList(),
    val style: String? = null,
)

data class VoicePack(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val voices: List<PackVoice> = emptyList(),
    val installedAt: Long = 0L,
    val sourceUrl: String? = null,
    val format: VoicePackFormat = VoicePackFormat.ORIGINAL_YAML,
    val engines: List<PackEngine> = emptyList(),
    val contentRevision: String = "",
    val connection: OnlineConnection? = null,
) {
    val isOriginal: Boolean get() = format == VoicePackFormat.ORIGINAL_YAML

    fun connectionFor(engineCode: String): OnlineConnection? =
        if (isOriginal) OriginalPackParser.connectionForEngine(engineCode) else connection

    fun allConnections(): List<OnlineConnection> = if (isOriginal) {
        engines.mapNotNull { OriginalPackParser.connectionForEngine(it.code) }.distinct()
    } else {
        listOfNotNull(connection)
    }

    companion object {
        private val ID_PATTERN = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

        fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)
    }
}

enum class CatalogInstallState { AVAILABLE, RELATED, IDENTICAL }

/** 在线目录条目：描述一个可下载的语音包。 */
data class CatalogEntry(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val url: String,
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val voiceCount: Int = 0,
) {
    fun installState(packs: List<VoicePack>): CatalogInstallState {
        val digest = sha256?.trim()
        if (digest != null && SHA256_FORMAT.matches(digest) && packs.any { digest.equals(it.contentRevision, ignoreCase = true) }) {
            return CatalogInstallState.IDENTICAL
        }
        return if (packs.any { it.id == id || it.sourceUrl == url }) CatalogInstallState.RELATED
        else CatalogInstallState.AVAILABLE
    }

    companion object {
        private val SHA256_FORMAT = Regex("[0-9a-fA-F]{64}")

        fun fromJson(json: JSONObject): CatalogEntry? {
            val id = json.stringOrDefault("id").trim()
            val url = json.stringOrDefault("url").trim()
            if (!VoicePack.isValidId(id) || url.isEmpty()) return null
            return CatalogEntry(
                id = id,
                name = json.stringOrDefault("name", id).ifBlank { id },
                version = json.stringOrDefault("version", "1.0.0").ifBlank { "1.0.0" },
                author = json.stringOrDefault("author"),
                description = json.stringOrDefault("description"),
                url = url,
                sha256 = json.stringOrDefault("sha256").takeIf { it.isNotBlank() },
                sizeBytes = json.optLong("sizeBytes", 0L),
                voiceCount = json.optInt("voiceCount", 0),
            )
        }
    }
}
