package app.noveltts.domain

/** A selection preference, never a claim about a character's identity. */
enum class VoicePreference(val gender: Int?) {
    UNSPECIFIED(null), MALE(1), FEMALE(2), ANY(null);

    companion object {
        fun decode(value: String): VoicePreference =
            entries.firstOrNull { it.name == value } ?: error("配音偏好无效")
    }
}
