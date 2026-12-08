package app.noveltts.data.config

import app.noveltts.data.stringOrDefault
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import org.json.JSONObject

data class RuleEditorDraft<T>(
    val rule: T,
    val newGroupName: String,
    val fields: Map<String, String> = emptyMap(),
    val expected: T? = null,
)

/** Draft form values and the original persisted rule must survive independently. */
object RuleDrafts {
    fun finiteMultiplier(text: String): Float = text.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f

    fun encodeRole(
        rule: RoleRule,
        groups: List<RuleGroup>,
        newGroupName: String,
        fields: Map<String, String>,
        expected: RoleRule? = null,
    ): String = decorate(
        RulesImport.exportRoles(RuleSet(groups, listOf(rule))),
        newGroupName,
        fields,
        expected?.let { JSONObject(RulesImport.exportRoles(RuleSet(groups, listOf(it)))).getJSONArray("items").getJSONObject(0) },
    )

    fun encodeReplacement(
        rule: ReplacementRule,
        groups: List<RuleGroup>,
        newGroupName: String,
        fields: Map<String, String>,
        expected: ReplacementRule? = null,
    ): String = decorate(
        RulesImport.exportReplacements(RuleSet(groups, listOf(rule))),
        newGroupName,
        fields,
        expected?.let { JSONObject(RulesImport.exportReplacements(RuleSet(groups, listOf(it)))).getJSONArray("items").getJSONObject(0) },
    )

    fun readRole(text: String): RuleEditorDraft<RoleRule> {
        val root = JSONObject(text)
        return RuleEditorDraft(
            rule = RulesImport.decodeRoleDraft(root.getJSONArray("items").getJSONObject(0)),
            newGroupName = root.stringOrDefault("draftGroupName"),
            fields = fields(root),
            expected = root.optJSONObject("draftBaseline")?.let(RulesImport::decodeRoleDraft),
        )
    }

    fun readReplacement(text: String): RuleEditorDraft<ReplacementRule> {
        val root = JSONObject(text)
        return RuleEditorDraft(
            rule = RulesImport.decodeReplacementDraft(root.getJSONArray("items").getJSONObject(0)),
            newGroupName = root.stringOrDefault("draftGroupName"),
            fields = fields(root),
            expected = root.optJSONObject("draftBaseline")?.let(RulesImport::decodeReplacementDraft),
        )
    }

    private fun decorate(text: String, groupName: String, fields: Map<String, String>, baseline: JSONObject?): String =
        JSONObject(text).put("draftGroupName", groupName).put("draftFields", JSONObject(fields))
            .put("draftBaseline", baseline ?: JSONObject.NULL).toString()

    private fun fields(root: JSONObject): Map<String, String> = root.optJSONObject("draftFields")?.let { values ->
        values.keys().asSequence().associateWith { values.getString(it) }
    } ?: emptyMap()
}
