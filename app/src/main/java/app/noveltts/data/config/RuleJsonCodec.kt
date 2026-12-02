package app.noveltts.data.config

import app.noveltts.data.stringOrDefault
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RoleMatchMode
import app.noveltts.domain.RoleMatchScope
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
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
        // Older versions only understand the single voiceId.
        .put("voiceId", rule.primaryVoiceId.orEmpty())
        .put("priority", rule.priority)
        .put("onlyDialogue", rule.onlyDialogue)
        .put("enabled", rule.enabled)
        .put("groupId", rule.groupId)
        .put("matchMode", rule.matchMode.name)
        .put("voiceSelectionMode", rule.voiceSelectionMode.name)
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
        .put("enabled", rule.enabled)
        .put("order", rule.order)
        .put("sortIndex", rule.sortIndex)
        .put("groupId", rule.groupId)

    fun decodeRole(item: JSONObject, index: Int, schema: Int, policy: DecodePolicy): RoleRule? {
        val pattern = item.stringOrDefault("pattern")
        if (policy != DecodePolicy.DRAFT && pattern.isBlank()) return null
        val rawName = item.stringOrDefault("name")
        val name = rawName.trim()
        val legacyVoice = item.stringOrDefault("voiceId").takeIf { it.isNotBlank() }
        val voiceIds = if (schema >= 2) item.optJSONArray("voiceIds")?.toStringList() else null
        return RoleRule(
            id = item.stringOrDefault("id").ifBlank {
                if (policy == DecodePolicy.STORAGE) name.ifBlank { "role-$index" } else "import-role-$index"
            },
            name = if (policy == DecodePolicy.DRAFT) rawName else name.ifBlank { pattern },
            pattern = pattern,
            voiceIds = voiceIds ?: listOfNotNull(legacyVoice),
            priority = item.optInt("priority", 100),
            onlyDialogue = item.optBoolean("onlyDialogue", true),
            enabled = item.optBoolean("enabled", true),
            groupId = groupId(item, schema, policy),
            matchMode = item.optEnum("matchMode", RoleMatchMode.REGEX_CONTAINS),
            voiceSelectionMode = item.optEnum("voiceSelectionMode", VoiceSelectionMode.FIXED),
            matchScope = item.optEnum("matchScope", RoleMatchScope.SEGMENT),
            contextChars = item.optInt("contextChars", 200).coerceIn(1, 2000),
            speechRate = item.optDouble("speechRate", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0.25f, 4f) ?: 1f,
            speechPitch = item.optDouble("speechPitch", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0.25f, 4f) ?: 1f,
            speechVolume = item.optDouble("speechVolume", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
            sortIndex = item.optInt("sortIndex", index),
        )
    }

    fun decodeReplacement(item: JSONObject, index: Int, schema: Int, policy: DecodePolicy): ReplacementRule? {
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
            enabled = item.optBoolean("enabled", true),
            order = item.optInt("order", 100),
            sortIndex = item.optInt("sortIndex", index),
            groupId = groupId(item, schema, policy),
        )
    }

    private fun groupId(item: JSONObject, schema: Int, policy: DecodePolicy): String {
        if (schema < 2) return RuleGroup.DEFAULT_ID
        val id = item.stringOrDefault("groupId")
        // Storage resolves unknown/blank groups later, together with duplicate IDs.
        return if (policy == DecodePolicy.STORAGE) id else id.ifBlank { RuleGroup.DEFAULT_ID }
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { stringOrDefault(it).takeIf { value -> value.isNotBlank() } }

    private inline fun <reified T : Enum<T>> JSONObject.optEnum(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == stringOrDefault(key) } ?: default
}
