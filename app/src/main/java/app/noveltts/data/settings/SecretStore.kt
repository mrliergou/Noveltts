package app.noveltts.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.noveltts.engine.DiagnosticsLog
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tagged new ciphertexts coexist with read-only legacy ciphertexts during upgrades. */
internal object SecretEnvelope {
    const val ALIAS = "noveltts.credentials.v1"
    const val LEGACY_ALIAS = "multitts.license"
    private const val PREFIX = "noveltts:v1:"
    fun encode(base64: String) = PREFIX + base64
    fun decode(packed: String): Pair<String, String> = when {
        packed.startsWith(PREFIX) -> ALIAS to packed.removePrefix(PREFIX)
        packed.startsWith("noveltts:") -> error("不支持的凭据密文版本")
        else -> LEGACY_ALIAS to packed
    }
}

/**
 * 用 Android Keystore 保存少量敏感配置。新密文带版本标记，载荷为 Base64(iv + ciphertext)。
 * 未标记的历史密文只用旧密钥读取；普通读取不重加密，以保持账号 stamp 稳定。
 */
class SecretStore(context: Context, preferencesName: String = PREFS) {
    private val preferences = if (preferencesName == PREFS) AppPreferences.open(context, PREFS)
        else context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    fun encryptedValue(key: String): String? = preferences.getString(key, null)

    fun put(key: String, plainText: String?) {
        DiagnosticsLog.registerSensitiveValue(plainText)
        if (plainText.isNullOrBlank()) {
            check(preferences.edit().remove(key).commit()) { "凭据写入失败" }
            return
        }
        run {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(SecretEnvelope.ALIAS, create = true))
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val packed = cipher.iv + encrypted
            preferences.edit()
                .putString(key, SecretEnvelope.encode(Base64.encodeToString(packed, Base64.NO_WRAP)))
                .commit().also { check(it) { "凭据写入失败" } }
        }
    }

    fun encryptedSnapshot(): Map<String, String> = preferences.all.mapNotNull { (key, value) ->
        (value as? String)?.let { key to it } }.toMap()
    fun restoreEncryptedSnapshot(snapshot: Map<String, String>) {
        val editor = preferences.edit().clear()
        snapshot.forEach { (key, value) -> editor.putString(key, value) }
        check(editor.commit()) { "凭据回滚失败" }
    }
    fun flush() { check(preferences.edit().commit()) { "凭据同步失败" } }

    fun get(key: String): String? {
        val packed = preferences.getString(key, null) ?: return null
        synchronized(decrypted) { decrypted[packed]?.let { return it } }
        return runCatching {
            val (alias, payload) = SecretEnvelope.decode(packed)
            val bytes = Base64.decode(payload, Base64.NO_WRAP)
            if (bytes.size <= IV_BYTES) return@runCatching null
            val iv = bytes.copyOfRange(0, IV_BYTES)
            val cipherText = bytes.copyOfRange(IV_BYTES, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(alias, create = false), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
                }.onFailure { DiagnosticsLog.warn(app.noveltts.engine.Category.STORAGE, "凭据解密失败，请重新配置") }
            .getOrNull()?.takeIf { it.isNotBlank() }?.also { value ->
                DiagnosticsLog.registerSensitiveValue(value)
                synchronized(decrypted) {
                    if (decrypted.size >= 16) decrypted.clear()
                    decrypted[packed] = value
                }
            }
    }

    private fun secretKey(alias: String, create: Boolean): SecretKey = synchronized(keyCreationLock) {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return@synchronized it.secretKey }
        check(create) { "凭据密钥不存在" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        generator.generateKey()
    }

    private companion object {
        private val keyCreationLock = Any()
        private val decrypted = HashMap<String, String>()
        const val PREFS = AppPreferences.SECRETS
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
