package app.noveltts.data.voicepack

/** 语音包音色语种分类（保守策略：未标注语种归为 [UNKNOWN]，绝不被一键语种预设隐藏）。 */
enum class VoiceLocaleBucket {
    ZH_CN,
    ZH_HK_TW_YUE,
    NON_ZH,
    UNKNOWN,
}

/** 面向大型语音包的一键语种隐藏预设。 */
enum class VoiceHidePreset(val label: String) {
    ONLY_ZH_CN("仅保留中文"),
    HIDE_NON_ZH("隐藏非中文"),
    HIDE_CANTONESE_HK_TW("隐藏粤语/港台"),
}

object VoiceLocaleCuration {
    private val UNKNOWN_TOKENS = setOf("", "und", "unknown", "default", "auto", "*", "none", "null")
    private val BCP47_PATTERN = Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$")

    fun classifyLocale(rawLocale: String?): VoiceLocaleBucket {
        val normalized = rawLocale?.trim()?.replace('_', '-')?.lowercase().orEmpty()
        if (normalized in UNKNOWN_TOKENS || !BCP47_PATTERN.matches(normalized)) {
            return VoiceLocaleBucket.UNKNOWN
        }
        return when {
            normalized == "zh-hk" || normalized.startsWith("zh-hk-") ||
                normalized == "zh-tw" || normalized.startsWith("zh-tw-") ||
                normalized == "zh-mo" || normalized.startsWith("zh-mo-") ||
                normalized == "zh-hant" || normalized.startsWith("zh-hant-") ||
                normalized == "yue" || normalized.startsWith("yue-") -> VoiceLocaleBucket.ZH_HK_TW_YUE

            normalized == "zh" || normalized == "zh-cn" || normalized.startsWith("zh-cn-") ||
                normalized == "zh-hans" || normalized.startsWith("zh-hans-") ||
                normalized == "cmn" || normalized.startsWith("cmn-") -> VoiceLocaleBucket.ZH_CN

            else -> VoiceLocaleBucket.NON_ZH
        }
    }

    /**
     * 计算指定预设将要隐藏的音色 ID 列表（仅包含当前未隐藏的音色）。
     *
     * 安全保护：
     * - [VoiceLocaleBucket.UNKNOWN] 永不进入隐藏集合，避免未标注语种的语音包被误清空。
     * - [VoiceHidePreset.ONLY_ZH_CN] 仅在当前包至少存在 1 个 [VoiceLocaleBucket.ZH_CN] 音色时生效。
     */
    fun targetsForPreset(voices: List<VoiceDescriptor>, preset: VoiceHidePreset): List<String> {
        val active = voices.filter { it.userEnabled }
        if (active.isEmpty()) return emptyList()
        return when (preset) {
            VoiceHidePreset.HIDE_NON_ZH ->
                active.filter { classifyLocale(it.localeTag) == VoiceLocaleBucket.NON_ZH }.map { it.systemName }

            VoiceHidePreset.HIDE_CANTONESE_HK_TW ->
                active.filter { classifyLocale(it.localeTag) == VoiceLocaleBucket.ZH_HK_TW_YUE }.map { it.systemName }

            VoiceHidePreset.ONLY_ZH_CN -> {
                val hasZhCn = voices.any { classifyLocale(it.localeTag) == VoiceLocaleBucket.ZH_CN }
                if (!hasZhCn) emptyList()
                else active.filter {
                    val bucket = classifyLocale(it.localeTag)
                    bucket == VoiceLocaleBucket.NON_ZH || bucket == VoiceLocaleBucket.ZH_HK_TW_YUE
                }.map { it.systemName }
            }
        }
    }

    /** 统一已绑定音色的展示名：被用户隐藏时显式附加「（已隐藏）」。 */
    fun displayLabel(voice: VoiceDescriptor): String =
        if (!voice.userEnabled) "${voice.displayName}（已隐藏）" else voice.displayName
}
