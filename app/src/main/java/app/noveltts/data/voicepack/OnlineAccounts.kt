package app.noveltts.data.voicepack

import android.content.Context
import app.noveltts.data.backup.ConfigurationRecovery
import java.io.File
import app.noveltts.data.settings.SecretStore
import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.data.online.SavedKeyIdentity
import app.noveltts.data.online.SavedServiceKeyAccess
import java.security.MessageDigest

/** A fresh Keystore ciphertext on every save also gives in-flight requests an account generation. */
class OnlineAccounts(context: Context) {
    private val applicationContext = context.applicationContext
    private val serviceStore = app.noveltts.data.online.OnlineServiceStore(context)
    private val secrets = SecretStore(applicationContext, PREFS)

    private fun slot(packId: String, connection: OnlineConnection) = "$packId|${connection.auth}|${connection.origin}"

    fun stamp(packId: String, connection: OnlineConnection): String? {
        if (connection.auth == "device-code") return record(packId, connection)?.takeIf {
            it.optString("refresh").isNotBlank() || it.getLong("expires") > System.currentTimeMillis()
        }?.getString("session")
        return secrets.encryptedValue(slot(packId, connection))?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }
        }
    }

    fun current(voice: VoiceDescriptor): Boolean {
        if (voice.serviceId != null && !serviceStore.current(voice.serviceId, voice.contentRevision)) return false
        val connection = voice.connection ?: return true
        return connection.auth == "none" || (voice.accountStamp != null && voice.accountStamp == stamp(voice.packId, connection))
    }

    fun credential(voice: VoiceDescriptor): String? =
        credential(voice.packId, requireNotNull(voice.connection), voice.accountStamp)

    private fun record(packId: String, c: OnlineConnection) =
        read(packId, c)?.let { org.json.JSONObject(it) }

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

    fun read(packId: String, connection: OnlineConnection): String? = secrets.get(slot(packId, connection))

    private val savedKeys = SavedServiceKeyAccess(
        service = { id -> serviceStore.load().firstOrNull { it.id == id } },
        ciphertext = { identity -> secrets.encryptedValue("${identity.serviceId}|${identity.auth}|${identity.origin}") },
        decrypt = { identity -> secrets.get("${identity.serviceId}|${identity.auth}|${identity.origin}") },
    )

    internal fun savedKeyInfo(identity: SavedKeyIdentity) = synchronized(CONFIGURATION_LOCK) {
        synchronized(OnlineAccounts::class.java) { savedKeys.inspect(identity) }
    }

    internal fun readSavedKey(identity: SavedKeyIdentity, stamp: String) = synchronized(CONFIGURATION_LOCK) {
        synchronized(OnlineAccounts::class.java) { savedKeys.read(identity, stamp) }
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
