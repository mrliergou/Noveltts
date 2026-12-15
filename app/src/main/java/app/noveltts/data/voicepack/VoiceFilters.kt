package app.noveltts.data.voicepack

enum class VoiceConnectivity(val label: String) { ALL("全部"), OFFLINE("离线"), ONLINE("在线") }
enum class VoiceSourceKind(val label: String) { ALL("全部"), PACK("语音包"), SERVICE("在线服务") }
const val UNKNOWN_VOICE_LOCALE = "<unknown>"

data class VoiceFilters(
    val source: String = "",
    val connectivity: VoiceConnectivity = VoiceConnectivity.ALL,
    val favorites: Boolean = false,
    val locale: String = "",
    val gender: Int = -2,
    val cost: VoiceCostFilter = VoiceCostFilter.ALL,
    val sourceKind: VoiceSourceKind = VoiceSourceKind.ALL,
) {
    fun withSourceKind(kind: VoiceSourceKind): VoiceFilters {
        val keepSource = when (kind) {
            VoiceSourceKind.ALL -> true
            VoiceSourceKind.PACK -> source.startsWith("pack:")
            VoiceSourceKind.SERVICE -> source.startsWith("service:")
        }
        val nextConnectivity = if (kind == VoiceSourceKind.SERVICE) VoiceConnectivity.ALL else connectivity
        return copy(sourceKind = kind, source = if (keepSource) source else "", connectivity = nextConnectivity)
    }

    fun withSource(next: VoiceSource?): VoiceFilters {
        val nextSource = next?.key.orEmpty()
        val nextKind = when {
            nextSource.startsWith("pack:") -> VoiceSourceKind.PACK
            nextSource.startsWith("service:") -> VoiceSourceKind.SERVICE
            else -> sourceKind
        }
        val nextConnectivity = when {
            nextKind == VoiceSourceKind.SERVICE -> VoiceConnectivity.ALL
            next != null && !next.network.includes(connectivity) -> VoiceConnectivity.ALL
            else -> connectivity
        }
        return copy(source = nextSource, sourceKind = nextKind, connectivity = nextConnectivity)
    }

    fun activeDetailCount(): Int =
        (if (cost != VoiceCostFilter.ALL) 1 else 0) +
            (if (locale.isNotEmpty()) 1 else 0) +
            (if (gender != -2) 1 else 0)

    fun matches(voice: VoiceDescriptor, query: String = ""): Boolean {
        val kindMatch = when (sourceKind) {
            VoiceSourceKind.ALL -> true
            VoiceSourceKind.PACK -> voice.serviceId == null
            VoiceSourceKind.SERVICE -> voice.serviceId != null
        }
        return kindMatch &&
            (source.isEmpty() || voice.sourceKey == source) &&
            (connectivity == VoiceConnectivity.ALL || voice.isOnline == (connectivity == VoiceConnectivity.ONLINE)) &&
            (!favorites || voice.favorite) && (locale.isEmpty() || voice.localeTag == locale || (locale == UNKNOWN_VOICE_LOCALE && voice.localeTag.isBlank())) &&
            (gender == -2 || if (gender == -1) voice.gender !in 1..2 else voice.gender == gender) &&
            (cost == VoiceCostFilter.ALL || VoiceCosts.describe(voice).matches(cost)) && voice.matchesVoiceQuery(query)
    }

    fun matchesDeclared(voice: PackVoice, query: String = ""): Boolean {
        // 未注册的声明可能缺少 type，不能据此推断它能离线合成。
        if (connectivity != VoiceConnectivity.ALL) return false
        val needle = query.trim()
        return (needle.isEmpty() || voice.name.contains(needle, ignoreCase = true) || voice.code.contains(needle, ignoreCase = true)) &&
            (locale.isEmpty() || locale == voice.locale || (locale == UNKNOWN_VOICE_LOCALE && voice.locale.isBlank())) &&
            (gender == -2 || if (gender == -1) voice.gender !in 1..2 else voice.gender == gender) &&
            !favorites &&
            VoiceCostInfo("费用未确认", "声明尚未接入，费用需核实").matches(cost)
    }

    fun reconcile(sources: Set<String>, complete: Boolean): VoiceFilters =
        if (complete && source.isNotEmpty() && source !in sources) copy(source = "") else this

    fun encode(): List<String> = listOf(source, connectivity.name, favorites.toString(), locale, gender.toString(), cost.name, sourceKind.name)

    companion object {
        fun decode(values: List<String>): VoiceFilters = VoiceFilters(
            source = values.getOrNull(0).orEmpty().takeIf { it.startsWith("pack:") || it.startsWith("service:") }.orEmpty(),
            connectivity = VoiceConnectivity.entries.firstOrNull { it.name == values.getOrNull(1) } ?: VoiceConnectivity.ALL,
            favorites = values.getOrNull(2) == "true",
            locale = values.getOrNull(3).orEmpty().take(32),
            gender = values.getOrNull(4)?.toIntOrNull()?.takeIf { it in setOf(-2, -1, 1, 2) } ?: -2,
            cost = VoiceCostFilter.entries.firstOrNull { it.name == values.getOrNull(5) } ?: VoiceCostFilter.ALL,
            sourceKind = VoiceSourceKind.entries.firstOrNull { it.name == values.getOrNull(6) } ?: VoiceSourceKind.ALL,
        )
    }
}

val VoiceDescriptor.sourceKey: String get() = serviceId?.let { "service:$it" } ?: "pack:$packId"

/** 按音色的合成方式汇总，隐藏或缺少账号、许可不改变联网要求。 */
data class VoiceNetworkCounts(val offline: Int, val online: Int) {
    val total: Int get() = offline + online
    val mixed: Boolean get() = offline > 0 && online > 0
    val label: String get() = when {
        mixed -> "混合 · 离线 $offline · 在线 $online"
        offline > 0 -> "离线"
        online > 0 -> "在线"
        else -> "暂无已注册音色"
    }

    val summary: String get() = if (mixed || total == 0) label else "$label · $total 个音色"

    fun includes(filter: VoiceConnectivity): Boolean = when (filter) {
        VoiceConnectivity.ALL -> true
        VoiceConnectivity.OFFLINE -> offline > 0
        VoiceConnectivity.ONLINE -> online > 0
    }
}

fun List<VoiceDescriptor>.networkCounts(): VoiceNetworkCounts {
    val online = count { it.isOnline }
    return VoiceNetworkCounts(size - online, online)
}

data class VoiceSource(val key: String, val name: String, val network: VoiceNetworkCounts) {
    val count: Int get() = network.total
    val kind: String get() = if (key.startsWith("service:")) "在线服务" else "语音包"
    fun label(duplicates: Boolean = false): String = name + " · " + kind +
        if (duplicates) " · ${key.substringAfter(':').takeLast(8)}" else ""
}

fun voiceSources(voices: List<VoiceDescriptor>): List<VoiceSource> = voices.groupBy { it.sourceKey }
    .map { (key, entries) -> VoiceSource(key, entries.first().packName, entries.networkCounts()) }

fun VoiceDescriptor.matchesVoiceQuery(query: String): Boolean {
    val needle = query.trim()
    return needle.isEmpty() || listOf(displayName, packName, engineCode, voiceCode, systemName, localeTag,
        when (gender) { 1 -> "男 male"; 2 -> "女 female"; else -> "未知" })
        .any { it.contains(needle, ignoreCase = true) }
}

data class VoiceSelectionChange(val ids: List<String>, val exceedsLimit: Boolean = false)

/** Add only visible usable candidates, retaining the original order and hidden selections. */
fun addVisibleVoices(selected: List<String>, visible: List<VoiceDescriptor>, limit: Int = Int.MAX_VALUE): VoiceSelectionChange {
    val existing = selected.toHashSet()
    val additions = visible.filter { it.usable && it.systemName !in existing }.map { it.systemName }.distinct()
    return if (additions.size > (limit - selected.size).coerceAtLeast(0)) VoiceSelectionChange(selected, true)
        else VoiceSelectionChange(selected + additions)
}

fun removeVisibleVoices(selected: List<String>, visible: List<VoiceDescriptor>): List<String> {
    val removed = visible.mapTo(HashSet()) { it.systemName }
    return selected.filterNot { it in removed }
}
