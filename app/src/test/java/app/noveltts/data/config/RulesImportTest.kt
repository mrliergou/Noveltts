package app.noveltts.data.config

import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleMatchMode
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.VoiceSelectionMode
import java.io.ByteArrayInputStream
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RulesImportTest {

    private val groups = listOf(
        RuleGroup.DEFAULT,
        RuleGroup(id = "g1", name = "主角", order = 200),
    )

    private fun roleSet(): RuleSet<RoleRule> = RuleSet(
        groups = groups,
        items = listOf(
            RoleRule(
                id = "r1",
                name = "林越",
                pattern = "林越|阿越",
                voiceIds = listOf("v1", "v2"),
                priority = 300,
                groupId = "g1",
                matchMode = RoleMatchMode.REGEX_PREFIX,
                voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN,
                sortIndex = 0,
            ),
            RoleRule(
                id = "r2",
                name = "苏晚",
                pattern = "苏晚",
                voiceIds = listOf("v3"),
                onlyDialogue = false,
                sortIndex = 1,
            ),
        ),
    )

    @Test
    fun exportRolesRoundTripsAllV2Fields() {
        val json = RulesImport.exportRoles(roleSet())
        val preview = RulesImport.previewRoles(json, groups, emptyList())
        assertEquals(2, preview.newCount)
        assertEquals(0, preview.conflictCount)
        assertEquals(2, preview.groups.size)

        val merged = RulesImport.mergeRoles(preview, RuleSet(groups = groups), RuleImportStrategy.SKIP)
        assertEquals(2, merged.items.size)
        val lin = merged.items.first { it.name == "林越" }
        assertEquals("r1", lin.id)
        assertEquals(listOf("v1", "v2"), lin.voiceIds)
        assertEquals(300, lin.priority)
        assertEquals(RoleMatchMode.REGEX_PREFIX, lin.matchMode)
        assertEquals(VoiceSelectionMode.ROUND_ROBIN, lin.voiceSelectionMode)
        assertEquals("g1", lin.groupId)
        val su = merged.items.first { it.name == "苏晚" }
        assertFalse(su.onlyDialogue)
        assertTrue(merged.groups.any { it.name == "主角" })
    }

    @Test
    fun sameIdConflictSkipKeepsCurrentAndOverwriteReplaces() {
        val json = RulesImport.exportRoles(roleSet())
        val current = RuleSet(
            groups = groups,
            items = listOf(
                RoleRule(id = "r1", name = "旧名字", pattern = "林越", voiceIds = listOf("v9")),
            ),
        )
        val preview = RulesImport.previewRoles(json, groups, current.items)
        assertEquals(1, preview.sameIdCount)
        assertEquals(1, preview.newCount)

        val skipped = RulesImport.mergeRoles(preview, current, RuleImportStrategy.SKIP)
        assertEquals(2, skipped.items.size)
        assertEquals("旧名字", skipped.items.first { it.id == "r1" }.name)
        assertEquals(listOf("v9"), skipped.items.first { it.id == "r1" }.voiceIds)

        val overwritten = RulesImport.mergeRoles(preview, current, RuleImportStrategy.OVERWRITE)
        assertEquals(2, overwritten.items.size)
        val lin = overwritten.items.first { it.id == "r1" }
        assertEquals("林越", lin.name)
        assertEquals(listOf("v1", "v2"), lin.voiceIds)
    }

    @Test
    fun sameNameConflictKeepsExistingId() {
        val json = RulesImport.exportRoles(roleSet())
        val current = RuleSet(
            groups = groups,
            items = listOf(
                RoleRule(id = "x1", name = "苏晚", pattern = "阿晚", voiceIds = listOf("v9")),
            ),
        )
        val preview = RulesImport.previewRoles(json, groups, current.items)
        assertEquals(1, preview.sameNameCount)

        val overwritten = RulesImport.mergeRoles(preview, current, RuleImportStrategy.OVERWRITE)
        assertEquals(2, overwritten.items.size)
        val su = overwritten.items.single { it.name == "苏晚" }
        assertEquals("x1", su.id)
        assertEquals("苏晚", su.pattern)
    }

    @Test
    fun replaceAllDiscardsCurrentRules() {
        val json = RulesImport.exportRoles(roleSet())
        val current = RuleSet(
            groups = groups,
            items = listOf(RoleRule(id = "old", name = "旧规则", pattern = "旧", voiceIds = listOf("v1"))),
        )
        val preview = RulesImport.previewRoles(json, groups, current.items)
        val replaced = RulesImport.mergeRoles(preview, current, RuleImportStrategy.REPLACE_ALL)
        assertEquals(2, replaced.items.size)
        assertTrue(replaced.items.none { it.id == "old" })
    }

    @Test
    fun importCreatesMissingGroup() {
        val set = RuleSet(
            groups = listOf(RuleGroup(id = "g2", name = "旁白组", order = 200)),
            items = listOf(
                RoleRule(id = "n1", name = "旁白", pattern = "旁白", voiceIds = listOf("v1"), groupId = "g2"),
            ),
        )
        val json = RulesImport.exportRoles(set)
        val preview = RulesImport.previewRoles(json, groups, emptyList())
        assertEquals(1, preview.newGroups.size)
        assertEquals("旁白组", preview.newGroups.single().name)

        val merged = RulesImport.mergeRoles(preview, RuleSet(groups = groups), RuleImportStrategy.SKIP)
        val created = merged.groups.single { it.name == "旁白组" }
        assertEquals(created.id, merged.items.single().groupId)
    }

    @Test
    fun replacementExportRoundTrips() {
        val set = RuleSet(
            groups = groups,
            items = listOf(
                ReplacementRule(
                    id = "p1",
                    name = "省略号",
                    find = "……",
                    replaceWith = "，",
                    isRegex = false,
                    sortIndex = 3,
                    groupId = "g1",
                ),
            ),
        )
        val json = RulesImport.exportReplacements(set)
        val preview = RulesImport.previewReplacements(json, groups, emptyList())
        assertEquals(1, preview.newCount)
        val merged = RulesImport.mergeReplacements(preview, RuleSet(groups = groups), RuleImportStrategy.SKIP)
        val rule = merged.items.single()
        assertEquals("p1", rule.id)
        assertEquals("……", rule.find)
        assertEquals("，", rule.replaceWith)
        assertEquals("g1", rule.groupId)
    }

    @Test
    fun rejectsMoreThanFiveHundredItems() {
        val items = JSONArray()
        (1..(RulesImport.MAX_ITEMS + 1)).forEach { index ->
            items.put(
                JSONObject()
                    .put("id", "r" + index)
                    .put("name", "规则" + index)
                    .put("pattern", "p" + index),
            )
        }
        val json = JSONObject()
            .put("schema", 2)
            .put("kind", "roles")
            .put("groups", JSONArray())
            .put("items", items)
            .toString()
        try {
            RulesImport.previewRoles(json, groups, emptyList())
            fail("应当拒绝超过 500 条的导入文件")
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
            assertTrue(expected.message!!.contains("500"))
        }
    }

    @Test
    fun rejectsOversizedFile() {
        val json = RulesImport.exportRoles(roleSet())
        val padded = json + " ".repeat(RulesImport.MAX_FILE_BYTES + 1)
        try {
            RulesImport.readText(ByteArrayInputStream(padded.toByteArray(Charsets.UTF_8)))
            fail("应当拒绝超过 1MB 的文件")
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
        }
    }

    @Test
    fun rejectsMismatchedKind() {
        val json = RulesImport.exportRoles(roleSet())
        try {
            RulesImport.previewReplacements(json, groups, emptyList())
            fail("角色规则文件不能导入为替换规则")
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
        }
    }

    @Test
    fun rejectsNewerSchema() {
        val json = JSONObject()
            .put("schema", 3)
            .put("kind", "roles")
            .put("groups", JSONArray())
            .put("items", JSONArray())
            .toString()
        try {
            RulesImport.previewRoles(json, groups, emptyList())
            fail("应当拒绝高于 schema 2 的文件")
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
        }
    }

    @Test
    fun exportFileNameUsesKindAndDate() {
        assertEquals(
            "roles-export-20261115.json",
            RulesImport.exportFileName(RulesKind.ROLE, LocalDate.of(2026, 11, 15)),
        )
        assertEquals(
            "replacements-export-20261115.json",
            RulesImport.exportFileName(RulesKind.REPLACEMENT, LocalDate.of(2026, 11, 15)),
        )
    }
}
