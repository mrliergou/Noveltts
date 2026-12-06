package app.noveltts.data.settings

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
