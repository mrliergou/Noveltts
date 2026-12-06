package app.noveltts.domain

/** Local, bounded evidence from configured names only; this does not discover characters. */
internal class SpeakerEvidence(regexes: List<Regex?>, private val preferredRoles: Set<Int> = emptySet()) {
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
        return Matches(resolved)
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
            val verb = SPEECH_END.find(clause)
            if (NO_SPEECH.containsMatchIn(clause) || REPORTED_SPEECH.containsMatchIn(clause)) {
                blocksWeak = true
            } else if (verb != null) {
                val beforeVerb = hits.filter { it.end <= verb.range.first }
                val body = clause.substring(0, verb.range.first).trim()
                val speaker = when {
                    hits.any { it.owner == null } -> null
                    beforeVerb.isEmpty() && MODIFIERS.matches(body) -> subject
                    beforeVerb.size == 1 -> {
                        val hit = beforeVerb.single()
                        val prefix = clause.substring(0, hit.start).trim()
                        val tail = clause.substring(hit.end, verb.range.first).trim()
                        if (!objectPrefix(prefix) && (MODIFIERS.matches(tail) || PRONOUN_ADDRESSEE.matches(tail))) hit.owner else null
                    }
                    beforeVerb.size == 2 -> {
                        val first = beforeVerb[0]
                        val last = beforeVerb[1]
                        val relation = clause.substring(first.end, last.start).trim()
                        val tail = clause.substring(last.end, verb.range.first).trim()
                        when {
                            !MODIFIERS.matches(tail) -> null
                            ADDRESSEE.matches(relation) && !objectPrefix(clause.substring(0, first.start).trim()) -> first.owner
                            PERCEIVED.matches(relation) -> last.owner
                            else -> null
                        }
                    }
                    else -> null
                }
                if (speaker != null && speaker !in barred) speakers += speaker else {
                    // Keep the old, explicitly uncertain action heuristic, e.g. A looks at B and says.
                    val action = beforeVerb.size == 2 && beforeVerb.all { it.owner != null } &&
                        ACTION_TARGET.matches(clause.substring(beforeVerb[0].end, beforeVerb[1].start).trim())
                    if (!action) {
                        blocksWeak = true
                        conflict = true
                    }
                }
            }
            // Only carry a locally named subject; an unknown intervening actor breaks the link.
            subject = if (hits.isNotEmpty() && hits.first().start == 0 && hits.all { it.owner != null }) {
                hits.mapNotNull { it.owner }.distinct().singleOrNull()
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
            // A listener/object does not become a speaker just because it is the only known name.
            if (objectPrefix(clause.substring(0, first.start).trim()) ||
                LISTENER.containsMatchIn(clause.substring(first.end).trimStart())) continue
            return first.owner?.takeUnless { it in barred }
        }
        return null
    }

    fun vocatives(quote: String): Set<Int> {
        val text = quote.trimStart()
        val first = mentions(text.take(MAX_VOCATIVE_CHARS)).mentions.firstOrNull() ?: return emptySet()
        return if (first.start == 0 && text.getOrNull(first.end) in VOCATIVE_SEPARATORS) first.owners else emptySet()
    }

    private fun objectPrefix(prefix: String): Boolean = OBJECT_PREFIX.containsMatchIn(prefix)

    private fun clauses(sentence: String): List<String> =
        sentence.split('，', ',', '：', ':').map(String::trim).filter(String::isNotEmpty)

    companion object {
        private const val MAX_MENTIONS = 128
        private const val MAX_VOCATIVE_CHARS = 128
        private const val MAX_CLAUSE_CHARS = 512
        private const val MAX_NARRATION_CHARS = 2048
        private val VOCATIVE_SEPARATORS = setOf('，', ',', '！', '!', '？', '?', '：', ':')
        private const val MODIFIER =
            "(?:\\s|又|也|才|便|就|则|則|却|卻|仍|还|還|忙|急忙|连忙|連忙|随即|隨即|接着|接著|继续|繼續|" +
            "缓缓|緩緩|轻轻|輕輕|低声|低聲|小声|小聲|大声|大聲|高声|高聲|沉声|沉聲|冷冷|厉声|厲聲|" +
            "诚恳|誠懇|平静|平靜|认真|認真|无奈|無奈|痛快|沉思|笑着|笑著|笑|叹息|嘆息|开口|開口|" +
            "转头|轉頭|转身|轉身|回头|回頭|忍不住|不禁|地)*"
        private val MODIFIERS = Regex(MODIFIER)
        private val ADDRESSEE = Regex("$MODIFIER(?:对|對|向|朝|冲|衝)")
        private val PRONOUN_ADDRESSEE = Regex("$MODIFIER(?:对|對|向|朝|冲|衝)(?:他|她|它|他们|他們|她们|她們|众人|眾人|大家|对方|對方)$MODIFIER")
        private val PERCEIVED = Regex("$MODIFIER(?:听见|聽見|听到|聽到|听着|聽著|听|聽)")
        private const val HEARING_VERB = "(?:听见|聽見|听到|聽到|传来|傳來)"
        private val HEARD_VOICE = Regex("${HEARING_VERB}.*?(的(?:声音|聲音|说话声|說話聲))$")
        private val DIRECT_HEARING = Regex("${HEARING_VERB}了?\\s*$")
        private val NEGATED_HEARING = Regex("(?:没|沒|未|不)(?:有|能|曾|再)?${HEARING_VERB}了?\\s*$")
        private val ACTION_TARGET = Regex("$MODIFIER(?:看向|看着|看著|望向|望着|望著|盯着|盯著)")
        private val OBJECT_PREFIX = Regex("(?:对|對|向|朝|冲|衝|让|讓|叫|请|請|看着|看著|看向|望着|望著|望向|盯着|盯著)$")
        private val LISTENER = Regex("^(?:\\s|仔细|仔細|认真|認真|静静|靜靜|默默|地)*(?:闻言|聞言|听了|聽了|听罢|聽罷|听到|聽到|听见|聽見|听完|聽完|听后|聽後|听着|聽著|听|聽)")
        private val SPEECH_END = Regex("(?:说道|說道|问道|問道|答道|喊道|叫道|大喝(?:道)?|喝道|吼道|骂道|罵道|笑道|叹道|嘆道|回答|反问|反問|询问|詢問|说|說|问|問|答|喊|吼|喝|骂|罵|道|曰)$")
        private val NO_SPEECH = Regex("(?:没有|沒有|没|沒|并未|並未|未曾|从未|從未|不曾|不肯|不愿|不願|不再|不敢|拒绝|拒絕)(?:\\s|开口|開口)*(?:说|說|问|問|答|回答|开口|開口)|沉默不语|沉默不語|一言不发|一言不發")
        private val REPORTED_SPEECH = Regex("(?:想起|回忆|回憶|忆起|憶起|记得|記得|听说|聽說).*(?:说过|說過|问过|問過|曾说|曾說)")
    }
}
