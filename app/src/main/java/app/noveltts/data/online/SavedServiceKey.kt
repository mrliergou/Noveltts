package app.noveltts.data.online

import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.domain.sha256Hex

internal data class SavedKeyIdentity(
    val serviceId: String,
    val revision: String,
    val origin: String,
    val auth: String,
    val keyId: String = ServiceKeySlot.DEFAULT_ID,
) {
    companion object {
        fun from(
            service: OnlineService,
            revision: String = service.revision,
            keyId: String = ServiceKeySlot.DEFAULT_ID,
        ): SavedKeyIdentity = service.connection().let { SavedKeyIdentity(service.id, revision, it.origin, it.auth, keyId) }
    }
}

internal enum class SavedKeyStatus(val message: String) {
    SAVED("API Key 已保存"), MISSING("尚未保存 API Key"),
    STALE("服务或来源已变化，请返回原服务重新打开"),
    UNREADABLE("已保存的 Key 无法解密，原密文已保留；请填写新 Key"),
    UNAVAILABLE("无法读取凭据状态，请重试"),
}

internal data class SavedKeyInfo(val status: SavedKeyStatus, val stamp: String? = null)

// Deliberately not a data class: diagnostic stringification must never expose the value.
internal class SavedKeyResult(val status: SavedKeyStatus, val value: String? = null) {
    override fun toString() = "SavedKeyResult($status)"
}

/** Caller holds configuration then credential locks. Metadata reads never decrypt or write. */
internal class SavedServiceKeyAccess(
    private val service: (String) -> OnlineService?,
    private val ciphertext: (SavedKeyIdentity) -> String?,
    private val decrypt: (SavedKeyIdentity) -> String?,
) {
    fun inspect(identity: SavedKeyIdentity): SavedKeyInfo = try {
        val current = service(identity.serviceId)
        val hasSlot = current != null && current.effectiveKeySlots.any { it.id == identity.keyId }
        if (current == null || !hasSlot || current.provider != OnlinePack.MIMO ||
            SavedKeyIdentity.from(current, keyId = identity.keyId) != identity
        ) {
            SavedKeyInfo(SavedKeyStatus.STALE)
        } else ciphertext(identity)?.let { encrypted ->
            SavedKeyInfo(SavedKeyStatus.SAVED, encrypted.sha256Hex())
        } ?: SavedKeyInfo(SavedKeyStatus.MISSING)
    } catch (_: Exception) { SavedKeyInfo(SavedKeyStatus.UNAVAILABLE) }

    fun read(identity: SavedKeyIdentity, expectedStamp: String): SavedKeyResult {
        val before = inspect(identity)
        if (before.status != SavedKeyStatus.SAVED) return SavedKeyResult(before.status)
        if (before.stamp != expectedStamp) return SavedKeyResult(SavedKeyStatus.STALE)
        val value = try { decrypt(identity) } catch (_: Exception) { null }
        if (inspect(identity) != before) return SavedKeyResult(SavedKeyStatus.STALE)
        return if (value.isNullOrBlank()) SavedKeyResult(SavedKeyStatus.UNREADABLE)
            else SavedKeyResult(SavedKeyStatus.SAVED, value)
    }
}

/** UI request generations prevent a hidden/closed/backgrounded session from accepting late reads. */
internal class SavedKeyReadGate {
    private var generation = 0L
    fun next(): Long = ++generation
    fun invalidate() { generation++ }
    fun accepts(ticket: Long): Boolean = ticket == generation
}
