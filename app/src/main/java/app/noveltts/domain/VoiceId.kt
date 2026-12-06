package app.noveltts.domain

/** Application-owned identities; stored references are never rewritten or treated as aliases. */
object VoiceId {
    const val PREFIX = "noveltts:"

    fun create(packId: String, engineCode: String, voiceCode: String) = "$PREFIX$packId:$engineCode:$voiceCode"
    fun belongsToPack(value: String, packId: String) = value.startsWith("$PREFIX$packId:")
}
