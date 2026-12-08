package app.noveltts.data.config

import app.noveltts.data.stringOrDefault
import app.noveltts.domain.GenderHintMatchMode
import app.noveltts.domain.GenderHintRule
import app.noveltts.domain.GenderHintSet
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RoleMatchMode
import app.noveltts.domain.RoleMatchScope
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.VoicePreference
import app.noveltts.domain.VoiceSelectionMode
import org.json.JSONArray
import org.json.JSONObject

/** Shared fields only; callers own document validation, normalization and persistence. */
internal object RuleJsonCodec {
    enum class DecodePolicy { STORAGE, IMPORT, DRAFT }

    fun encodeGroups(groups: List<RuleGroup>) = JSONArray().apply {
        groups.forEach { group ->
            put(JSONObject().put("id", group.id).put("name", group.name)
                .put("enabled", group.enabled).put("order", group.order))
        }
    }

    fun readGroups(root: JSONObject): List<RuleGroup> {
        val array = root.optJSONArray("groups") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.stringOrDefault("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RuleGroup(
                id = id,
                name = item.stringOrDefault("name").ifBlank {
                    if (id == RuleGroup.DEFAULT_ID) RuleGroup.DEFAULT.name else id
                },
                enabled = item.optBoolean("enabled", true),
                order = item.optInt("order", 100),
            )
        }
    }

    fun encodeRole(rule: RoleRule) = JSONObject()
        .put("id", rule.id)
        .put("name", rule.name)
        .put("pattern", rule.pattern)
        .put("voiceIds", JSONArray(rule.voiceIds))
        .put("priority", rule.priority)
        .put("onlyDialogue", rule.onlyDialogue)
        .put("enabled", rule.enabled)
        .put("groupId", rule.groupId)
        .put("matchMode", rule.matchMode.name)
        .put("voiceSelectionMode", rule.voiceSelectionMode.name)
        .put("voicePreference", rule.voicePreference.name)
        .put("matchScope", rule.matchScope.name)
        .put("contextChars", rule.contextChars)
        .put("speechRate", rule.speechRate)
        .put("speechPitch", rule.speechPitch)
        .put("speechVolume", rule.speechVolume)
        .put("sortIndex", rule.sortIndex)

    fun encodeReplacement(rule: ReplacementRule) = JSONObject()
        .put("id", rule.id)
        .put("name", rule.name)
        .put("find", rule.find)
        .put("replaceWith", rule.replaceWith)
        .put("isRegex", rule.isRegex)
        .put("scope", rule.scope.name)
        .put("targetRoleId", rule.targetRoleId)
        .apply {
            if (rule.importSourceId.isNotBlank()) put("importSourceId", rule.importSourceId)
            if (rule.importSourceName.isNotBlank()) put("importSourceName", rule.importSourceName)
        }
        .put("enabled", rule.enabled)
        .put("sortIndex", rule.sortIndex)
        .put("groupId", rule.groupId)

    fun decodeRole(item: JSONObject, index: Int, policy: DecodePolicy): RoleRule? {
        val pattern = item.stringOrDefault("pattern")
        if (policy != DecodePolicy.DRAFT && pattern.isBlank()) return null
        val rawName = item.stringOrDefault("name")
        val name = rawName.trim()
        val voiceIds = item.optJSONArray("voiceIds")?.toStringList().orEmpty()
        return RoleRule(
            id = item.stringOrDefault("id").ifBlank {
                if (policy == DecodePolicy.STORAGE) name.ifBlank { "role-$index" } else "import-role-$index"
            },
            name = if (policy == DecodePolicy.DRAFT) rawName else name.ifBlank { pattern },
            pattern = pattern,
            voiceIds = voiceIds,
            priority = item.optInt("priority", 100),
            onlyDialogue = item.optBoolean("onlyDialogue", true),
            enabled = item.optBoolean("enabled", true),
            groupId = groupId(item, policy),
            matchMode = item.optEnum("matchMode", RoleMatchMode.REGEX_CONTAINS),
            voiceSelectionMode = item.optEnum("voiceSelectionMode", VoiceSelectionMode.FIXED),
            voicePreference = if (item.has("voicePreference")) app.noveltts.domain.VoicePreference.decode(
                item.get("voicePreference") as? String ?: error("配音偏好必须是字符串")) else app.noveltts.domain.VoicePreference.UNSPECIFIED,
            matchScope = item.optEnum("matchScope", RoleMatchScope.SEGMENT),
            contextChars = item.optInt("contextChars", 200).coerceIn(1, 2000),
            speechRate = item.optDouble("speechRate", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0.25f, 4f) ?: 1f,
            speechPitch = item.optDouble("speechPitch", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0.25f, 4f) ?: 1f,
            speechVolume = item.optDouble("speechVolume", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
            sortIndex = item.optInt("sortIndex", index),
        )
    }

    fun decodeReplacement(item: JSONObject, index: Int, policy: DecodePolicy): ReplacementRule? {
        val find = item.stringOrDefault("find")
        if (policy != DecodePolicy.DRAFT && find.isEmpty()) return null
        return ReplacementRule(
            id = item.stringOrDefault("id").ifBlank {
                if (policy == DecodePolicy.STORAGE) "replacement-$index" else "import-replacement-$index"
            },
            name = if (policy == DecodePolicy.DRAFT) item.stringOrDefault("name") else item.stringOrDefault("name").ifBlank { find },
            find = find,
            replaceWith = item.stringOrDefault("replaceWith"),
            isRegex = item.optBoolean("isRegex", false),
            scope = item.optEnum("scope", ReplacementScope.ALL),
            targetRoleId = item.stringOrDefault("targetRoleId"),
            importSourceId = item.stringOrDefault("importSourceId"),
            importSourceName = item.stringOrDefault("importSourceName"),
            enabled = item.optBoolean("enabled", true),
            sortIndex = item.optInt("sortIndex", index),
            groupId = groupId(item, policy),
        )
    }

    private fun groupId(item: JSONObject, policy: DecodePolicy): String {
        val id = item.stringOrDefault("groupId")
        return if (policy == DecodePolicy.STORAGE) id else id.ifBlank { RuleGroup.DEFAULT_ID }
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { stringOrDefault(it).takeIf { value -> value.isNotBlank() } }

    private inline fun <reified T : Enum<T>> JSONObject.optEnum(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == stringOrDefault(key) } ?: default

    fun encodeGenderHints(set: GenderHintSet): JSONObject = JSONObject()
        .put("schema", 1)
        .put("builtinEnabled", set.builtinEnabled)
        .put("items", JSONArray().apply {
            set.rules.forEach { rule ->
                put(
                    JSONObject()
                        .put("id", rule.id)
                        .put("name", rule.name)
                        .put("pattern", rule.pattern)
                        .put("preference", rule.preference.name)
                        .put("matchMode", rule.matchMode.name)
                        .put("enabled", rule.enabled)
                        .put("sortIndex", rule.sortIndex),
                )
            }
        })

    fun decodeGenderHints(root: JSONObject): GenderHintSet {
        require(root.optInt("schema", -1) == 1) { "性别提示规则版本不兼容" }
        val builtinEnabled = if (root.has("builtinEnabled")) {
            root.get("builtinEnabled") as? Boolean ?: error("默认规则开关必须是布尔值")
        } else true
        val array = root.optJSONArray("items") ?: error("缺少性别提示规则列表")
        val rules = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("性别提示规则格式无效")
            val id = item.stringOrDefault("id").ifBlank { "gender-$index" }
            val name = item.stringOrDefault("name").trim()
            val pattern = item.stringOrDefault("pattern")
            require(name.isNotBlank() && pattern.isNotBlank()) { "性别提示规则名称或匹配内容为空" }
            val prefName = item.get("preference") as? String ?: error("性别提示结果必须是字符串")
            val preference = VoicePreference.decode(prefName)
            require(preference == VoicePreference.MALE || preference == VoicePreference.FEMALE) {
                "性别提示规则结果只能是男声或女声"
            }
            val modeName = item.stringOrDefault("matchMode")
            val matchMode = GenderHintMatchMode.entries.firstOrNull { it.name == modeName }
                ?: error("性别提示匹配模式无效")
            val enabled = if (item.has("enabled")) {
                item.get("enabled") as? Boolean ?: error("规则启用状态必须是布尔值")
            } else true
            val sortIndex = if (item.has("sortIndex")) item.getInt("sortIndex") else index
            GenderHintRule(
                id = id,
                name = name,
                pattern = pattern,
                preference = preference,
                matchMode = matchMode,
                enabled = enabled,
                sortIndex = sortIndex,
            )
        }
        return GenderHintSet(rules = rules, builtinEnabled = builtinEnabled)
    }
}

/** 保证默认分组存在、分组 id 唯一、分组名非空；不排序，调用方决定展示顺序。 */
internal fun normalizeRuleGroups(groups: List<RuleGroup>): List<RuleGroup> {
    val distinct = groups.filter { it.id.isNotBlank() }
        .distinctBy { it.id }
        .map { group ->
            group.copy(
                name = group.name.ifBlank {
                    if (group.id == RuleGroup.DEFAULT_ID) RuleGroup.DEFAULT.name else group.id
                },
            )
        }
    return if (distinct.any { it.id == RuleGroup.DEFAULT_ID }) distinct else listOf(RuleGroup.DEFAULT) + distinct
}

/** 新分组排在现有分组之后。 */
internal fun nextRuleGroupOrder(groups: List<RuleGroup>): Int =
    (groups.maxOfOrNull { it.order } ?: RuleGroup.DEFAULT.order) + 100

/** 保证列表内规则 id 唯一，重复项改名为 `id#2`、`id#3`… */
internal fun claimUniqueRuleId(seen: MutableSet<String>, id: String, blankFallback: String = "rule"): String {
    val base = id.ifBlank { blankFallback }
    if (seen.add(base)) return base
    var suffix = 2
    while (!seen.add("$base#$suffix")) suffix++
    return "$base#$suffix"
}
