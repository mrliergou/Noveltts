package app.noveltts.domain

/** Local, bounded evidence from configured names only; this does not discover characters. */
internal class SpeakerEvidence(
    regexes: List<Regex?>,
    private val preferredRoles: Set<Int> = emptySet(),
    private val cues: CueMatcher = CueMatcher.forWords(CueWords.DEFAULT),
) {
    data class Mention(val start: Int, val end: Int, val owners: Set<Int>) {
        val owner: Int? get() = owners.singleOrNull()
    }

    data class Matches(val mentions: List<Mention>, val overflow: Boolean = false)
    data class Result(
        val speakers: Set<Int> = emptySet(),
        val blocksWeak: Boolean = false,
        val conflict: Boolean = false,
    )

    private val names = regexes.map { regex ->
        regex ?: return@map null
        val aliases = RoleAliases.decode(regex.pattern) ?: return@map regex
        Regex(RoleAliases.encode(aliases.sortedByDescending(String::length)), regex.options)
    }

    fun mentions(text: String): Matches {
        if (text.length > MAX_CLAUSE_CHARS) return Matches(emptyList(), overflow = true)
        val found = mutableListOf<Mention>()
        names.forEachIndexed { index, regex ->
            var match = regex?.find(text)
            // Preserve the previous behavior of ignoring empty AUTO matches.
            if (match?.value?.isEmpty() == true) return@forEachIndexed
            while (match != null) {
                if (match.value.isNotEmpty()) {
                    found += Mention(match.range.first, match.range.last + 1, setOf(index))
                    if (found.size > MAX_MENTIONS) return Matches(emptyList(), overflow = true)
                }
                match = match.next()
            }
        }
        val resolved = mutableListOf<Mention>()
        // Book mentions shadow overlapping global mentions, without resolving ambiguity within either scope.
        val preferred = found.filter { it.owner in preferredRoles }
        val effective = found.filter { hit -> hit.owner in preferredRoles || preferred.none {
            it.start < hit.end && hit.start < it.end
        } }
        effective.sortedWith(compareBy<Mention> { it.start }.thenByDescending { it.end }).forEach { hit ->
            val prior = resolved.lastOrNull()
            when {
                prior == null || hit.start >= prior.end -> resolved += hit
                hit.start == prior.start && hit.end == prior.end ->
                    resolved[resolved.lastIndex] = prior.copy(owners = prior.owners + hit.owners)
                hit.end <= prior.end -> Unit // A full configured name wins over its substring.
                else -> resolved[resolved.lastIndex] = Mention(prior.start, hit.end, prior.owners + hit.owners)
            }
        }
        return Matches(collapseAppositives(text, resolved))
    }

    /**
     * Adjacent title/occupation + proper name (e.g. 教职工陆野, 杜鹃老师) refers to the same person;
     * let the specific name win so occupation rules never collide with proper characters.
     */
    private fun collapseAppositives(text: String, mentions: List<Mention>): List<Mention> {
        if (mentions.size < 2) return mentions
        val collapsed = mutableListOf<Mention>()
        var i = 0
        while (i < mentions.size) {
            val current = mentions[i]
            val next = mentions.getOrNull(i + 1)
            if (next != null && current.end == next.start &&
                current.owner != null && next.owner != null && current.owner != next.owner
            ) {
                val left = text.substring(current.start, current.end)
                val right = text.substring(next.start, next.end)
                val leftIsTitle = cues.isTitle(left)
                val rightIsTitle = cues.isTitle(right)
                if (leftIsTitle && !rightIsTitle) {
                    collapsed += Mention(current.start, next.end, next.owners)
                    i += 2
                    continue
                }
                if (!leftIsTitle && rightIsTitle) {
                    collapsed += Mention(current.start, next.end, current.owners)
                    i += 2
                    continue
                }
            }
            collapsed += current
            i++
        }
        return collapsed
    }

    fun explicit(sentence: String, barred: Set<Int>): Result {
        if (sentence.length > MAX_NARRATION_CHARS) return Result(blocksWeak = true)
        val speakers = linkedSetOf<Int>()
        var blocksWeak = false
        var conflict = false
        var subject: Int? = null
        clauses(sentence).forEach { clause ->
            val matched = mentions(clause)
            if (matched.overflow) return Result(blocksWeak = true)
            val hits = matched.mentions
            val verb = cues.speechStart(clause)
            if (NO_SPEECH.containsMatchIn(clause) || REPORTED_SPEECH.containsMatchIn(clause) ||
                (verb != null && blocksSpeechBeforeVerb(clause.substring(0, verb)))
            ) {
                blocksWeak = true
            } else if (verb != null) {
                val beforeVerb = hits.filter { it.end <= verb }
                val body = clause.substring(0, verb).trim()
                val speaker = when {
                    hits.any { it.owner == null || it.end > verb } -> null
                    beforeVerb.isEmpty() && cues.modified(body) -> subject
                    beforeVerb.size == 1 -> {
                        val hit = beforeVerb.single()
                        val prefix = clause.substring(0, hit.start).trim()
                        val tail = clause.substring(hit.end, verb).trim()
                        if (!objectPrefix(prefix) && (cues.modified(tail, PRONOUN_ADDRESSEE) || validSpeakerTail(tail))) hit.owner else null
                    }
                    beforeVerb.size == 2 -> {
                        val first = beforeVerb[0]
                        val last = beforeVerb[1]
                        val relation = clause.substring(first.end, last.start).trim()
                        val tail = clause.substring(last.end, verb).trim()
                        when {
                            !validSpeakerTail(tail) -> null
                            cues.modified(relation, ADDRESSEE) && !objectPrefix(clause.substring(0, first.start).trim()) -> first.owner
                            cues.modified(relation, PERCEIVED) -> last.owner
                            else -> null
                        }
                    }
                    else -> null
                }
                if (speaker != null && speaker !in barred) speakers += speaker else {
                    // Keep the old, explicitly uncertain action heuristic, e.g. A looks at B and says.
                    val action = beforeVerb.size == 2 && beforeVerb.all { it.owner != null } &&
                        cues.modified(clause.substring(beforeVerb[0].end, beforeVerb[1].start).trim(), ACTION_TARGET)
                    if (!action) {
                        blocksWeak = true
                        conflict = true
                    }
                }
            }
            // Only carry a locally named subject; an unknown intervening actor breaks the link.
            subject = if (hits.isNotEmpty() && hits.first().start == 0 && hits.all { it.owner != null }) {
                val first = hits.first()
                val afterFirst = clause.substring(first.end).trimStart()
                if (afterFirst.startsWith('的') && !cues.isSelfPossessive(afterFirst)) null
                else hits.mapNotNull { it.owner }.distinct().singleOrNull()
            } else null
        }
        return Result(speakers, blocksWeak, conflict || speakers.size > 1)
    }

    fun weak(sentence: String, reverse: Boolean, barred: Set<Int>): Int? {
        if (sentence.length > MAX_NARRATION_CHARS || NO_SPEECH.containsMatchIn(sentence) ||
            REPORTED_SPEECH.containsMatchIn(sentence)) return null
        val parts = clauses(sentence).let { if (reverse) it.asReversed() else it }
        for (clause in parts) {
            val matches = mentions(clause)
            if (matches.overflow || matches.mentions.any { it.owner == null }) return null
            val heardVoice = HEARD_VOICE.find(clause)
            if (heardVoice != null) {
                // The voice belongs to the named source. An unknown source must not
                // fall through to the listener in the preceding clause.
                val suffix = heardVoice.groups[1] ?: return null
                val source = matches.mentions.firstOrNull { it.end == suffix.range.first } ?: return null
                val prefix = clause.substring(0, source.start)
                if (!DIRECT_HEARING.containsMatchIn(prefix) || NEGATED_HEARING.containsMatchIn(prefix)) return null
                return source.owner?.takeUnless { it in barred }
            }
            val first = matches.mentions.firstOrNull() ?: continue
            // A listener/object/possessor does not become a speaker just because it is the only known name.
            val after = clause.substring(first.end).trimStart()
            if (objectPrefix(clause.substring(0, first.start).trim()) ||
                (after.startsWith('的') && !cues.isSelfPossessive(after)) ||
                LISTENER.containsMatchIn(after)) continue
            return first.owner?.takeUnless { it in barred }
        }
        return null
    }

    /**
     * Extract a single salient acting character from a narration-only paragraph so an immediately
     * following bare quote can inherit it (e.g. "常磐丁香叹了口气。\n“还是没能说出口……”").
     */
    fun narrationActor(paragraph: String): Int? {
        if (paragraph.length > MAX_NARRATION_CHARS ||
            SpeechCues.isChapterOrSceneBreak(paragraph) ||
            SpeechCues.hasCrowdCue(paragraph) ||
            NO_SPEECH.containsMatchIn(paragraph) ||
            REPORTED_SPEECH.containsMatchIn(paragraph)
        ) return null
        val trimmed = paragraph.trim().trimEnd { it in SENTENCE_STOPS }
        if (trimmed.isEmpty()) return null
        val lastSentence = trimmed.substring(trimmed.indexOfLast { it in SENTENCE_STOPS } + 1).trim()
        if (lastSentence.isEmpty()) return null
        val actors = linkedSetOf<Int>()
        for (clause in clauses(lastSentence)) {
            val matches = mentions(clause)
            if (matches.overflow || matches.mentions.any { it.owner == null }) return null
            val heardVoice = HEARD_VOICE.find(clause)
            if (heardVoice != null) {
                val suffix = heardVoice.groups[1] ?: return null
                val source = matches.mentions.firstOrNull { it.end == suffix.range.first } ?: return null
                val prefix = clause.substring(0, source.start)
                if (!DIRECT_HEARING.containsMatchIn(prefix) || NEGATED_HEARING.containsMatchIn(prefix)) return null
                source.owner?.let { actors += it }
                continue
            }
            for (hit in matches.mentions) {
                val prefix = clause.substring(0, hit.start).trim()
                val after = clause.substring(hit.end).trimStart()
                if (objectPrefix(prefix) || (after.startsWith('的') && !cues.isSelfPossessive(after)) || LISTENER.containsMatchIn(after)) continue
                hit.owner?.let { actors += it }
            }
        }
        return actors.singleOrNull()
    }

    fun vocatives(quote: String): Set<Int> {
        val text = quote.trimStart()
        val first = mentions(text.take(MAX_VOCATIVE_CHARS)).mentions.firstOrNull() ?: return emptySet()
        return if (first.start == 0 && text.getOrNull(first.end) in VOCATIVE_SEPARATORS) first.owners else emptySet()
    }

    data class PronounCue(val pronoun: Char, val excludedOwners: Set<Int>)

    /**
     * Double-guarded pronoun cue (他/她) for narration adjacent to dialogue or narration-only paragraphs:
     * Guard 1: excludes any known character appearing in object position in the same sentence (e.g. 他瞪向方源).
     * Guard 2: aborts if an earlier clause in the sentence introduces an unknown named subject (e.g. 贾金生的脸上……他背部一挺).
     */
    fun pronounCue(sentence: String): PronounCue? {
        if (sentence.length > MAX_NARRATION_CHARS ||
            SpeechCues.isChapterOrSceneBreak(sentence) ||
            SpeechCues.hasCrowdCue(sentence, cues) ||
            PRONOUN_JOINT.containsMatchIn(sentence) ||
            NO_SPEECH.containsMatchIn(sentence) ||
            REPORTED_SPEECH.containsMatchIn(sentence)
        ) return null
        val parts = clauses(sentence)
        val excluded = linkedSetOf<Int>()
        var foundPronoun: Char? = null
        for ((idx, clause) in parts.withIndex()) {
            val matched = mentions(clause)
            if (matched.overflow) return null
            for (hit in matched.mentions) {
                val prefix = clause.substring(0, hit.start).trim()
                if (objectPrefix(prefix) || PRONOUN_TARGET_VERB.containsMatchIn(prefix)) {
                    excluded += hit.owners
                } else {
                    // A known non-object character exists in this sentence; prefer named attribution over pronoun guessing.
                    return null
                }
            }
            val pm = PRONOUN_SUBJECT.find(clause)
            if (pm != null) {
                val pIndex = pm.groups[1]!!.range.first
                val pronoun = pm.groupValues[1][0]
                val pre = clause.substring(0, pIndex).trim()
                val post = clause.substring(pIndex + 1).trimStart()
                if (!objectPrefix(pre) && !PRONOUN_TARGET_VERB.containsMatchIn(pre) &&
                    !isPluralOrJointPronoun(post) &&
                    !(pronoun == '他' && isNonPronounTaCompound(post)) &&
                    (!post.startsWith('的') || cues.isSelfPossessive(post)) &&
                    !LISTENER.containsMatchIn(post)
                ) {
                    // Guard 2: if a prior clause started with an unknown named subject (not a known role), do not hijack its pronoun.
                    for (prevIdx in 0 until idx) {
                        if (UNKNOWN_SUBJECT_CLAUSE.containsMatchIn(parts[prevIdx])) return null
                    }
                    foundPronoun = pronoun
                }
            }
        }
        return foundPronoun?.let { PronounCue(it, excluded) }
    }

    private fun isPluralOrJointPronoun(post: String): Boolean {
        if (post.isEmpty()) return false
        if (post[0] == '们' || post[0] == '們' || post[0] == '俩' || post[0] == '倆') return true
        return PRONOUN_POST_JOINT.containsMatchIn(post)
    }

    private fun isNonPronounTaCompound(post: String): Boolean {
        if (post.isEmpty()) return false
        if (TA_TRUE_PRONOUN_PREFIXES.any { post.startsWith(it) }) return false
        return post[0] in TA_COMPOUND_SECONDS
    }

    /**
     * Allow any concise manner/emotion/action predicate between a known subject and a speech verb
     * (e.g. 陆野硬气道, 陆野诧异道, 经理乐呵呵道) while blocking possessives (except self mind/body/voice), negation, and second actors.
     */
    private fun validSpeakerTail(tail: String): Boolean {
        if (tail.isEmpty()) return true
        if (tail.length > MAX_SPEAKER_TAIL_CHARS) return false
        if (cues.modified(tail)) return true
        if (tail.startsWith('的') && !cues.isSelfPossessive(tail)) return false
        return !TAIL_BLOCKERS.containsMatchIn(tail)
    }

    private fun objectPrefix(prefix: String): Boolean = OBJECT_PREFIX.containsMatchIn(prefix)

    private fun clauses(sentence: String): List<String> =
        sentence.split('，', ',', '：', ':').map(String::trim).filter(String::isNotEmpty)

    private fun blocksSpeechBeforeVerb(body: String): Boolean =
        speechNegationBeforeVerb.containsMatchIn(body) || speechReportBeforeVerb.containsMatchIn(body)

    companion object {
        private const val MAX_MENTIONS = 128
        private const val MAX_VOCATIVE_CHARS = 128
        private const val MAX_CLAUSE_CHARS = 512
        private const val MAX_NARRATION_CHARS = 2048
        private const val MAX_SPEAKER_TAIL_CHARS = 12
        private val SENTENCE_STOPS = setOf('。', '！', '？', '!', '?', '；', ';', '…')
        private val VOCATIVE_SEPARATORS = setOf('，', ',', '！', '!', '？', '?', '：', ':')
        private val speechNegationBeforeVerb = Regex("(?:没有|沒有|没|沒|并未|並未|未曾|从未|從未|不曾|不肯|不愿|不願|不再|不敢|拒绝|拒絕)\\s*$")
        private val speechReportBeforeVerb = Regex("(?:想起|回忆|回憶|忆起|憶起|记得|記得|听说|聽說)")
        private val TAIL_BLOCKERS = Regex(
            "(?:没|沒|未|不肯|不愿|不願|不再|不敢|拒绝|拒絕|让|讓|叫|被|请|請|" +
                "听见|聽見|听到|聽到|听着|聽著|听|聽|想起|回忆|回憶|忆起|憶起|记得|記得|听说|聽說|和|与|與|跟)"
        )
        private val ADDRESSEE = Regex("(?:对|對|向|朝|冲|衝)(?:(?:那位|这位|那名|这名|那个|这个|一旁|身旁|眼前)[\\p{IsHan}]{0,2})?$")
        private val PRONOUN_ADDRESSEE = Regex("(?:对|對|向|朝|冲|衝)(?:他|她|它|他们|他們|她们|她們|众人|眾人|大家|对方|對方).{0,10}$")
        private val PERCEIVED = Regex("(?:听见|聽見|听到|聽到|听着|聽著|听|聽)$")
        private const val HEARING_VERB = "(?:听见|聽見|听到|聽到|传来|傳來)"
        private val HEARD_VOICE = Regex("${HEARING_VERB}.*?(的(?:声音|聲音|说话声|說話聲))$")
        private val DIRECT_HEARING = Regex("${HEARING_VERB}了?\\s*$")
        private val NEGATED_HEARING = Regex("(?:没|沒|未|不)(?:有|能|曾|再)?${HEARING_VERB}了?\\s*$")
        private val ACTION_TARGET = Regex("(?:看向|看着|看著|望向|望着|望著|盯着|盯著)$")
        private val OBJECT_PREFIX = Regex("(?:对|對|向|朝|冲|衝|让|讓|叫|请|請|从|從|看着|看著|看向|望着|望著|望向|盯着|盯著|瞪向|瞪着|回复完|回復完|问完|問完|跟着|跟著|陪着|陪著)$")
        private val PRONOUN_TARGET_VERB = Regex("(?:瞪向|瞪着|看着|看向|望着|望向|盯着|对着|对|向|朝|冲|拍了拍|拉住|抓住|指着)$")
        private val PRONOUN_SUBJECT = Regex("(?:^|\\s|此时|这时|此刻|旋即|随后|终于|于是|但|而|可|却)(他|她)")
        private val PRONOUN_JOINT = Regex("(?:他[和与與跟]她|她[和与與跟]他|他俩|她俩|他倆|她倆|异口同声|異口同聲)")
        private val PRONOUN_POST_JOINT = Regex("^(?:[和与與跟](?:她|他))")
        private val TA_COMPOUND_SECONDS = setOf('人', '日', '乡', '鄉', '国', '國', '处', '處', '年', '山', '物', '用', '杀', '殺', '妈', '媽', '方', '界')
        private val TA_TRUE_PRONOUN_PREFIXES = listOf("日夜", "日常", "认为", "認為", "仍然", "忍不住", "方才", "方向")
        private val UNKNOWN_SUBJECT_CLAUSE = Regex("^[\\p{IsHan}]{2,4}(?:的(?:脸|眉|眼|神色|神情|心中|心里|声音|语气|嘴角)|一愣|一怔|皱眉|冷笑|微笑|点头|摇头|起身|站起|走上|脸色|神色|呆立)")
        private val LISTENER = Regex("^(?:\\s|仔细|仔細|认真|認真|静静|靜靜|默默|地)*(?:闻言|聞言|听了|聽了|听罢|聽罷|听到|聽到|听见|聽見|听完|聽完|听后|聽後|听着|聽著|听|聽)")
        private val NO_SPEECH = Regex("(?:没有|沒有|没|沒|并未|並未|未曾|从未|從未|不曾|不肯|不愿|不願|不再|不敢|拒绝|拒絕)(?:\\s|开口|開口)*(?:说|說|问|問|答|回答|开口|開口)|沉默不语|沉默不語|一言不发|一言不發")
        private val REPORTED_SPEECH = Regex("(?:想起|回忆|回憶|忆起|憶起|记得|記得|听说|聽說).*(?:说过|說過|问过|問過|曾说|曾說)")
    }
}
