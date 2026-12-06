package app.noveltts.engine

/** A request-local batch; original segments remain the source of preview and resume indices. */
internal data class SynthesisBatch(val planned: PlannedSegment, val sourceIndices: IntRange)

internal object OnlineSynthesisBatches {
    // Limit the extra first-audio wait while removing requests for very short sentences.
    const val MAX_CHARS = 96

    fun build(segments: List<PlannedSegment>, maxChars: Int = MAX_CHARS): List<SynthesisBatch> {
        val limit = maxChars.coerceIn(0, MAX_CHARS)
        val batches = mutableListOf<SynthesisBatch>()
        segments.forEachIndexed { index, next ->
            val previous = batches.lastOrNull()
            if (previous != null && compatible(previous.planned, next) &&
                previous.planned.segment.text.length + 1 + next.segment.text.length <= limit) {
                val first = segments[previous.sourceIndices.first]
                batches[batches.lastIndex] = SynthesisBatch(previous.planned.copy(segment =
                    previous.planned.segment.copy(
                        text = previous.planned.segment.text + "\n" + next.segment.text,
                        id = "${first.segment.id}..${next.segment.id}",
                    )), previous.sourceIndices.first..index)
            } else {
                batches += SynthesisBatch(next, index..index)
            }
        }
        return batches
    }

    private fun compatible(first: PlannedSegment, next: PlannedSegment): Boolean {
        val a = first.segment
        val b = next.segment
        // Full descriptors include style, model/pack revision, account stamp and source parameters.
        return first.voice.isOnline && first.voice == next.voice &&
            first.standbyVoice == next.standbyVoice && first.useDefaultStandby == next.useDefaultStandby &&
            a.roleId == b.roleId && a.roleName == b.roleName && a.isDialogue == b.isDialogue &&
            a.requestedVoiceId == b.requestedVoiceId && a.fallbackReason == b.fallbackReason &&
            a.speechRate == b.speechRate && a.speechPitch == b.speechPitch && a.speechVolume == b.speechVolume
    }
}
