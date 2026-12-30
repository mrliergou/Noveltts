package app.noveltts.domain

import java.io.Serializable

/** 仅由调用端产生，不改变 RuleReply 的序列化格式及预览的异常契约。 */
internal class RuleProcessException(val reason: Reason, message: String) : PipelineLimitException(message) {
    enum class Reason { TIMEOUT, UNAVAILABLE, CANCELLED }
}

internal data class RuleWork(
    val text: String = "", val builtIn: BuiltInRoleSettings = BuiltInRoleSettings(),
    val roles: List<RoleRule> = emptyList(), val replacements: List<ReplacementRule> = emptyList(),
    val punctuation: Boolean = false, val roleGroups: List<RuleGroup> = emptyList(),
    val replacementGroups: List<RuleGroup> = emptyList(), val maxSegmentChars: Int = 500,
    val policy: UnattributedPolicy = UnattributedPolicy.DEFAULT,
    val validation: String? = null,
    val preferredRoleIds: List<String> = emptyList(),
    val genderHints: GenderHintSet = GenderHintSet(),
    val genderTargets: Map<String, List<String>> = emptyMap(),
    val cachedReplacementsKey: String? = null,
    val useCachedReplacements: Boolean = false,
    val carryover: DialogueCarryover? = null,
    val cueWords: CueWords = CueWords.DEFAULT,
) : Serializable
internal data class RuleReply(val pipeline: TextPipelineResult? = null, val validation: String? = null,
    val error: String? = null, val validations: List<String?> = emptyList(),
    val genderMatches: Map<String, GenderHintMatch> = emptyMap()) : Serializable

/** Android installs a remote executor at Application startup. JVM tests use the pure implementation. */
object RuleRuntime {
    internal const val REPLACEMENTS_CACHE_MISS = "__REPLACEMENTS_CACHE_MISS__"
    internal var remote: ((RuleWork, Boolean) -> RuleReply)? = null
    @Volatile
    private var cachedReplacements: CompiledReplacements? = null
    private val previewMode = ThreadLocal.withInitial { false }
    fun <T> preview(block: () -> T): T {
        val previous = previewMode.get()
        previewMode.set(true)
        return try { block() } finally { previewMode.set(previous == true) }
    }
    internal fun execute(work: RuleWork): RuleReply {
        val reply = remote?.invoke(work, (previewMode.get() == true) || work.validation != null) ?: local(work)
        reply.error?.let { throw PipelineLimitException(it) }
        return reply
    }
    internal fun local(work: RuleWork): RuleReply = when (work.validation) {
        "role" -> RuleReply(validation = RuleValidation.localRoleError(work.roles.single()))
        "replacement" -> RuleReply(validation = RuleValidation.localReplacementError(work.replacements.single()))
        "replacements" -> RuleReply(validations = work.replacements.map(RuleValidation::localReplacementError))
        "genderRule" -> RuleReply(validation = RuleValidation.localGenderRuleError(work.genderHints.rules.single()))
        "genderBatch" -> RuleReply(genderMatches = GenderHintMatcher.resolveBatchLocal(work.genderTargets, work.genderHints))
        else -> {
            val compiled = resolveCompiledReplacements(work)
                ?: return RuleReply(error = REPLACEMENTS_CACHE_MISS)
            RuleReply(pipeline = TextPipeline.buildLocal(work.text, work.builtIn, work.roles, work.replacements,
                work.punctuation, work.roleGroups, work.replacementGroups, work.maxSegmentChars, work.policy,
                work.preferredRoleIds, compiled, work.carryover, work.cueWords))
        }
    }

    private fun resolveCompiledReplacements(work: RuleWork): CompiledReplacements? {
        val key = work.cachedReplacementsKey
        val existing = cachedReplacements
        if (work.useCachedReplacements) {
            return existing?.takeIf { key != null && it.key == key }
        }
        if (key != null && existing != null && existing.key == key) return existing
        val built = CompiledReplacements(key, TextPipeline.activeReplacements(work.replacements, work.replacementGroups))
        if (key != null) cachedReplacements = built
        return built
    }
}
