package app.noveltts.domain

import java.io.Serializable
import java.util.UUID

/**
 * Five cue categories aligned 1-to-1 with NovelTTS's built-in recognition foundation:
 * built-in defaults stay authoritative in code, while user profiles store compact add/remove overlays.
 */
enum class CueGroup(
    val title: String,
    val shortTitle: String,
    val hint: String,
    val example: String,
) {
    SPEECH_VERBS(
        title = "说话动词",
        shortTitle = "说话动词",
        hint = "引出或收尾对白，人物归属、句内引用过滤与候选发现共用。",
        example = "打字道、传音道、私聊道、恳请道、叫喊道",
    ),
    MANNER_MODIFIERS(
        title = "动作与情绪修饰",
        shortTitle = "动作修饰",
        hint = "修饰说话动作与神态，单独出现不等于开口说话；候选发现同步剥离。",
        example = "敲键盘、传音入密、没好气、眯眼轻笑",
    ),
    SELF_POSSESSIVES(
        title = "本人身心与声音",
        shortTitle = "身心声音",
        hint = "用于「某人的…」放行自身心理、神态与声线，省略开头的「的」。",
        example = "识海、神魂、元神、丹田、机械音",
    ),
    TITLES(
        title = "称谓与职业头衔",
        shortTitle = "称谓头衔",
        hint = "相邻「头衔 + 真名」自动合并归真名，并识别具名称谓。",
        example = "执事、堂主、大祭司、剑仙、舰长",
    ),
    CROWD_CUES(
        title = "群像与场景重置",
        shortTitle = "群像场景",
        hint = "出现时重置上一说话人承接，并禁止作为人物候选入表。",
        example = "公屏、评论区、聊天室、众修士、系统提示",
    );

    fun builtInWords(): List<String> = when (this) {
        SPEECH_VERBS -> SpeechCues.DEFAULT_SPEECH_VERBS
        MANNER_MODIFIERS -> SpeechCues.DEFAULT_MANNER_MODIFIERS
        SELF_POSSESSIVES -> SpeechCues.DEFAULT_SELF_POSSESSIVES
        TITLES -> SpeechCues.DEFAULT_TITLES
        CROWD_CUES -> SpeechCues.DEFAULT_CROWD_CUES
    }

    fun normalizeWord(raw: String, allowBuiltInRemoval: Boolean = false): String {
        val word = raw.trim()
        require(word.length in 1..MAX_WORD_LEN && word.all { it.isLetter() }) {
            "$title 每词限 1–$MAX_WORD_LEN 个汉字或字母，不能包含符号或正则"
        }
        if (allowBuiltInRemoval) return word
        require(word !in EXACT_STOP_WORDS) { "「$word」属于句法虚词、否定词或代词，不能作为$title" }
        require(NEGATION_PREFIXES.none { word.startsWith(it) }) { "「$word」包含否定前缀，请只填写正向线索词" }
        when (this) {
            SELF_POSSESSIVES -> {
                require(word.length >= 2 && !word.startsWith('的')) { "$title 请填至少两字的词，且省略开头的「的」" }
                require(word !in OTHER_PERSON_NOUNS) { "「$word」表示他人关系，不能放行作为本人身心词" }
            }
            TITLES, CROWD_CUES -> {
                require(word.length >= 2) { "$title 请填至少两字的词" }
            }
            SPEECH_VERBS, MANNER_MODIFIERS -> Unit
        }
        return word
    }

    fun parseBatch(raw: String): List<String> {
        require(raw.length <= MAX_BATCH_INPUT) { "$title 输入过长" }
        val words = raw.split('|', '｜', '、', ',', '，', '\n', '\r')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
        require(words.size <= MAX_WORDS_PER_GROUP) { "$title 最多 $MAX_WORDS_PER_GROUP 个词" }
        return words.map { normalizeWord(it) }
    }

    fun normalizePatch(patch: CueGroupPatch): CueGroupPatch {
        require(patch.added.size <= MAX_WORDS_PER_GROUP) { "$title 补充词最多 $MAX_WORDS_PER_GROUP 个" }
        require(patch.removed.size <= MAX_WORDS_PER_GROUP) { "$title 屏蔽词最多 $MAX_WORDS_PER_GROUP 个" }
        val added = patch.added.map { normalizeWord(it) }.distinct()
        val builtIn = builtInWords().toSet()
        val removed = if (!patch.includeBuiltin) {
            emptyList()
        } else {
            patch.removed.map { normalizeWord(it, allowBuiltInRemoval = true) }
                .filter { it in builtIn && it !in added }
                .distinct()
        }
        return CueGroupPatch(
            includeBuiltin = patch.includeBuiltin,
            added = added,
            removed = removed,
        )
    }

    companion object {
        const val MAX_WORD_LEN = 12
        const val MAX_WORDS_PER_GROUP = 300
        const val MAX_BATCH_INPUT = 4000

        /** Exact pure syntax/negation/pronoun/preposition words blocked from user additions; compound verbs like 请求道/叫喊道/没好气 remain allowed. */
        private val EXACT_STOP_WORDS = setOf(
            "的", "地", "得", "了", "着", "著", "过",
            "我", "你", "您", "他", "她", "它", "咱", "他们", "她们", "他們", "她們", "我们", "你们",
            "不", "没", "沒", "没有", "沒有", "未", "并未", "並未", "不肯", "不愿", "不願", "不再", "不敢", "拒绝", "拒絕",
            "听", "聽", "听到", "聽到", "听见", "聽見", "听完", "聽完", "听罢", "聽罷", "闻言", "聞言",
            "对", "對", "向", "朝", "冲", "衝", "跟", "与", "與", "和", "让", "讓", "被", "把", "将", "叫", "请", "請",
            "想起", "回忆", "回憶", "记得", "記得", "听说", "聽說",
        )

        private val NEGATION_PREFIXES = listOf(
            "没有", "沒有", "并未", "並未", "未曾", "从未", "從未", "不曾",
            "不肯", "不愿", "不願", "不再", "不敢", "拒绝", "拒絕",
        )

        private val OTHER_PERSON_NOUNS = setOf(
            "朋友", "父亲", "母亲", "爸爸", "妈妈", "哥哥", "姐姐", "弟弟", "妹妹",
            "师父", "师傅", "师兄", "师姐", "师弟", "师妹", "老师", "同伴", "伙伴",
            "队友", "对手", "敌人", "客人", "主人", "孩子", "儿子", "女儿", "丈夫", "妻子", "老公", "老婆", "手下", "属下",
        )
    }
}

/** Compact delta applied on top of repository built-in cue words for one CueGroup. */
data class CueGroupPatch(
    val includeBuiltin: Boolean = true,
    val added: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
) : Serializable {
    val isDefault: Boolean get() = includeBuiltin && added.isEmpty() && removed.isEmpty()
}

/** Lightweight serializable overlay passed through RuleWork / RuleWire to :rules worker. */
data class CueWords(
    val groups: List<CueGroupPatch> = List(CueGroup.entries.size) { CueGroupPatch() },
) : Serializable {
    operator fun get(group: CueGroup): CueGroupPatch = groups[group.ordinal]

    val isDefault: Boolean get() = groups.all { it.isDefault }

    val addedCount: Int get() = groups.sumOf { it.added.size }
    val removedCount: Int get() = groups.sumOf { it.removed.size }
    val disabledBuiltinCount: Int get() = groups.count { !it.includeBuiltin }

    fun withPatch(group: CueGroup, patch: CueGroupPatch): CueWords =
        CueWords(groups.mapIndexed { idx, cur -> if (idx == group.ordinal) group.normalizePatch(patch) else cur })

    fun summary(): String {
        val parts = buildList {
            if (addedCount > 0) add("补充 $addedCount 词")
            if (removedCount > 0) add("屏蔽 $removedCount 词")
            if (disabledBuiltinCount > 0) add("$disabledBuiltinCount 组停用内置")
        }
        return if (parts.isEmpty()) "与内置默认一致" else parts.joinToString(" · ")
    }

    fun fingerprint(): String = groups.joinToString("|") { p ->
        "${if (p.includeBuiltin) 1 else 0}:${p.added.joinToString(",")}-${p.removed.joinToString(",")}"
    }

    companion object {
        val DEFAULT = CueWords()

        fun normalize(patches: List<CueGroupPatch>): CueWords {
            require(patches.size == CueGroup.entries.size) { "识别词表分组不完整" }
            return CueWords(CueGroup.entries.map { it.normalizePatch(patches[it.ordinal]) })
        }

        fun of(vararg entries: Pair<CueGroup, CueGroupPatch>): CueWords {
            val map = entries.toMap()
            return normalize(CueGroup.entries.map { map[it] ?: CueGroupPatch() })
        }
    }
}

data class CueProfile(
    val name: String,
    val words: CueWords,
    val id: String = UUID.randomUUID().toString(),
)

data class CueProfiles(
    val items: List<CueProfile> = emptyList(),
    val activeId: String = "",
) {
    val active: CueProfile? get() = items.firstOrNull { it.id == activeId }
    val words: CueWords get() = active?.words ?: CueWords.DEFAULT

    fun save(profile: CueProfile, activate: Boolean = true): CueProfiles {
        val updated = if (items.any { it.id == profile.id }) items.map { if (it.id == profile.id) profile else it }
        else items + profile
        return CueProfiles(updated, if (activate) profile.id else activeId)
    }

    fun remove(id: String): CueProfiles =
        CueProfiles(items.filterNot { it.id == id }, if (activeId == id) "" else activeId)
}

/** Resolved literal matcher compiled from repository built-ins + user overlay; zero regex backtracking. */
internal class CueMatcher private constructor(private val source: CueWords) {
    private fun resolveSet(group: CueGroup, base: Collection<String>): Set<String> {
        val patch = source[group]
        val out = LinkedHashSet<String>()
        if (patch.includeBuiltin) {
            for (w in base) if (w !in patch.removed) out.add(w)
        }
        out.addAll(patch.added)
        return out
    }

    private val verbs: Set<String> = resolveSet(CueGroup.SPEECH_VERBS, SpeechCues.DEFAULT_SPEECH_VERBS)
    private val modifiers: Map<Char, List<String>> =
        resolveSet(CueGroup.MANNER_MODIFIERS, SpeechCues.DEFAULT_MANNER_MODIFIERS).groupBy { it.first() }
    private val discoveryManners: Set<String> =
        resolveSet(CueGroup.MANNER_MODIFIERS, CharacterDiscovery.DEFAULT_MANNER_WORDS)
    private val selfWords: Map<Char, List<String>> =
        resolveSet(CueGroup.SELF_POSSESSIVES, SpeechCues.DEFAULT_SELF_POSSESSIVES).groupBy { it.first() }

    val occupationTitles: Set<String> = resolveSet(CueGroup.TITLES, SpeechCues.OCCUPATION_TITLES)
    val titleSuffixes: List<String> =
        resolveSet(CueGroup.TITLES, SpeechCues.TITLE_SUFFIXES).sortedByDescending(String::length)
    val leadingTitles: List<String> =
        resolveSet(CueGroup.TITLES, SpeechCues.LEADING_APPOSITIVES).sortedByDescending(String::length)
    private val allTitles: Set<String> = occupationTitles + titleSuffixes + leadingTitles

    private val crowdCues: List<String> =
        resolveSet(CueGroup.CROWD_CUES, SpeechCues.DEFAULT_CROWD_CUES).sortedByDescending(String::length)
    private val crowdSet: Set<String> = crowdCues.toSet()

    fun speechStart(text: String): Int? {
        val end = text.length
        if (end == 0 || verbs.isEmpty()) return null
        val progressive = text.endsWith('着') || text.endsWith('著')
        for (i in maxOf(0, end - (CueGroup.MAX_WORD_LEN + 1)) until end) {
            if (text.substring(i) in verbs || (progressive && i < end - 1 && text.substring(i, end - 1) in verbs)) {
                return i
            }
        }
        return null
    }

    fun isSelfPossessive(after: String): Boolean = after.length > 1 && after[0] == '的' &&
        selfWords[after[1]]?.any { after.startsWith(it, 1) } == true

    fun isTitle(token: String): Boolean = token in allTitles

    fun hasCrowdCue(text: String): Boolean = crowdCues.any { text.contains(it) }

    fun isCrowdWord(name: String): Boolean = name in crowdSet

    fun isMannerWord(name: String): Boolean = name in discoveryManners

    fun stripMannerSuffix(text: String): String? {
        if (discoveryManners.isEmpty()) return null
        val hasDi = text.endsWith('地')
        val core = if (hasDi) text.dropLast(1) else text
        val maxLen = minOf(CueGroup.MAX_WORD_LEN, core.length)
        for (len in maxLen downTo 2) {
            val cut = core.length - len
            if (cut != 0 && cut < 2) continue
            if (core.substring(cut) in discoveryManners) {
                return core.substring(0, cut).trim()
            }
        }
        return null
    }

    fun modified(text: String, ending: Regex? = null): Boolean {
        val reached = BooleanArray(text.length + 1)
        reached[0] = true
        for (i in text.indices) {
            if (!reached[i]) continue
            if (ending != null && ending.matchAt(text, i) != null) return true
            if (text[i] in " \t\n\u000B\u000C\r") reached[i + 1] = true
            modifiers[text[i]]?.forEach { if (text.startsWith(it, i)) reached[i + it.length] = true }
        }
        return ending == null && reached.last()
    }

    companion object {
        val DEFAULT = CueMatcher(CueWords.DEFAULT)
        @Volatile private var recent = DEFAULT

        fun forWords(words: CueWords): CueMatcher {
            if (words == CueWords.DEFAULT || words.isDefault) return DEFAULT
            return recent.takeIf { it.source == words } ?: CueMatcher(words).also { recent = it }
        }
    }
}
