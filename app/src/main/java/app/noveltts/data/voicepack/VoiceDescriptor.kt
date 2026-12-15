package app.noveltts.data.voicepack

import java.io.File

/** 一个可以被本应用引擎真实合成的音色。 */
data class VoiceDescriptor(
    val systemName: String,
    val packId: String,
    val packName: String,
    val engineCode: String,
    val voiceCode: String,
    val param: String,
    val displayName: String,
    val localeTag: String,
    val gender: Int,
    val isOnline: Boolean,
    val sampleRate: Int,
    val defaultSpeed: Float,
    val defaultPitch: Float,
    val defaultVolume: Float,
    val description: String,
    val licenseRequired: Boolean,
    val usable: Boolean,
    val modelDirectory: File?,
    val licenseFile: File? = null,
    val unusableReason: String? = null,
    val contentRevision: String = "",
    val favorite: Boolean = false,
    val userEnabled: Boolean = true,
    val connection: OnlineConnection? = null,
    val accountStamp: String? = null,
    val providerVoiceId: String = voiceCode,
    val styles: List<String> = emptyList(),
    val style: String? = null,
    val onlineStatus: Int? = null,
    val serviceId: String? = null,
    val speechInstruction: String = "",
    val draftPreview: Boolean = false,
    val modelMissing: Boolean = false,
) {
    val requiresAccount: Boolean get() = connection?.auth?.let { it != "none" } == true
    val isOffline: Boolean get() = !isOnline
}
