package app.noveltts.ui

import app.noveltts.domain.PipelineSegment
import app.noveltts.domain.AttributionKind

internal fun speakerExplanation(segment: PipelineSegment): String {
    val attribution = segment.attribution
    val evidence = attribution?.evidence.orEmpty()
    return when (attribution?.kind) {
        AttributionKind.LEAD_IN, AttributionKind.NEARBY -> "前文「$evidence」"
        AttributionKind.TRAILING -> "后文「$evidence」"
        AttributionKind.CONTINUED -> "没写是谁，沿用上一句的说话人"
        AttributionKind.LEGACY_RULE -> "命中角色规则「${segment.roleName}」"
        AttributionKind.UNKNOWN -> "没写是谁，使用默认对话音色"
        null -> when {
            segment.roleName != null -> "命中角色规则「${segment.roleName}」"
            segment.isDialogue -> "未命中角色，使用默认对话音色"
            else -> "使用旁白音色"
        }
    }
}
