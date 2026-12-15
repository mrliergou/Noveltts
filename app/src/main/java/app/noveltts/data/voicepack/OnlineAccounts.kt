package app.noveltts.data.voicepack

import android.content.Context
import app.noveltts.data.backup.ConfigurationRecovery
import java.io.File
import app.noveltts.data.settings.SecretStore
import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.SavedKeyIdentity
import app.noveltts.data.online.SavedServiceKeyAccess
import app.noveltts.data.online.ServiceKeySlot
import app.noveltts.domain.sha256Hex

/** A fresh Keystore ciphertext on every save also gives in-flight requests an account generation. */
class OnlineAccounts(context: Context) {
    private val applicationContext = context.applicationContext
    private val serviceStore = app.noveltts.data.online.OnlineServiceStore(context)
    private val secrets = SecretStore(applicationContext, PREFS)

    private fun slot(packId: String, connection: OnlineConnection) = "$packId|${connection.auth}|${connection.origin}"
    private fun keySlot(serviceId: String, connection: OnlineConnection, keyId: String): String =
        "$serviceId|${connection.auth}|${connection.origin}|$keyId"

    private fun encryptedSlotValue(serviceId: String, auth: String, origin: String, keyId: String): String? {
        val specific = secrets.encryptedValue("$serviceId|$auth|$origin|$keyId")
        if (specific != null) return specific
        return if (keyId == ServiceKeySlot.DEFAULT_ID) secrets.encryptedValue("$serviceId|$auth|$origin") else null
    }

    private fun decryptSlotValue(serviceId: String, auth: String, origin: String, keyId: String): String? {
        val specific = secrets.encryptedValue("$serviceId|$auth|$origin|$keyId")
        if (specific != null) return secrets.get("$serviceId|$auth|$origin|$keyId")
        return if (keyId == ServiceKeySlot.DEFAULT_ID) secrets.get("$serviceId|$auth|$origin") else null
    }

    fun slotStamp(serviceId: String, connection: OnlineConnection, keyId: String): String? =
        encryptedSlotValue(serviceId, connection.auth, connection.origin, keyId)?.sha256Hex()

    fun readSlot(serviceId: String, connection: OnlineConnection, keyId: String): String? =
        decryptSlotValue(serviceId, connection.auth, connection.origin, keyId)

    /** Stable digest of enabled key slots with saved credentials; independent of round-robin cursor. */
    fun servicePoolStamp(service: OnlineService): String? {
        val connection = service.connection()
        val activeStamps = service.effectiveKeySlots
            .filter { it.enabled }
            .mapNotNull { slot -> slotStamp(service.id, connection, slot.id)?.let { "${slot.id}:$it" } }
        if (activeStamps.isEmpty()) return null
        return activeStamps.joinToString("|").sha256Hex()
    }

    fun configuredKeyCount(service: OnlineService): Int {
        val connection = runCatching { service.connection() }.getOrNull() ?: return 0
        return service.effectiveKeySlots.count { slotStamp(service.id, connection, it.id) != null }
    }

    fun isSlotCurrent(serviceId: String, contentRevision: String, connection: OnlineConnection, keyId: String, expectedSlotStamp: String): Boolean {
        val current = runCatching { serviceStore.load().firstOrNull { it.id == serviceId } }.getOrNull() ?: return false
        if (!current.enabled || current.revision != contentRevision) return false
        val slot = current.effectiveKeySlots.firstOrNull { it.id == keyId && it.enabled } ?: return false
        return slotStamp(serviceId, connection, slot.id) == expectedSlotStamp
    }

    fun stamp(packId: String, connection: OnlineConnection): String? {
        if (connection.auth == "device-code") return runCatching {
            record(packId, connection)?.takeIf {
                it.optString("refresh").isNotBlank() || it.optLong("expires", 0L) > System.currentTimeMillis()
            }?.optString("session")?.takeIf { it.isNotBlank() }
        }.getOrNull()
        return secrets.encryptedValue(slot(packId, connection))?.sha256Hex()
    }

    fun current(voice: VoiceDescriptor): Boolean {
        if (voice.serviceId != null) {
            val current = runCatching { serviceStore.load().firstOrNull { it.id == voice.serviceId } }.getOrNull() ?: return false
            if (!current.enabled || current.revision != voice.contentRevision) return false
            return voice.accountStamp != null && voice.accountStamp == servicePoolStamp(current)
        }
        val connection = voice.connection ?: return true
        return connection.auth == "none" || (voice.accountStamp != null && voice.accountStamp == stamp(voice.packId, connection))
    }

    fun credential(voice: VoiceDescriptor): String? =
        credential(voice.packId, requireNotNull(voice.connection), voice.accountStamp)

    private fun record(packId: String, c: OnlineConnection) =
        read(packId, c)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }

    fun renew(voice: VoiceDescriptor, rejected: String): String? =
        credential(voice.packId, requireNotNull(voice.connection), voice.accountStamp, rejected)

    fun credential(packId: String, c: OnlineConnection, expected: String?, rejected: String? = null): String? {
        if (c.auth == "none" || expected == null) return null
        val lock = locks[(slot(packId, c).hashCode() and Int.MAX_VALUE) % locks.size]
        return synchronized(lock) {
            if (expected != stamp(packId, c)) return@synchronized null
            if (c.auth != "device-code") return@synchronized read(packId, c)
            val old = record(packId, c) ?: return@synchronized null
            if (old.getString("access") != rejected && old.getLong("expires") > System.currentTimeMillis() + 5_000) return@synchronized old.getString("access")
            if (old.optString("refresh").isBlank()) return@synchronized null
            val refreshed = try { app.noveltts.engine.online.DeviceAuthorization().refresh(c, old) }
            catch (e: app.noveltts.engine.online.DeviceAuthorization.OAuthError) {
                if (e.reason == "invalid_grant") {
                    synchronized(OnlineAccounts::class.java) {
                        if (expected == stamp(packId, c)) save(packId, c, null)
                    }
                    return@synchronized null
                }
                throw e
            }
            synchronized(OnlineAccounts::class.java) {
                if (expected != stamp(packId, c)) null else {
                    secrets.put(slot(packId, c), refreshed)
                    org.json.JSONObject(refreshed).getString("access")
                }
            }
        }
    }

    internal fun saveLogin(packId: String, c: OnlineConnection, tokenRecord: String) {
        require(c.auth == "device-code")
        synchronized(OnlineAccounts::class.java) { secrets.put(slot(packId, c), tokenRecord) }
        VoicePackEvents.invalidate()
    }

    private companion object {
        const val PREFS = "noveltts.online.secrets"
        val locks = Array(16) { Any() }
    }

    fun read(packId: String, connection: OnlineConnection): String? =
        if (packId.startsWith("service-")) {
            readSlot(packId, connection, ServiceKeySlot.DEFAULT_ID)
        } else {
            secrets.get(slot(packId, connection))
        }

    private val savedKeys = SavedServiceKeyAccess(
        service = { id -> serviceStore.load().firstOrNull { it.id == id } },
        ciphertext = { identity -> encryptedSlotValue(identity.serviceId, identity.auth, identity.origin, identity.keyId) },
        decrypt = { identity -> decryptSlotValue(identity.serviceId, identity.auth, identity.origin, identity.keyId) },
    )

    internal fun savedKeyInfo(identity: SavedKeyIdentity) = synchronized(CONFIGURATION_LOCK) {
        synchronized(OnlineAccounts::class.java) { savedKeys.inspect(identity) }
    }

    internal fun readSavedKey(identity: SavedKeyIdentity, stamp: String) = synchronized(CONFIGURATION_LOCK) {
        synchronized(OnlineAccounts::class.java) { savedKeys.read(identity, stamp) }
    }

    /** Atomically updates multiple key slots for one service and prunes deleted/cross-origin slots in a single recovery transaction. */
    internal fun withKeyMutations(
        id: String,
        connection: OnlineConnection,
        retainedSlotIds: Set<String>,
        updates: Map<String, String?>,
        commit: () -> Unit,
    ) {
        require(id.startsWith("service-") && VoicePack.isValidId(id))
        updates.forEach { (slotId, value) ->
            require(VoicePack.isValidId(slotId)) { "Key 标识无效" }
            require(value == null || (value.length in 1..8192 && value.all { it.code in 33..126 })) { "Key 含有无效字符" }
        }
        synchronized(OnlineAccounts::class.java) {
            val basePrefix = "$id|${connection.auth}|${connection.origin}"
            val keepKeys = retainedSlotIds.mapTo(HashSet()) { "$basePrefix|$it" }.apply {
                if (ServiceKeySlot.DEFAULT_ID in retainedSlotIds && updates[ServiceKeySlot.DEFAULT_ID] == null && !updates.containsKey(ServiceKeySlot.DEFAULT_ID)) {
                    // Preserve legacy single-key slot untouched if default key wasn't replaced.
                    add(basePrefix)
                }
            }
            val before = secrets.encryptedSnapshot()
            val shared = File(applicationContext.dataDir, "shared_prefs")
            val targets = serviceStore.files() + listOf(File(shared, "$PREFS.xml"), File(shared, "$PREFS.xml.bak"))
            ConfigurationRecovery.transaction(applicationContext).run(targets, rollbackMemory = { secrets.restoreEncryptedSnapshot(before) }) {
                before.keys.filter { it.startsWith("$id|") && it !in keepKeys }.forEach { secrets.put(it, null) }
                updates.forEach { (slotId, value) ->
                    val targetSlot = keySlot(id, connection, slotId)
                    if (slotId == ServiceKeySlot.DEFAULT_ID) secrets.put(basePrefix, null)
                    secrets.put(targetSlot, value)
                }
                commit()
            }
        }
        VoicePackEvents.invalidate()
    }

    /** Credential and service configuration either commit together or keep the previous key. */
    internal fun withCredential(id: String, connection: OnlineConnection, value: String?, commit: () -> Unit) {
        require(id.startsWith("service-") && VoicePack.isValidId(id))
        require(value == null || (value.length in 1..8192 && value.all { it.code in 33..126 })) { "Key 含有无效字符" }
        synchronized(OnlineAccounts::class.java) {
            val key = slot(id, connection)
            val before = secrets.encryptedSnapshot()
            // Android can prefer the SharedPreferences .bak file on startup. Recover both
            // forms before the first preference read, together with the matching service revision.
            val shared = File(applicationContext.dataDir, "shared_prefs")
            val targets = serviceStore.files() + listOf(File(shared, "$PREFS.xml"), File(shared, "$PREFS.xml.bak"))
            ConfigurationRecovery.transaction(applicationContext).run(targets, rollbackMemory = { secrets.restoreEncryptedSnapshot(before) }) {
                before.keys.filter { it.startsWith("$id|") && it != key }.forEach { secrets.put(it, null) }
                secrets.put(key, value)
                commit()
            }
        }
        VoicePackEvents.invalidate()
    }

    fun save(packId: String, connection: OnlineConnection, value: String?) {
        require(connection.auth != "none" && (connection.auth != "device-code" || value == null))
        require(value == null || (value.length in 1..8192 && value.all { it.code in 33..126 })) { "凭据含有无效字符" }
        synchronized(OnlineAccounts::class.java) { secrets.put(slot(packId, connection), value) }
        VoicePackEvents.invalidate()
    }
}
