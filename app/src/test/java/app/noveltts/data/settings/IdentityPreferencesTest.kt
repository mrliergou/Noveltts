package app.noveltts.data.settings

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test

class IdentityPreferencesTest {
    @Test fun credentialCopyPreservesCiphertextAndClearDoesNotResurrectIt() {
        val old = "multitts:p:e:v"
        val source = MemoryPreferences(mapOf("license" to old, "existing" to "old"))
        val target = MemoryPreferences(mapOf("existing" to "new"))
        val receipts = MemoryPreferences()
        LegacyCredentials.copyOnce(source, target, receipts)
        assertEquals(source.all + mapOf("existing" to "new"), target.all)
        assertEquals(old, source.getString("license", ""))
        assertTrue(receipts.getBoolean(AppPreferences.SECRETS, false))
        target.edit().clear().commit()
        LegacyCredentials.copyOnce(source, target, receipts)
        assertTrue(target.all.isEmpty())
    }

    @Test fun failedTargetCommitNeverRecordsReceiptAndRetryFlushesMemory() {
        val source = MemoryPreferences(mapOf("x" to "value"))
        val target = MemoryPreferences().apply { commitSucceeds = false }
        val receipts = MemoryPreferences()
        assertThrows(IllegalStateException::class.java) { LegacyCredentials.copyOnce(source, target, receipts) }
        assertEquals("value", target.getString("x", null))
        assertFalse(receipts.contains(AppPreferences.SECRETS))
        assertTrue(target.durable.isEmpty())
        target.commitSucceeds = true
        LegacyCredentials.copyOnce(source, target, receipts)
        assertEquals(mapOf("x" to "value"), target.durable)
        assertEquals(2, target.commits)
        assertTrue(receipts.getBoolean(AppPreferences.SECRETS, false))
    }

    @Test fun failedReceiptCanRetryAfterRestartWithoutOverwritingTarget() {
        val source = MemoryPreferences(mapOf("x" to "old"))
        val target = MemoryPreferences()
        val receipts = MemoryPreferences().apply { commitSucceeds = false }
        assertThrows(IllegalStateException::class.java) { LegacyCredentials.copyOnce(source, target, receipts) }
        assertFalse(receipts.getBoolean(AppPreferences.SECRETS, false))
        target.edit().putString("x", "new").commit()
        receipts.commitSucceeds = true
        LegacyCredentials.copyOnce(source, target, receipts)
        assertTrue(receipts.durable[AppPreferences.SECRETS] == true)
        val restartedReceipts = MemoryPreferences(receipts.durable)
        LegacyCredentials.copyOnce(source, target, restartedReceipts)
        assertEquals("new", target.getString("x", null))
        assertTrue(restartedReceipts.getBoolean(AppPreferences.SECRETS, false))
    }

    @Test fun secretEnvelopesDistinguishExistingKeysAndRejectUnknownVersions() {
        assertEquals(SecretEnvelope.LEGACY_ALIAS to "base64==", SecretEnvelope.decode("base64=="))
        assertEquals(SecretEnvelope.ALIAS to "base64==", SecretEnvelope.decode(SecretEnvelope.encode("base64==")))
        assertThrows(IllegalStateException::class.java) { SecretEnvelope.decode("noveltts:v2:future") }
    }
}

/** Mirrors Android's in-memory update even when a disk commit fails. */
private class MemoryPreferences(initial: Map<String, Any> = emptyMap()) : SharedPreferences {
    private val values = initial.toMutableMap()
    var durable: Map<String, Any> = initial.toMap()
    var commitSucceeds = true
    var commits = 0
    override fun getAll(): Map<String, *> = values.toMap()
    override fun contains(key: String) = key in values
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private var cleared = false
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { changes[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun clear() = apply { cleared = true }
        override fun commit(): Boolean {
            commits++
            if (cleared) values.clear()
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            if (commitSucceeds) durable = values.toMap()
            return commitSucceeds
        }
        override fun apply() { commit() }
    }
}
