package app.noveltts.domain

enum class AttributionKind {
    /** 引语前的旁白以冒号或逗号引出，如「许山问：“……”」。 */
    LEAD_IN,

    /** 引语后的旁白点明说话人，如「“……”易心诚恳道」。 */
    TRAILING,

    /** 引语前一句旁白提到了角色，但不是引出句式。 */
    NEARBY,

    /** 没写是谁说的，沿用上一个说话人。 */
    CONTINUED,

    /** 由非 AUTO 范围的角色规则命中。 */
    LEGACY_RULE,
    UNKNOWN,
}

enum class Confidence { HIGH, MEDIUM, LOW }

data class Attribution(
    val kind: AttributionKind,
    val confidence: Confidence,
    /** 作为依据的那句旁白，最多 [EVIDENCE_CHARS] 字。 */
    val evidence: String = "",
) : java.io.Serializable {
    /** 已经配了角色，但依据不够确定，界面需要提示用户核对。 */
    val uncertain: Boolean get() = kind != AttributionKind.UNKNOWN && confidence != Confidence.HIGH

    companion object {
        const val EVIDENCE_CHARS = 20
        val UNKNOWN = Attribution(AttributionKind.UNKNOWN, Confidence.LOW)
        val LEGACY_RULE = Attribution(AttributionKind.LEGACY_RULE, Confidence.HIGH)
    }
}

/** 没写是谁说的对话怎么读。 */
enum class UnattributedPolicy {
    INHERIT,
    DEFAULT_VOICE;

    companion object {
        val DEFAULT = INHERIT
        fun fromStorage(value: String?): UnattributedPolicy =
            entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/** 角色的多个称呼存放在 [RoleRule.pattern] 里，写成「许山|师尊」这样的并列字面量，不另加字段。 */
object RoleAliases {
    private val META = Regex("""[\\^$.|?*+()\[\]{}]""")

    fun encode(aliases: List<String>): String = aliases.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .joinToString("|") { if ('｜' in it || META.containsMatchIn(it)) Regex.escape(it) else it }

    /** Only a plain list of aliases accepts the Chinese keyboard's vertical bar. */
    fun wideAlternatives(input: String): List<String>? =
        if ('｜' in input && '\\' !in input) decode(input.replace('｜', '|')) else null

    /** Active global AUTO role names and literal aliases so book discovery does not hijack configured global roles. */
    fun activeGlobalNames(ruleSet: RuleSet<RoleRule>): Set<String> {
        val groups = ruleSet.groups.associateBy { it.id }
        val names = HashSet<String>()
        ruleSet.items.forEach { rule ->
            if (!rule.enabled || rule.primaryVoiceId == null) return@forEach
            if (groups[rule.groupId]?.enabled == false) return@forEach
            if (rule.matchScope != RoleMatchScope.AUTO) return@forEach
            rule.name.trim().takeIf { it.isNotEmpty() }?.let { names += it }
            val aliases = decode(rule.pattern) ?: wideAlternatives(rule.pattern)
            if (aliases != null) aliases.forEach { alias -> alias.trim().takeIf { it.isNotEmpty() }?.let { names += it } }
            else if (rule.matchMode == RoleMatchMode.LITERAL_EXACT) rule.pattern.trim().takeIf { it.isNotEmpty() }?.let { names += it }
        }
        return names
    }

    fun matchingPattern(rule: RoleRule): String {
        if (rule.matchScope != RoleMatchScope.AUTO || rule.matchMode != RoleMatchMode.REGEX_CONTAINS) return rule.pattern
        return wideAlternatives(rule.pattern)?.let(::encode) ?: rule.pattern
    }

    /** 旧式匹配范围的角色能否直接改用 AUTO：只管对话，且匹配词是纯称呼。 */
    fun canSwitchToAuto(rule: RoleRule): Boolean =
        rule.matchScope != RoleMatchScope.AUTO && rule.onlyDialogue &&
            rule.matchMode == RoleMatchMode.REGEX_CONTAINS && decode(rule.pattern) != null

    /** 还原称呼列表；表达式不是纯字面量并列时返回 null，只能在高级规则里编辑。 */
    fun decode(pattern: String): List<String>? {
        val aliases = mutableListOf<String>()
        var rest = pattern
        while (true) {
            val alias: String
            if (rest.startsWith("\\Q")) {
                val end = rest.indexOf("\\E", 2)
                if (end < 0) return null
                alias = rest.substring(2, end)
                rest = rest.substring(end + 2)
            } else {
                alias = rest.substringBefore('|')
                if (META.containsMatchIn(alias)) return null
                rest = rest.substring(alias.length)
            }
            if (alias.isBlank()) return null
            aliases += alias
            if (rest.isEmpty()) return aliases
            if (!rest.startsWith("|")) return null
            rest = rest.substring(1)
        }
    }
}

data class SpeechUnit(val text: String, val isDialogue: Boolean)

/** [roleIndex] 指向传入 [SpeakerAttributor] 的正则列表；无法确定时为 -1。 */
class SpeakerDecision(val roleIndex: Int, val attribution: Attribution)

/**
 * 按段落判定每句引语的说话人。只使用用户建好的 AUTO 角色，不猜测新人物。
 *
 * 判定顺序：明确说话证据（前后冲突则放弃）> 不确定的动作/提及 > 纯旁白段主语承接 / 沿用与问答轮转。
 * 引语内部出现的名字不算证据，开头被称呼的角色还会被排除，避免把「易心，当初……」读成易心自己的声音。
 *
 * @param regexes 每个 AUTO 角色的称呼正则，无效正则传 null。
 */
class SpeakerAttributor(
    regexes: List<Regex?>,
    private val policy: UnattributedPolicy,
    preferredRoles: Set<Int> = emptySet(),
    private val roleIds: List<String> = emptyList(),
    initialCarryover: DialogueCarryover? = null,
    private val roleGenders: List<VoicePreference> = emptyList(),
    cueWords: CueWords = CueWords.DEFAULT,
) {
    private val cues = CueMatcher.forWords(cueWords)
    private val evidence = SpeakerEvidence(regexes, preferredRoles, cues)
    private var last = NONE
    private var other = NONE
    private var narrationActor = NONE
    private var lastActor = NONE
    private var lastMale = NONE
    private var lastFemale = NONE
    private var lastPronounActor = NONE
    private var lastPronounChar: Char? = null
    private var narrationGap = 0
    private var previousParagraphHadDialogue = false
    private var consecutiveBareTurns = 0

    init {
        if (policy == UnattributedPolicy.INHERIT && initialCarryover != null && roleIds.isNotEmpty()) {
            val idToIndex = roleIds.withIndex().associate { it.value to it.index }
            last = initialCarryover.lastRoleId?.let(idToIndex::get) ?: NONE
            other = initialCarryover.otherRoleId?.let(idToIndex::get) ?: NONE
            narrationActor = initialCarryover.narrationActorRoleId?.let(idToIndex::get) ?: NONE
            lastActor = initialCarryover.lastActorRoleId?.let(idToIndex::get) ?: (if (narrationActor != NONE) narrationActor else last)
            lastMale = initialCarryover.lastMaleRoleId?.let(idToIndex::get) ?: NONE
            lastFemale = initialCarryover.lastFemaleRoleId?.let(idToIndex::get) ?: NONE
            lastPronounActor = initialCarryover.lastPronounRoleId?.let(idToIndex::get) ?: NONE
            lastPronounChar = if (lastPronounActor != NONE) initialCarryover.lastPronounChar else null
            narrationGap = initialCarryover.narrationGap.coerceAtLeast(0)
            consecutiveBareTurns = initialCarryover.consecutiveBareTurns.coerceAtLeast(0)
            previousParagraphHadDialogue = last != NONE && narrationGap == 0
        }
    }

    /** Export minimal in-memory state for sequential external-reader requests. */
    fun exportCarryover(): DialogueCarryover? {
        if (policy != UnattributedPolicy.INHERIT || roleIds.isEmpty()) return null
        val carryover = DialogueCarryover(
            lastRoleId = roleIds.getOrNull(last),
            otherRoleId = roleIds.getOrNull(other),
            narrationActorRoleId = roleIds.getOrNull(narrationActor),
            narrationGap = narrationGap,
            consecutiveBareTurns = consecutiveBareTurns,
            lastActorRoleId = roleIds.getOrNull(lastActor),
            lastMaleRoleId = roleIds.getOrNull(lastMale),
            lastFemaleRoleId = roleIds.getOrNull(lastFemale),
            lastPronounRoleId = roleIds.getOrNull(lastPronounActor),
            lastPronounChar = if (lastPronounActor != NONE) lastPronounChar else null,
        )
        return carryover.takeUnless { it.isEmpty }
    }

    /** 逐段调用，顺序必须与原文一致；旁白单元对应 null。 */
    fun paragraph(units: List<SpeechUnit>): List<SpeakerDecision?> {
        if (units.none { it.isDialogue }) {
            val raw = units.joinToString("") { it.text }
            if (policy != UnattributedPolicy.INHERIT || SpeechCues.isChapterOrSceneBreak(raw) || SpeechCues.hasCrowdCue(raw, cues)) {
                reset()
            } else {
                narrationGap++
                val namedActor = evidence.narrationActor(raw)
                val actor = when {
                    namedActor != null -> namedActor
                    SpeechCues.hasUnknownActorIntro(raw) -> {
                        reset()
                        return List(units.size) { null }
                    }
                    narrationGap <= MAX_NARRATION_GAP -> evidence.pronounCue(raw)?.let { cue ->
                        resolvePronoun(cue, emptySet())?.also { recordPronounResolution(it, cue.pronoun) }
                    }
                    else -> null
                }
                if (actor != null) {
                    narrationActor = actor
                    if (namedActor != null) recordActor(actor, explicit = true) else recordActor(actor, explicit = false)
                    if (narrationGap >= MAX_NARRATION_GAP) {
                        last = NONE
                        other = NONE
                        consecutiveBareTurns = 0
                    }
                } else if (narrationGap >= MAX_NARRATION_GAP) {
                    reset()
                } else {
                    narrationActor = NONE
                }
                previousParagraphHadDialogue = false
            }
            return List(units.size) { null }
        }
        var dialogueSeen = false
        val decisions = units.mapIndexed { index, unit ->
            if (!unit.isDialogue) return@mapIndexed null
            val before = units.getOrNull(index - 1)?.takeUnless { it.isDialogue }?.text
            val after = units.getOrNull(index + 1)?.takeUnless { it.isDialogue }?.text
            val lead = if (before != null && units.getOrNull(index - 2)?.isDialogue == true)
                bridge(before).second else before
            val trailing = if (after != null && units.getOrNull(index + 2)?.isDialogue == true)
                bridge(after).first else after
            val decision = decide(unit.text, lead, trailing, canInherit = previousParagraphHadDialogue || dialogueSeen)
            dialogueSeen = true
            when {
                decision.roleIndex != NONE -> {
                    remember(decision.roleIndex)
                    recordActor(decision.roleIndex, explicit = decision.attribution.confidence == Confidence.HIGH)
                    if (before != null || after != null) {
                        consecutiveBareTurns = 0
                    } else {
                        consecutiveBareTurns++
                    }
                    narrationActor = NONE
                    narrationGap = 0
                }
                // 旁白交代了一个没建角色的说话人，后面的话不能再算到之前那位头上。
                before != null || after != null -> reset()
                else -> {
                    narrationActor = NONE
                }
            }
            decision
        }
        previousParagraphHadDialogue = true
        return decisions
    }

    /** Separate a trailing attribution from the next quote's lead-in, supporting both colon and comma bridges. */
    private fun bridge(narration: String): Pair<String?, String> {
        val trimmed = narration.trimEnd()
        val lastStop = trimmed.indexOfLast { it in SENTENCE_ENDS }
        if (lastStop in 0 until trimmed.lastIndex) {
            val prefix = trimmed.substring(0, lastStop + 1).trim()
            val suffix = trimmed.substring(lastStop + 1).trim()
            if (prefix.isNotEmpty() && suffix.isNotEmpty()) return prefix to suffix
        }
        if (trimmed.lastOrNull() !in COLONS) {
            // Comma-ended split quote ("前半句，" 陆野笑道， "后半句。") shares the same speaker on both sides.
            return narration to narration
        }
        val split = narration.indexOfLast { it == '，' || it == ',' }
        if (split < 0) return null to narration
        val prefix = narration.substring(0, split)
        val suffix = narration.substring(split + 1)
        val prior = evidence.explicit(firstSentence(prefix), emptySet())
        if (prior.conflict || prior.speakers.isEmpty()) return null to narration
        val next = evidence.explicit(lastSentence(suffix), emptySet())
        return prefix to if (next.speakers.isNotEmpty()) suffix else narration
    }

    private fun decide(quote: String, before: String?, after: String?, canInherit: Boolean): SpeakerDecision {
        val barred = evidence.vocatives(quote)
        val lead = before?.trimEnd()
        val previous = lead?.let(::lastSentence)
        val following = after?.let(::firstSentence)
        // A completed narration sentence can describe the preceding quote, so it is only a weak lead.
        val front = if (previous != null && lead.lastOrNull() !in SENTENCE_ENDS)
            evidence.explicit(previous, barred) else SpeakerEvidence.Result()
        val back = following?.let { evidence.explicit(it, barred) } ?: SpeakerEvidence.Result()
        val speakers = front.speakers + back.speakers
        if (speakers.size > 1) return SpeakerDecision(NONE, Attribution.UNKNOWN)
        if (!front.conflict && !back.conflict) {
            speakers.singleOrNull()?.let { speaker ->
                val fromFront = speaker in front.speakers
                return decision(speaker, if (fromFront) AttributionKind.LEAD_IN else AttributionKind.TRAILING,
                    Confidence.HIGH, if (fromFront) previous.orEmpty() else following.orEmpty())
            }
        }
        if (!front.conflict && !back.conflict) {
            if (previous != null && !front.blocksWeak && lead.lastOrNull() in LEAD_IN_ENDINGS) {
                evidence.weak(previous, reverse = true, barred)?.let {
                    return decision(it, AttributionKind.LEAD_IN, Confidence.MEDIUM, previous)
                }
            }
            if (following != null && !back.blocksWeak) {
                evidence.weak(following, reverse = false, barred)?.let {
                    return decision(it, AttributionKind.TRAILING, Confidence.MEDIUM, following)
                }
            }
            if (previous != null && !front.blocksWeak) {
                evidence.weak(previous, reverse = true, barred)?.let {
                    return decision(it, AttributionKind.NEARBY, Confidence.MEDIUM, previous)
                }
            }
        }
        // Guarded pronoun coreference (他/她) when no known character spoke in adjacent narration.
        if (policy == UnattributedPolicy.INHERIT && speakers.isEmpty() && (before != null || after != null)) {
            val frontCue = if (previous != null && !back.conflict) evidence.pronounCue(previous) else null
            val backCue = if (following != null && !front.conflict) evidence.pronounCue(following) else null
            if (frontCue != null && backCue != null && frontCue.pronoun != backCue.pronoun) {
                return SpeakerDecision(NONE, Attribution.UNKNOWN)
            }
            val intraParagraphActor = lead?.let(::priorSentenceActor) ?: NONE
            if (frontCue != null && previous != null) {
                resolvePronoun(frontCue, barred, intraParagraphActor)?.let { resolved ->
                    recordPronounResolution(resolved, frontCue.pronoun)
                    val kind = if (lead.lastOrNull() in LEAD_IN_ENDINGS) AttributionKind.LEAD_IN else AttributionKind.NEARBY
                    return decision(resolved, kind, Confidence.MEDIUM, previous)
                }
            }
            if (backCue != null && following != null) {
                resolvePronoun(backCue, barred, intraParagraphActor)?.let { resolved ->
                    recordPronounResolution(resolved, backCue.pronoun)
                    return decision(resolved, AttributionKind.TRAILING, Confidence.MEDIUM, following)
                }
            }
        }
        if (front.conflict || back.conflict) return SpeakerDecision(NONE, Attribution.UNKNOWN)
        if (policy == UnattributedPolicy.INHERIT && before == null && after == null) {
            // Immediately preceding narration-only paragraph had a single clear acting subject.
            if (narrationActor != NONE && narrationActor !in barred) {
                return SpeakerDecision(narrationActor, Attribution(AttributionKind.NEARBY, Confidence.MEDIUM))
            }
            if (canInherit && last != NONE && consecutiveBareTurns < MAX_BARE_TURNS) {
                if (last !in barred) return SpeakerDecision(last, Attribution(AttributionKind.CONTINUED, Confidence.MEDIUM))
                if (other != NONE && other !in barred) return SpeakerDecision(other, Attribution(AttributionKind.CONTINUED, Confidence.LOW))
            }
        }
        return SpeakerDecision(NONE, Attribution.UNKNOWN)
    }

    private fun decision(role: Int, kind: AttributionKind, confidence: Confidence, text: String) =
        SpeakerDecision(role, Attribution(kind, confidence, text.take(Attribution.EVIDENCE_CHARS)))

    private fun priorSentenceActor(lead: String): Int {
        val trimmed = lead.trimEnd()
        val end = trimmed.trimEnd { it in SENTENCE_ENDS }
        val prevStop = end.indexOfLast { it in SENTENCE_ENDS }
        if (prevStop <= 0) return NONE
        val beforeLast = end.substring(0, prevStop + 1).trim()
        val prior = lastSentence(beforeLast)
        if (prior.isBlank() || SpeechCues.isChapterOrSceneBreak(prior) ||
            SpeechCues.hasCrowdCue(prior, cues) || SpeechCues.hasUnknownActorIntro(prior)
        ) return NONE
        return evidence.narrationActor(prior) ?: NONE
    }

    private fun isUnspecifiedGender(roleIndex: Int): Boolean {
        val pref = roleGenders.getOrNull(roleIndex)
        return pref == null || pref == VoicePreference.UNSPECIFIED || pref == VoicePreference.ANY
    }

    private fun conflictsWithPreviousPronoun(roleIndex: Int, pronoun: Char): Boolean =
        isUnspecifiedGender(roleIndex) && lastPronounActor == roleIndex && lastPronounChar != null && lastPronounChar != pronoun

    private fun recordPronounResolution(roleIndex: Int, pronoun: Char) {
        if (isUnspecifiedGender(roleIndex)) {
            lastPronounActor = roleIndex
            lastPronounChar = pronoun
        }
    }

    private fun resolvePronoun(
        cue: SpeakerEvidence.PronounCue,
        barred: Set<Int>,
        immediateActor: Int = NONE,
    ): Int? {
        val blocked = barred + cue.excludedOwners
        val expectedGender = when (cue.pronoun) {
            '他' -> VoicePreference.MALE
            '她' -> VoicePreference.FEMALE
            else -> return null
        }
        val oppositeGender = if (expectedGender == VoicePreference.MALE) VoicePreference.FEMALE else VoicePreference.MALE
        val lastSameGender = if (expectedGender == VoicePreference.MALE) lastMale else lastFemale
        val fg = if (immediateActor != NONE) immediateActor else narrationActor

        // 1. Respect an immediate foreground actor before consulting older gender pointers.
        if (fg != NONE && fg !in blocked) {
            val fgGender = roleGenders.getOrNull(fg)
            when {
                fgGender == expectedGender -> return fg
                fgGender == oppositeGender -> {
                    // Explicit gender contradiction with foreground actor -> allow unique opposite-gender partner.
                    if (lastSameGender != NONE && lastSameGender != fg && lastSameGender !in blocked) return lastSameGender
                    return null
                }
                else -> {
                    // Foreground actor has unspecified gender: do NOT let an older same-gender candidate hijack it.
                    if (lastSameGender != NONE && lastSameGender != fg && lastSameGender !in blocked) return null
                    if (conflictsWithPreviousPronoun(fg, cue.pronoun)) return null
                    return fg
                }
            }
        }

        // 2. No foreground narration actor: prefer unique gender-matched recent speaker unless an unspecified lastActor competes.
        if (lastSameGender != NONE && lastSameGender !in blocked) {
            if (lastActor != NONE && lastActor != lastSameGender && lastActor !in blocked && isUnspecifiedGender(lastActor)) {
                return null
            }
            return lastSameGender
        }

        // 3. Fallback to recent unspecified actor if gender doesn't contradict and doesn't flip pronouns.
        if (lastActor != NONE && lastActor !in blocked && roleGenders.getOrNull(lastActor) != oppositeGender) {
            if (conflictsWithPreviousPronoun(lastActor, cue.pronoun)) return null
            return lastActor
        }
        return null
    }

    private fun recordActor(roleIndex: Int, explicit: Boolean = true) {
        if (explicit && roleIndex != lastActor) {
            lastPronounActor = NONE
            lastPronounChar = null
        }
        lastActor = roleIndex
        when (roleGenders.getOrNull(roleIndex)) {
            VoicePreference.MALE -> lastMale = roleIndex
            VoicePreference.FEMALE -> lastFemale = roleIndex
            else -> Unit
        }
    }

    private fun remember(roleIndex: Int) {
        if (roleIndex != last) other = last
        last = roleIndex
    }

    private fun reset() {
        last = NONE
        other = NONE
        narrationActor = NONE
        lastActor = NONE
        lastMale = NONE
        lastFemale = NONE
        lastPronounActor = NONE
        lastPronounChar = null
        narrationGap = 0
        previousParagraphHadDialogue = false
        consecutiveBareTurns = 0
    }

    companion object {
        private const val NONE = -1
        private const val MAX_NARRATION_GAP = 2
        private const val MAX_BARE_TURNS = 6
        private val SENTENCE_ENDS = setOf('。', '！', '？', '!', '?', '；', ';', '…')
        private val COLONS = setOf('：', ':')
        private val LEAD_IN_ENDINGS = setOf('：', ':', '，', ',')

        /** 把正文切成段落，每段再切成旁白 / 引语单元；引号不跨段，未闭合的引语到段尾为止，句内强调短引号保持旁白。 */
        fun paragraphs(text: String, quotePairs: Map<Char, Char>, cueWords: CueWords = CueWords.DEFAULT): List<List<SpeechUnit>> {
            val cues = CueMatcher.forWords(cueWords)
            return text.split('\n').map { units(it, quotePairs, cues) }.filter { it.isNotEmpty() }
        }

        private fun units(paragraph: String, quotePairs: Map<Char, Char>, cues: CueMatcher): List<SpeechUnit> {
            val units = mutableListOf<SpeechUnit>()
            var cursor = 0
            var quoteStart = -1
            var closing: Char? = null
            var index = 0
            while (index < paragraph.length) {
                val char = paragraph[index]
                if (quoteStart < 0) {
                    val close = quotePairs[char]
                    if (close != null) {
                        val closeIndex = paragraph.indexOf(close, index + 1)
                        if (closeIndex > index && SpeechCues.isInlineQuote(paragraph, index, closeIndex, cues)) {
                            index = closeIndex + 1
                            continue
                        }
                        units += SpeechUnit(paragraph.substring(cursor, index), isDialogue = false)
                        quoteStart = index + 1
                        closing = close
                    }
                } else if (char == closing) {
                    units += SpeechUnit(paragraph.substring(quoteStart, index), isDialogue = true)
                    cursor = index + 1
                    quoteStart = -1
                }
                index++
            }
            units += if (quoteStart >= 0) SpeechUnit(paragraph.substring(quoteStart), isDialogue = true)
            else SpeechUnit(paragraph.substring(cursor), isDialogue = false)
            return units.filter { it.text.isNotBlank() }
        }

        private fun lastSentence(text: String): String {
            val trimmed = text.trimEnd().trimEnd { it in SENTENCE_ENDS }
            return trimmed.substring(trimmed.indexOfLast { it in SENTENCE_ENDS } + 1).trim()
        }

        private fun firstSentence(text: String): String {
            val trimmed = text.trimStart()
            val end = trimmed.indexOfFirst { it in SENTENCE_ENDS }
            return (if (end < 0) trimmed else trimmed.substring(0, end)).trim()
        }
    }
}
