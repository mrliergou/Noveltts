package app.noveltts.data.config

import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.PlannedSegment
import org.json.JSONArray
import org.json.JSONObject

/** Persist the resolved text and identities so a later resume does not rerun edited rules. */
object ReadingSnapshot {
    fun encode(segments: List<PlannedSegment>): JSONArray = JSONArray().apply {
        segments.forEach { planned ->
            val segment = planned.segment
            put(JSONObject().put("id", segment.id).put("text", segment.text)
                .put("isDialogue", segment.isDialogue).put("voiceId", planned.voice.systemName)
                .put("roleName", segment.roleName).put("roleId", segment.roleId)
                .put("requestedVoiceId", segment.requestedVoiceId).put("fallbackReason", segment.fallbackReason)
                .put("useDefaultStandby", planned.useDefaultStandby).put("standbyVoiceId", planned.standbyVoice?.systemName)
                .put("speechRate", segment.speechRate).put("speechPitch", segment.speechPitch)
                .put("speechVolume", segment.speechVolume)
                .put("attribution", segment.attribution?.let { JSONObject().put("kind", it.kind.name).put("confidence", it.confidence.name).put("evidence", it.evidence) }))
        }
    }

    fun decode(array: JSONArray, voices: List<VoiceDescriptor>, narratorId: String, dialogueId: String): List<PlannedSegment> {
        require(array.length() in 1..20_000) { "朗读快照段数无效" }
        val context = ResolutionContext(voices, narratorId, dialogueId)
        val seen = mutableSetOf<String>()
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val id = item.getString("id")
            val text = item.getString("text")
            require(id.isNotBlank() && seen.add(id) && text.isNotBlank()) { "朗读快照内容无效" }
            val isDialogue = item.getBoolean("isDialogue")
            val savedVoice = item.getString("voiceId")
            val bookVoice = item.optBoolean("useDefaultStandby", false)
            val requestedVoice = optional(item, "requestedVoiceId") ?: savedVoice
            val baseSegment = PipelineSegment(
                text = text,
                isDialogue = isDialogue,
                voiceId = savedVoice,
                roleName = optional(item, "roleName"),
                id = id,
                roleId = optional(item, "roleId"),
                requestedVoiceId = requestedVoice,
                fallbackReason = optional(item, "fallbackReason"),
                speechRate = finite(item, "speechRate", 0.25f, 4f),
                speechPitch = finite(item, "speechPitch", 0.25f, 4f),
                speechVolume = finite(item, "speechVolume", 0f, 1f),
                attribution = item.optJSONObject("attribution")?.let { attribution ->
                    app.noveltts.domain.Attribution(
                        app.noveltts.domain.AttributionKind.valueOf(attribution.getString("kind")),
                        app.noveltts.domain.Confidence.valueOf(attribution.getString("confidence")),
                        attribution.optString("evidence").take(20),
                    )
                },
            )
            context.resolve(baseSegment, savedVoice, optional(item, "standbyVoiceId"), bookVoice)
        }
    }

    fun rebind(
        segments: List<PlannedSegment>,
        voices: List<VoiceDescriptor>,
        narratorId: String,
        dialogueId: String,
    ): List<PlannedSegment> {
        val context = ResolutionContext(voices, narratorId, dialogueId)
        return segments.map { planned ->
            context.resolve(
                segment = planned.segment,
                savedVoice = planned.voice.systemName,
                standbyId = planned.standbyVoice?.systemName,
                bookVoice = planned.useDefaultStandby,
            )
        }
    }

    private class ResolutionContext(voices: List<VoiceDescriptor>, narratorId: String, dialogueId: String) {
        private val usable = voices.filter { it.usable }
        private val byId = usable.associateBy { it.systemName }
        private val narrator = byId[narratorId] ?: usable.firstOrNull { it.localeTag.startsWith("zh") } ?: usable.firstOrNull()
        private val dialogue = byId[dialogueId] ?: narrator

        fun resolve(segment: PipelineSegment, savedVoice: String, standbyId: String?, bookVoice: Boolean): PlannedSegment {
            val requestedVoice = segment.requestedVoiceId ?: savedVoice
            val voice = (if (bookVoice) byId[requestedVoice] else byId[savedVoice])
                ?: (if (segment.isDialogue) dialogue else narrator) ?: error("快照没有可用音色")
            val fallback = if (bookVoice && voice.systemName == requestedVoice) null
            else if (voice.systemName == savedVoice) segment.fallbackReason
            else "快照音色不可用，本段使用 ${voice.displayName}"
            return PlannedSegment(
                segment = segment.copy(voiceId = voice.systemName, requestedVoiceId = requestedVoice, fallbackReason = fallback),
                voice = voice,
                standbyVoice = if (bookVoice) byId[standbyId] ?: dialogue else null,
                useDefaultStandby = bookVoice,
            )
        }
    }

    private fun optional(item: JSONObject, key: String): String? =
        if (item.isNull(key)) null else item.optString(key).takeIf { it.isNotBlank() }
    private fun finite(item: JSONObject, key: String, min: Float, max: Float): Float =
        item.optDouble(key, 1.0).toFloat().also { require(it.isFinite()) { "快照朗读参数无效" } }.coerceIn(min, max)
}
