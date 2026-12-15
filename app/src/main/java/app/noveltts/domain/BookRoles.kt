package app.noveltts.domain

import java.util.UUID

enum class BookVoiceMode { POOL, FIXED, DEFAULT }

data class BookCharacterCandidate(val name: String, val evidence: List<String> = emptyList())

data class BookCharacter(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val aliases: List<String> = emptyList(),
    val voiceId: String = "",
    val voiceMode: BookVoiceMode = BookVoiceMode.POOL,
    val voicePreference: VoicePreference = VoicePreference.UNSPECIFIED,
) {
    val names: List<String> get() = (listOf(name) + aliases).distinct()
}

data class BookRoleProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val voicePool: List<String> = emptyList(),
    val characters: List<BookCharacter> = emptyList(),
    val revision: String = UUID.randomUUID().toString(),
    val discoverCharacters: Boolean = false,
    val candidates: List<BookCharacterCandidate> = emptyList(),
    val ignoredNames: List<String> = emptyList(),
    val autoAdoptCharacters: Boolean = false,
) {
    /** 仅凭稳定内部标识识别系统内置「默认规则」，与用户同名自定义规则互不冲突。 */
    val isBuiltIn: Boolean get() = id == DEFAULT_ID

    fun roleId(characterId: String): String = "book:$id:$characterId"

    fun globalRoleId(characterId: String): String = "shared:$id:$characterId"

    /** An independent draft, never a persisted runtime fallback or a shared book binding. */
    fun globalRoleDraft(characterId: String): RoleRule {
        val character = characters.first { it.id == characterId }
        return RoleRule(
            id = globalRoleId(character.id), name = character.name,
            pattern = RoleAliases.encode(character.names),
            voiceIds = if (character.voiceMode == BookVoiceMode.DEFAULT) emptyList()
                else listOf(character.voiceId).filter(String::isNotBlank),
            matchScope = RoleMatchScope.AUTO,
            voicePreference = character.voicePreference,
        )
    }

    /** Bind only unassigned pool characters. Temporary availability never changes a saved binding. */
    fun assignPending(
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookRoleProfile {
        val available = voicePool.filter { it in usableIds }
        if (available.isEmpty()) return this
        val pendingTargets = characters.filter {
            it.voiceMode == BookVoiceMode.POOL && it.voiceId.isBlank() && it.voicePreference == VoicePreference.UNSPECIFIED
        }.associate { it.id to it.names }
        val hinted = if (pendingTargets.isEmpty()) emptyMap()
        else GenderHintMatcher.resolveBatch(pendingTargets, genderHints)
        val counts = characters.filter { it.voiceMode != BookVoiceMode.DEFAULT && it.voiceId.isNotBlank() }
            .groupingBy { it.voiceId }.eachCount().toMutableMap()
        val assigned = characters.map { character ->
            if (character.voiceMode != BookVoiceMode.POOL || character.voiceId.isNotBlank()) character else {
                val effective = if (character.voicePreference != VoicePreference.UNSPECIFIED) character.voicePreference
                else hinted[character.id]?.preference ?: VoicePreference.UNSPECIFIED
                val preferred = effective.gender?.let { gender ->
                    available.filter { voiceGenders[it] == gender }
                }.orEmpty()
                val voice = preferred.ifEmpty { available }.minBy { counts[it] ?: 0 }
                counts[voice] = (counts[voice] ?: 0) + 1
                character.copy(voiceId = voice)
            }
        }
        return if (assigned == characters) this else copy(characters = assigned)
    }

    /** Explicitly re-bind all POOL characters using the current usable voice pool; keeps FIXED and DEFAULT untouched. */
    fun reassignPoolCharacters(
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookRoleProfile {
        val available = voicePool.filter { it in usableIds }
        if (available.isEmpty()) return this
        val cleared = characters.map { character ->
            if (character.voiceMode == BookVoiceMode.POOL) character.copy(voiceId = "") else character
        }
        return copy(characters = cleared).assignPending(usableIds, voiceGenders, genderHints)
    }

    /** Compose a request snapshot; evidence precedence is passed separately by SynthesisPlanBuilder. */
    fun withRules(global: RuleSet<RoleRule>, dialogueId: String?): RuleSet<RoleRule> {
        val groupId = "book:$id"
        val local = characters.mapIndexed { index, character ->
            val voice = character.voiceId.takeIf { character.voiceMode != BookVoiceMode.DEFAULT && it.isNotBlank() }
                ?: dialogueId.orEmpty()
            RoleRule(id = roleId(character.id), name = character.name,
                pattern = RoleAliases.encode(character.names), voiceIds = listOf(voice),
                priority = Int.MAX_VALUE, groupId = groupId, sortIndex = index, matchScope = RoleMatchScope.AUTO,
                voicePreference = character.voicePreference)
        }
        return RuleSet(listOf(RuleGroup(groupId, name, order = Int.MIN_VALUE)) + global.groups, local + global.items)
    }

    companion object {
        const val DEFAULT_ID = "default-profile"
        const val DEFAULT_NAME = "默认规则"

        fun builtInDefault(): BookRoleProfile = BookRoleProfile(
            id = DEFAULT_ID,
            name = DEFAULT_NAME,
        )
    }
}

data class BookLibrary(
    val books: List<BookRoleProfile> = emptyList(),
    val activeBookId: String = "",
    val revision: String = "empty",
    /** Absent in legacy libraries. Restoring those must preserve local cue profiles. */
    val cues: CueProfiles? = null,
) {
    val activeBook: BookRoleProfile? get() = books.firstOrNull { it.id == activeBookId }
}
