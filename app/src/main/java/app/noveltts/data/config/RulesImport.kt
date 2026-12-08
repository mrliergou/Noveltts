package app.noveltts.data.config

import app.noveltts.data.JsonInput
import app.noveltts.data.config.RuleJsonCodec.DecodePolicy
import app.noveltts.data.stringOrDefault
import app.noveltts.data.voicepack.PackInput
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.RuleValidation
import app.noveltts.domain.sha256Hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate

/** 规则种类：决定导出文件名、JSON 的 `kind` 字段与导入目标页。 */
enum class RulesKind(val label: String, val filePrefix: String, val jsonKind: String) {
    ROLE("角色规则", "roles", "roles"),
    REPLACEMENT("替换规则", "replacements", "replacements"),
}

/** 导入条目与现有规则的关系。同名以去掉首尾空格后的名称比较。 */
enum class RuleImportConflict(val label: String) {
    NONE("新增"),
    SAME_ID("同 ID"),
    SAME_NAME("同名"),
    SAME_CONTENT("内容重复"),
    SAME_FIND("查找相同、结果不同"),
}

/** 冲突处理策略；[REPLACE_ALL] 会整体替换当前规则与分组。 */
enum class RuleImportStrategy(val label: String) {
    SKIP("跳过冲突"),
    OVERWRITE("覆盖冲突"),
    REPLACE_ALL("全部覆盖"),
}

data class RuleImportEntry<T>(
    val rule: T,
    val groupName: String,
    val conflict: RuleImportConflict,
    /** 冲突时将被覆盖的现有规则名称。 */
    val existingName: String? = null,
    val position: Int = 0,
    val matches: List<ReplacementImportMatch> = emptyList(),
)

data class RulesImportPreview<T>(
    val kind: RulesKind,
    val entries: List<RuleImportEntry<T>>,
    val groups: List<RuleGroup>,
    val newGroups: List<RuleGroup>,
    val existingGroups: List<RuleGroup>,
    val warnings: List<String>,
    val baseFingerprint: String = "",
    val sourceText: String? = null,
    val suggestedStrategy: RuleImportStrategy? = null,
    val detectedCount: Int = entries.size,
    val failures: List<RuleImportFailure> = emptyList(),
    val sourceFormat: String = "NovelTTS JSON",
    val compareReplacementContent: Boolean = false,
    val keepBoth: Boolean = false,
) {
    val newCount: Int get() = entries.count { it.conflict == RuleImportConflict.NONE }
    val sameIdCount: Int get() = entries.count { it.conflict == RuleImportConflict.SAME_ID }
    val sameNameCount: Int get() = entries.count { it.conflict == RuleImportConflict.SAME_NAME }
    val conflictCount: Int get() = entries.count { it.conflict != RuleImportConflict.NONE }
}

data class RulesImportReport(
    val detected: Int,
    val imported: Int,
    val overwritten: Int,
    val skipped: List<RuleImportFailure>,
    val failures: List<RuleImportFailure>,
) {
    val summary: String get() = "检测到 $detected 条 · 导入 $imported 条 · 失败 ${failures.size} 条 · 跳过 ${skipped.size} 条"
}

internal data class RulesImportMerge<T>(val configuration: RuleSet<T>, val report: RulesImportReport)

/**
 * 规则导入导出的纯数据层：解析、校验、冲突预览与合并，不依赖 Android 与 Compose，可直接单测。
 *
 * 文件格式与 [RulesRepository] 的 v2 结构一致（`{schema, groups, items}`），额外带
 * `kind` 与 `exportedAt` 便于诊断。字段由 [RuleJsonCodec] 共用，导入限制、冲突与合并归本层。
 */
object RulesImport {
    /** 导入文件上限 1 MB。 */
    const val MAX_FILE_BYTES = 1_048_576

    /** 单次导入条目上限。 */
    const val MAX_ITEMS = 500

    /** JSON 嵌套层数上限（导出文件的自然深度是 4 层）。 */
    const val MAX_DEPTH = 5

    private const val SCHEMA = 2
    private const val APP_TAG = "NovelTTS"

    fun rolesFingerprint(set: RuleSet<RoleRule>): String = fingerprint(exportRoles(set))
    fun replacementsFingerprint(set: RuleSet<ReplacementRule>): String = fingerprint(exportReplacements(set))
    private fun fingerprint(json: String): String =
        JSONObject(json).apply { remove("exportedAt") }.toString().sha256Hex()

    // ---- 导出 ---------------------------------------------------------------

    fun exportRoles(set: RuleSet<RoleRule>): String =
        exportJson(RulesKind.ROLE, set.groups, set.items.map(RuleJsonCodec::encodeRole))

    fun exportReplacements(set: RuleSet<ReplacementRule>): String =
        exportJson(RulesKind.REPLACEMENT, set.groups, set.items.map(RuleJsonCodec::encodeReplacement))

    fun exportFileName(kind: RulesKind, date: LocalDate = LocalDate.now()): String =
        "${kind.filePrefix}-export-${date.toString().replace("-", "")}.json"

    private fun exportJson(kind: RulesKind, groups: List<RuleGroup>, items: List<JSONObject>): String =
        JSONObject()
            .put("schema", SCHEMA)
            .put("kind", kind.jsonKind)
            .put("app", APP_TAG)
            .put("exportedAt", Instant.now().toString())
            .put("groups", RuleJsonCodec.encodeGroups(groups))
            .put("items", JSONArray().apply { items.forEach(::put) })
            .toString(2)

    // ---- 解析与冲突预览 -----------------------------------------------------

    fun previewRoles(
        text: String,
        currentGroups: List<RuleGroup>,
        existing: List<RoleRule>,
        externalImport: Boolean = true,
    ): RulesImportPreview<RoleRule> = previewOf(
        kind = RulesKind.ROLE,
        text = text,
        externalImport = externalImport,
        currentGroups = currentGroups,
        existing = existing,
        decode = { item, index -> RuleJsonCodec.decodeRole(item, index, DecodePolicy.IMPORT) },
        idOf = RoleRule::id,
        nameOf = RoleRule::name,
        groupOf = RoleRule::groupId,
        withId = { rule, id -> rule.copy(id = id) },
        withGroup = { rule, groupId -> rule.copy(groupId = groupId) },
    )

    fun previewReplacements(
        text: String,
        currentGroups: List<RuleGroup>,
        existing: List<ReplacementRule>,
        externalImport: Boolean = true,
        sourceName: String = "导入规则",
    ): RulesImportPreview<ReplacementRule> = if (externalImport) previewReplacementDocument(text, currentGroups, existing, sourceName) else previewOf(
        kind = RulesKind.REPLACEMENT,
        text = text,
        externalImport = externalImport,
        currentGroups = currentGroups,
        existing = existing,
        decode = { item, index -> RuleJsonCodec.decodeReplacement(item, index, DecodePolicy.IMPORT) },
        idOf = ReplacementRule::id,
        nameOf = ReplacementRule::name,
        groupOf = ReplacementRule::groupId,
        withId = { rule, id -> rule.copy(id = id) },
        withGroup = { rule, groupId -> rule.copy(groupId = groupId) },
    )

    private fun previewReplacementDocument(
        text: String, currentGroups: List<RuleGroup>, existing: List<ReplacementRule>, sourceName: String,
    ): RulesImportPreview<ReplacementRule> {
        val document = ReplacementImport.parse(text)
        val sourceId = text.sha256Hex().take(16)
        val failures = document.failures.toMutableList()
        val errors = RuleValidation.replacementErrors(document.rules.map { it.rule })
        val valid = document.rules.zip(errors).mapNotNull { (item, error) ->
            if (error == null) item else {
                failures += RuleImportFailure(item.position, item.rule.name, error)
                null
            }
        }
        val groups = normalizeRuleGroups(document.groups)
        val groupIds = groups.mapTo(HashSet()) { it.id }
        val seen = HashSet<String>()
        val conflicts = ReplacementConflicts(existing)
        val incomingConflicts = ReplacementConflicts(emptyList())
        val entries = valid.map { item ->
            val rule = item.rule.copy(
                id = claimUniqueRuleId(seen, item.rule.id, "imported"),
                groupId = item.rule.groupId.takeIf { it in groupIds } ?: RuleGroup.DEFAULT_ID,
                importSourceId = item.rule.importSourceId.ifBlank { sourceId },
                importSourceName = item.rule.importSourceName.ifBlank { sourceName },
            )
            val previous = incomingConflicts.entry(rule, groups, item.position)
            conflicts.entry(rule, groups, item.position).let { stored ->
                val matches = stored.matches + previous.matches
                stored.copy(matches = matches, conflict = ReplacementConflicts.conflict(matches))
            }.also { incomingConflicts.add(rule, inFile = true) }
        }
        val newGroups = groups.filter { group -> currentGroups.none { it.id == group.id } }
        return RulesImportPreview(
            kind = RulesKind.REPLACEMENT, entries = entries, groups = groups, newGroups = newGroups,
            existingGroups = groups.filterNot { it in newGroups }, warnings = document.warnings,
            baseFingerprint = replacementsFingerprint(RuleSet(currentGroups, existing)), sourceText = text,
            detectedCount = document.detectedCount, failures = failures.sortedBy { it.position }, sourceFormat = document.format,
            compareReplacementContent = true,
        )
    }

    /** Refresh conflicts without re-reading the file or re-running validated expressions while holding the storage lock. */
    internal fun refreshReplacements(
        preview: RulesImportPreview<ReplacementRule>, current: RuleSet<ReplacementRule>,
    ): RulesImportPreview<ReplacementRule> {
        val index = ReplacementConflicts(current.items)
        val incoming = ReplacementConflicts(emptyList())
        val entries = preview.entries.map { entry ->
            index.entry(entry.rule, preview.groups, entry.position).let { stored ->
                val matches = stored.matches + incoming.entry(entry.rule, preview.groups, entry.position).matches
                stored.copy(matches = matches, conflict = ReplacementConflicts.conflict(matches))
            }.also { incoming.add(entry.rule, inFile = true) }
        }
        val newGroups = preview.groups.filter { group -> current.groups.none { it.id == group.id } }
        return preview.copy(entries = entries, baseFingerprint = replacementsFingerprint(current),
            newGroups = newGroups, existingGroups = preview.groups.filterNot { it in newGroups })
    }

    private fun <T> previewOf(
        kind: RulesKind,
        text: String,
        externalImport: Boolean,
        currentGroups: List<RuleGroup>,
        existing: List<T>,
        decode: (JSONObject, Int) -> T?,
        idOf: (T) -> String,
        nameOf: (T) -> String,
        groupOf: (T) -> String,
        withId: (T, String) -> T,
        withGroup: (T, String) -> T,
    ): RulesImportPreview<T> {
        val root = parseRoot(text, kind, externalImport)
        checkSchema(root)
        val rawItems = items(root)
        if (externalImport && rawItems.size > MAX_ITEMS) {
            throw IllegalArgumentException("文件包含 ${rawItems.size} 条规则，超过 ${MAX_ITEMS} 条上限，请拆分后再导入")
        }
        val importedGroups = normalizeRuleGroups(RuleJsonCodec.readGroups(root))
        val knownGroups = importedGroups.mapTo(HashSet()) { it.id }
        val seenIds = HashSet<String>()
        var dropped = 0
        val normalized = rawItems.mapIndexedNotNull { index, item ->
            val rule = decode(item, index)
            if (rule == null) {
                dropped++
                null
            } else {
                rule
            }
        }.map { rule ->
            val unique = withId(rule, claimUniqueRuleId(seenIds, idOf(rule), "imported"))
            if (groupOf(unique) in knownGroups) unique else withGroup(unique, RuleGroup.DEFAULT_ID)
        }
        val entries = normalized.map { rule -> buildEntry(rule, importedGroups, existing, idOf, nameOf, groupOf) }
        val newGroups = importedGroups.filter { group ->
            currentGroups.none { it.id == group.id || it.name.trim() == group.name.trim() }
        }
        val warnings = mutableListOf<String>()
        if (dropped > 0) warnings += "已跳过 $dropped 条缺少必要字段的规则"
        importedGroups.forEach { group ->
            val sameId = currentGroups.firstOrNull { it.id == group.id }
            val sameName = currentGroups.firstOrNull { it.id != group.id && it.name.trim() == group.name.trim() }
            when {
                sameId != null && sameId.name.trim() != group.name.trim() ->
                    warnings += "分组「${group.name}」将沿用现有名称「${sameId.name}」"

                sameName != null -> warnings += "分组「${group.name}」将并入现有同名分组"
            }
        }
        return RulesImportPreview(
            kind = kind,
            entries = entries,
            groups = importedGroups,
            newGroups = newGroups,
            existingGroups = importedGroups.filterNot { it in newGroups },
            warnings = warnings,
            sourceText = text,
            baseFingerprint = when (kind) {
                RulesKind.ROLE -> rolesFingerprint(RuleSet(currentGroups, existing.map { it as RoleRule }))
                RulesKind.REPLACEMENT -> replacementsFingerprint(RuleSet(currentGroups, existing.map { it as ReplacementRule }))
            },
        )
    }

    private fun <T> buildEntry(
        rule: T,
        importedGroups: List<RuleGroup>,
        existing: List<T>,
        idOf: (T) -> String,
        nameOf: (T) -> String,
        groupOf: (T) -> String,
    ): RuleImportEntry<T> {
        val sameId = existing.firstOrNull { idOf(it) == idOf(rule) }
        val sameName = existing.firstOrNull { nameOf(it).trim() == nameOf(rule).trim() }
        val conflict = when {
            sameId != null -> RuleImportConflict.SAME_ID
            sameName != null -> RuleImportConflict.SAME_NAME
            else -> RuleImportConflict.NONE
        }
        return RuleImportEntry(
            rule = rule,
            groupName = importedGroups.firstOrNull { it.id == groupOf(rule) }?.name ?: RuleGroup.DEFAULT.name,
            conflict = conflict,
            existingName = (sameId ?: sameName)?.let(nameOf),
        )
    }

    // ---- 合并 ---------------------------------------------------------------

    fun mergeRoles(
        preview: RulesImportPreview<RoleRule>,
        current: RuleSet<RoleRule>,
        strategy: RuleImportStrategy,
    ): RuleSet<RoleRule> = mergeRolesResult(preview, current, strategy).configuration

    internal fun mergeRolesResult(
        preview: RulesImportPreview<RoleRule>, current: RuleSet<RoleRule>, strategy: RuleImportStrategy,
    ): RulesImportMerge<RoleRule> = merge(
        preview = preview,
        current = current,
        strategy = strategy,
        idOf = RoleRule::id,
        nameOf = RoleRule::name,
        groupOf = RoleRule::groupId,
        withId = { rule, id -> rule.copy(id = id) },
        withGroup = { rule, groupId -> rule.copy(groupId = groupId) },
        withSort = { rule, sortIndex -> rule.copy(sortIndex = sortIndex) },
        sortIndexOf = RoleRule::sortIndex,
    )

    fun mergeReplacements(
        preview: RulesImportPreview<ReplacementRule>,
        current: RuleSet<ReplacementRule>,
        strategy: RuleImportStrategy,
    ): RuleSet<ReplacementRule> = mergeReplacementsResult(preview, current, strategy).configuration

    internal fun mergeReplacementsResult(
        preview: RulesImportPreview<ReplacementRule>, current: RuleSet<ReplacementRule>, strategy: RuleImportStrategy,
    ): RulesImportMerge<ReplacementRule> = if (preview.compareReplacementContent) ReplacementConflicts.merge(preview, current, strategy) else merge(
        preview = preview,
        current = current,
        strategy = strategy,
        idOf = ReplacementRule::id,
        nameOf = ReplacementRule::name,
        groupOf = ReplacementRule::groupId,
        withId = { rule, id -> rule.copy(id = id) },
        withGroup = { rule, groupId -> rule.copy(groupId = groupId) },
        withSort = { rule, sortIndex -> rule.copy(sortIndex = sortIndex) },
        sortIndexOf = ReplacementRule::sortIndex,
    )

    private fun <T> merge(
        preview: RulesImportPreview<T>,
        current: RuleSet<T>,
        strategy: RuleImportStrategy,
        idOf: (T) -> String,
        nameOf: (T) -> String,
        groupOf: (T) -> String,
        withId: (T, String) -> T,
        withGroup: (T, String) -> T,
        withSort: (T, Int) -> T,
        sortIndexOf: (T) -> Int,
    ): RulesImportMerge<T> {
        val currentGroups = normalizeRuleGroups(current.groups)
        var imported = 0
        var overwritten = 0
        val skipped = mutableListOf<RuleImportFailure>()
        fun result(set: RuleSet<T>) = RulesImportMerge(set, RulesImportReport(
            preview.detectedCount, imported, overwritten, skipped, preview.failures,
        ))
        if (strategy == RuleImportStrategy.REPLACE_ALL) {
            val groups = normalizeRuleGroups(if (preview.groups.isEmpty()) currentGroups else preview.groups)
            imported = preview.entries.size
            return result(RuleSet(
                groups = groups,
                items = reindex(preview.entries.map { it.rule }, groups, groupOf, withGroup, withSort, sortIndexOf),
            ))
        }

        val groups = currentGroups.toMutableList()
        val groupRemap = mutableMapOf<String, String>()
        preview.groups.forEach { group ->
            val sameId = groups.firstOrNull { it.id == group.id }
            val sameName = groups.firstOrNull { it.name.trim() == group.name.trim() }
            when {
                sameId != null -> groupRemap[group.id] = sameId.id
                sameName != null -> groupRemap[group.id] = sameName.id
                else -> {
                    groups += group.copy(order = nextRuleGroupOrder(groups))
                    groupRemap[group.id] = group.id
                }
            }
        }

        val items = current.items.toMutableList()
        preview.entries.forEachIndexed { sourceIndex, entry ->
            val targetGroup = groupRemap[groupOf(entry.rule)] ?: RuleGroup.DEFAULT_ID
            val rule = withGroup(entry.rule, targetGroup)
            val conflict = buildEntry(rule, preview.groups, items, idOf, nameOf, groupOf).conflict
            when (conflict) {
                RuleImportConflict.NONE -> {
                    items += rule
                    imported++
                }
                RuleImportConflict.SAME_ID -> if (strategy == RuleImportStrategy.OVERWRITE) {
                    val index = items.indexOfFirst { idOf(it) == idOf(rule) }
                    if (index >= 0) items[index] = withId(rule, idOf(items[index]))
                    imported++; overwritten++
                }

                RuleImportConflict.SAME_NAME -> if (strategy == RuleImportStrategy.OVERWRITE) {
                    val index = items.indexOfFirst { nameOf(it).trim() == nameOf(rule).trim() }
                    if (index >= 0) items[index] = withId(rule, idOf(items[index]))
                    imported++; overwritten++
                }
                else -> error("未知规则冲突")
            }
            if (conflict != RuleImportConflict.NONE && strategy == RuleImportStrategy.SKIP) {
                skipped += RuleImportFailure(entry.position.takeIf { it > 0 } ?: sourceIndex + 1, nameOf(rule), "${conflict.label}规则已存在，按选择跳过")
            }
        }
        val mergedGroups = normalizeRuleGroups(groups)
        return result(RuleSet(
            groups = mergedGroups,
            items = reindex(items, mergedGroups, groupOf, withGroup, withSort, sortIndexOf),
        ))
    }

    /** 按分组 order + 名称排好分组，再按组内 sortIndex 重排；未知分组回落到默认分组。 */
    private fun <T> reindex(
        items: List<T>,
        groups: List<RuleGroup>,
        groupOf: (T) -> String,
        withGroup: (T, String) -> T,
        withSort: (T, Int) -> T,
        sortIndexOf: (T) -> Int,
    ): List<T> {
        val order = groups.sortedWith(compareBy<RuleGroup> { it.order }.thenBy { it.name }).map { it.id }
        val known = order.toSet()
        val fixed = items.map { item -> if (groupOf(item) in known) item else withGroup(item, RuleGroup.DEFAULT_ID) }
        return order.flatMap { groupId ->
            fixed.filter { groupOf(it) == groupId }
                .sortedBy(sortIndexOf)
                .mapIndexed { index, item -> withSort(item, index) }
        }
    }

    // ---- 校验与解码 ---------------------------------------------------------

    internal fun parseRoot(text: String, kind: RulesKind, externalImport: Boolean): JSONObject {
        if (text.isBlank()) throw IllegalArgumentException("文件是空的")
        if (text.toByteArray(Charsets.UTF_8).size > if (externalImport) MAX_FILE_BYTES else 32 * 1024 * 1024) throw IllegalArgumentException("导入文件超过 1 MB 上限，请拆分后再导入")
        JsonInput.checkDepth(text, MAX_DEPTH)
        val root = try {
            JSONObject(text.removePrefix("\uFEFF"))
        } catch (error: Exception) {
            throw IllegalArgumentException("不是有效的规则 JSON，请检查文件格式")
        }
        if (root.optJSONArray("items") == null) throw IllegalArgumentException("缺少 items 数组，这不是规则导出文件")
        val fileKind = root.stringOrDefault("kind")
        if (fileKind.isNotBlank() && fileKind != kind.jsonKind) {
            val label = RulesKind.entries.firstOrNull { it.jsonKind == fileKind }?.label ?: fileKind
            throw IllegalArgumentException("这个文件是${label}，不能导入到「${kind.label}」")
        }
        return root
    }

    internal fun checkSchema(root: JSONObject) {
        val schema = root.optInt("schema", -1)
        if (schema != SCHEMA) {
            throw IllegalArgumentException("文件的 schema 不兼容（读取到 $schema，当前仅支持 $SCHEMA）")
        }
    }

    private fun items(root: JSONObject): List<JSONObject> {
        val array = root.getJSONArray("items")
        return (0 until array.length()).map { index ->
            array.optJSONObject(index) ?: throw IllegalArgumentException("items[$index] 不是对象，文件结构不合法")
        }
    }

    internal fun decodeRoleDraft(item: JSONObject): RoleRule =
        requireNotNull(RuleJsonCodec.decodeRole(item, 0, DecodePolicy.DRAFT))

    internal fun decodeReplacementDraft(item: JSONObject): ReplacementRule =
        requireNotNull(RuleJsonCodec.decodeReplacement(item, 0, DecodePolicy.DRAFT))

    // ---- 通用工具 -----------------------------------------------------------

    /** 以流的方式读取导入文件，超过 [MAX_FILE_BYTES] 立即失败，避免把整块大文件读进内存。 */
    fun readText(input: InputStream, maximumBytes: Int = MAX_FILE_BYTES): String =
        PackInput.readUtf8(input, maximumBytes, "导入文件超过 1 MB 上限，请拆分后再导入")

    fun readReplacementText(input: InputStream): String = ReplacementImport.readText(input)
}
