package app.noveltts.data.config

import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet

data class ReplacementImportMatch(
    val ruleId: String,
    val ruleName: String,
    val sourceId: String,
    val sourceName: String,
    val conflict: RuleImportConflict,
    val replacement: String,
    val enabled: Boolean,
    val find: String,
)

/** Compare literal configuration, never execute expressions to guess whether two regex languages overlap. */
internal class ReplacementConflicts(existing: List<ReplacementRule>) {
    private data class Key(val find: String, val regex: Boolean, val scope: ReplacementScope, val role: String)
    private fun key(rule: ReplacementRule) = Key(rule.find, rule.isRegex, rule.scope,
        if (rule.scope == ReplacementScope.ROLE) rule.targetRoleId else "")
    private val ids = linkedMapOf<String, ReplacementRule>()
    private val patterns = mutableMapOf<Key, MutableSet<String>>()
    private val incomingIds = mutableSetOf<String>()

    init { existing.forEach { add(it) } }

    fun add(rule: ReplacementRule, inFile: Boolean = false) {
        ids[rule.id]?.let { remove(it) }
        ids[rule.id] = rule
        patterns.getOrPut(key(rule)) { linkedSetOf() }.add(rule.id)
        if (inFile) incomingIds += rule.id
    }

    private fun remove(rule: ReplacementRule) {
        ids.remove(rule.id)
        patterns[key(rule)]?.remove(rule.id)
        incomingIds.remove(rule.id)
    }

    fun entry(rule: ReplacementRule, groups: List<RuleGroup>, position: Int): RuleImportEntry<ReplacementRule> {
        val candidates = linkedSetOf<String>()
        if (rule.id in ids) candidates += rule.id
        candidates += patterns[key(rule)].orEmpty()
        val matches = candidates.map { id ->
            val old = ids.getValue(id)
            val kind = when {
                key(old) == key(rule) && old.replaceWith == rule.replaceWith -> RuleImportConflict.SAME_CONTENT
                old.id == rule.id -> RuleImportConflict.SAME_ID
                else -> RuleImportConflict.SAME_FIND
            }
            ReplacementImportMatch(old.id, old.name,
                if (id in incomingIds) "incoming" else old.importSourceId.ifBlank { "existing" },
                if (id in incomingIds) "本次文件" else old.importSourceName.ifBlank { "已有规则（来源未记录）" }, kind, old.replaceWith, old.enabled, old.find)
        }
        return RuleImportEntry(rule, groups.firstOrNull { it.id == rule.groupId }?.name ?: RuleGroup.DEFAULT.name,
            conflict(matches), matches.firstOrNull()?.ruleName, position, matches)
    }

    companion object {
        fun conflict(matches: List<ReplacementImportMatch>): RuleImportConflict = when {
            matches.any { it.conflict == RuleImportConflict.SAME_ID } -> RuleImportConflict.SAME_ID
            matches.any { it.conflict == RuleImportConflict.SAME_FIND } -> RuleImportConflict.SAME_FIND
            matches.isNotEmpty() -> RuleImportConflict.SAME_CONTENT
            else -> RuleImportConflict.NONE
        }

        fun merge(preview: RulesImportPreview<ReplacementRule>, current: RuleSet<ReplacementRule>, strategy: RuleImportStrategy): RulesImportMerge<ReplacementRule> {
            require(preview.entries.isNotEmpty()) { "没有有效规则可导入，已保留当前配置" }
            val replaceAll = strategy == RuleImportStrategy.REPLACE_ALL
            val groups = (if (replaceAll) emptyList() else normalizeRuleGroups(current.groups)).toMutableList()
            val remap = mutableMapOf<String, String>()
            preview.groups.sortedWith(compareBy<RuleGroup> { it.order }.thenBy { it.name }).forEach { group ->
                val target = groups.firstOrNull { it.id == group.id }
                if (target != null) remap[group.id] = target.id else {
                    groups += group.copy(order = nextRuleGroupOrder(groups))
                    remap[group.id] = group.id
                }
            }
            val items = (if (replaceAll) emptyList() else current.items).toMutableList()
            val index = ReplacementConflicts(items)
            val seenIds = items.mapTo(HashSet()) { it.id }
            val skipped = mutableListOf<RuleImportFailure>()
            val accepted = mutableMapOf<String, RuleImportEntry<ReplacementRule>>()
            var imported = 0
            var overwritten = 0
            val groupOrder = preview.groups.associate { it.id to it.order }
            val ordered = preview.entries.sortedWith(compareBy<RuleImportEntry<ReplacementRule>> { groupOrder[it.rule.groupId] ?: 0 }.thenBy { it.rule.sortIndex })
            for (entry in ordered) {
                var rule = entry.rule.copy(groupId = remap[entry.rule.groupId] ?: RuleGroup.DEFAULT_ID)
                val conflicts = if (replaceAll) emptyList() else index.entry(rule, groups, entry.position).matches
                if (conflicts.isNotEmpty() && strategy == RuleImportStrategy.SKIP && !preview.keepBoth) {
                    val sources = conflicts.map { it.sourceName }.distinct().joinToString("、")
                    skipped += RuleImportFailure(entry.position, rule.name, "${conflict(conflicts).label}，与 $sources 冲突，按选择跳过")
                    continue
                }
                if (conflicts.isNotEmpty() && strategy == RuleImportStrategy.OVERWRITE && !preview.keepBoth) {
                    val matches = conflicts.mapTo(HashSet()) { it.ruleId }
                    val first = items.first { it.id in matches }
                    val removed = items.filter { it.id in matches }
                    removed.forEach { old ->
                        index.remove(old)
                        val earlier = accepted.remove(old.id)
                        if (earlier != null) {
                            imported--
                            skipped += RuleImportFailure(earlier.position, earlier.rule.name, "被本次后续冲突规则覆盖")
                        } else overwritten++
                    }
                    items.removeAll { it.id in matches }
                    rule = rule.copy(id = first.id, groupId = first.groupId, sortIndex = first.sortIndex)
                } else {
                    rule = rule.copy(id = claimUniqueRuleId(seenIds, rule.id),
                        sortIndex = (items.filter { it.groupId == rule.groupId }.maxOfOrNull { it.sortIndex } ?: -1) + 1)
                }
                items += rule
                index.add(rule, inFile = true)
                accepted[rule.id] = entry
                imported++
            }
            val normalizedGroups = normalizeRuleGroups(groups)
            val byGroup = items.groupBy { it.groupId }
            val normalizedItems = normalizedGroups.sortedBy { it.order }.flatMap { group ->
                byGroup[group.id].orEmpty().sortedBy { it.sortIndex }.mapIndexed { rank, rule -> rule.copy(sortIndex = rank) }
            }
            val result = if (imported == 0) current else RuleSet(normalizedGroups, normalizedItems)
            return RulesImportMerge(result, RulesImportReport(preview.detectedCount, imported, overwritten, skipped, preview.failures))
        }
    }
}
