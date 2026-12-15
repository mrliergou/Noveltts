package app.noveltts.data.voicepack

/** A null field preserves the current source value; use gender = -1 to clear a user classification. */
data class VoiceCurationPatch(
    val enabled: Boolean? = null,
    val favorite: Boolean? = null,
    val gender: Int? = null,
)

/** Coordinates durable curation fields while leaving each source as its own source of truth. */
class VoiceCurationRepository internal constructor(
    private val overrides: VoiceOverrides,
    private val services: app.noveltts.data.online.OnlineServiceStore,
    private val notifyChanged: () -> Unit,
) {
    constructor(context: android.content.Context) : this(
        VoiceOverrides(context),
        app.noveltts.data.online.OnlineServiceStore(context),
        { VoicePackEvents.notifyChanged(context.applicationContext) },
    )

    internal constructor(directory: java.io.File, notifyChanged: () -> Unit) : this(
        VoiceOverrides(directory),
        app.noveltts.data.online.OnlineServiceStore(directory),
        notifyChanged,
    )

    /** Applies one patch to a unique voice batch and broadcasts exactly once after successful writes. */
    fun apply(voices: List<VoiceDescriptor>, patch: VoiceCurationPatch): Int =
        synchronized(app.noveltts.data.config.CONFIGURATION_LOCK) {
            if (voices.isEmpty()) return@synchronized 0
            require(patch.gender == null || patch.gender in setOf(-1, 1, 2)) { "声音分类无效" }
            val targetKeys = voices.map { voice ->
                if (voice.serviceId == null) "pack:${voice.systemName}" else "service:${voice.serviceId}:${voice.voiceCode}"
            }
            require(targetKeys.distinct().size == targetKeys.size) { "整理批次包含重复音色" }
            val packPatches = mutableMapOf<String, VoiceCurationPatch>()
            val servicePatches = mutableMapOf<String, MutableMap<String, VoiceCurationPatch>>()
            for (voice in voices) {
                val serviceId = voice.serviceId
                if (serviceId == null) packPatches[voice.systemName] = patch
                else servicePatches.getOrPut(serviceId) { mutableMapOf() }[voice.voiceCode] = patch
            }

            // Validate online targets before committing the first file of a mixed batch.
            if (packPatches.isNotEmpty() && servicePatches.isNotEmpty()) services.validateCuration(servicePatches)
            var changed = 0
            if (packPatches.isNotEmpty()) overrides.applyBatch(packPatches) { changed = it }
            try {
                if (servicePatches.isNotEmpty()) changed += services.curateVoices(servicePatches)
            } catch (e: Exception) {
                if (changed == 0) throw e
                throw IllegalStateException("语音包已保存，在线音色未保存，请刷新后重试", e)
            } finally {
                if (changed > 0) notifyChanged()
            }
            changed
        }
}
