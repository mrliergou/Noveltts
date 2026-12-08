package app.noveltts.data.config

import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleDraftsTest {
    private val group = RuleGroup(id = "custom", name = "Custom")

    @Test
    fun incompleteDraftsAndRawInputsAreRetainedWhileFormalImportsRejectThem() {
        val role = RoleRule(id = "draft", name = "", pattern = "", voiceIds = emptyList(), groupId = group.id)
        val encodedRole = RuleDrafts.encodeRole(role, listOf(group), "New group", emptyMap())
        val restoredRole = RuleDrafts.readRole(encodedRole)
        assertEquals("", restoredRole.rule.name)
        assertEquals("", restoredRole.rule.pattern)
        assertEquals(group.id, restoredRole.rule.groupId)
        assertEquals("New group", restoredRole.newGroupName)
        assertTrue(RulesImport.previewRoles(encodedRole, emptyList(), emptyList()).entries.isEmpty())

        val rep = ReplacementRule(id = "draft", name = "Partial", find = "", replaceWith = "$", groupId = group.id)
        val restoredRep = RuleDrafts.readReplacement(RuleDrafts.encodeReplacement(rep, listOf(group), "", emptyMap()))
        assertEquals("", restoredRep.rule.find)
        assertEquals("$", restoredRep.rule.replaceWith)
        assertEquals(group.id, restoredRep.rule.groupId)

        val fields = mapOf("priority" to "", "speechRate" to "NaN", "speechPitch" to "", "contextChars" to "0")
        val invalidRole = RoleRule(name = "Role", pattern = "[", voiceIds = listOf("voice"))
        val restoredInvalid = RuleDrafts.readRole(RuleDrafts.encodeRole(invalidRole, emptyList(), "", fields))
        assertEquals(fields, restoredInvalid.fields)
        assertEquals("[", restoredInvalid.rule.pattern)

        for (value in listOf("NaN", "Infinity", "1e39", "", "999999999999999999999999999999999999999999999999999999999")) {
            val nonFinite = RoleRule(name = "", pattern = "", voiceIds = emptyList(), speechRate = RuleDrafts.finiteMultiplier(value))
            val restored = RuleDrafts.readRole(RuleDrafts.encodeRole(nonFinite, emptyList(), "", mapOf("speechRate" to value)))
            assertEquals(1f, restored.rule.speechRate)
            assertEquals(value, restored.fields["speechRate"])
        }
    }

    @Test
    fun draftBaselinesDistinguishNewAndEditedRulesAcrossReopen() {
        val newDraft = RoleRule(id = "new", name = "New", pattern = "name", voiceIds = listOf("voice"))
        val restoredNew = RuleDrafts.readRole(RuleDrafts.encodeRole(newDraft, emptyList(), "", emptyMap(), null))
        assertNull(restoredNew.expected)
        val newRepo = RulesRepository(Files.createTempDirectory("draft-new").toFile())
        assertEquals(newDraft.id, newRepo.upsertRole(restoredNew.rule, expected = restoredNew.expected).items.single().id)

        val editRepo = RulesRepository(Files.createTempDirectory("draft-edit").toFile())
        val original = editRepo.upsertRole(RoleRule(id = "role", name = "Before", pattern = "x", voiceIds = listOf("voice"))).items.single()
        val restoredEdit = RuleDrafts.readRole(RuleDrafts.encodeRole(original.copy(name = "After"), emptyList(), "", emptyMap(), original))
        assertEquals(original, restoredEdit.expected)
        assertEquals("After", editRepo.upsertRole(restoredEdit.rule, expected = restoredEdit.expected).items.single().name)
        assertThrows(RulesStoreException::class.java) { editRepo.upsertRole(restoredEdit.rule, expected = restoredEdit.expected) }

        val originalRep = ReplacementRule(id = "rule", name = "Before", find = "a", replaceWith = "b")
        val restoredRep = RuleDrafts.readReplacement(
            RuleDrafts.encodeReplacement(originalRep.copy(replaceWith = "c"), emptyList(), "Group", mapOf("note" to ""), originalRep),
        )
        assertEquals(originalRep, restoredRep.expected)
        assertEquals("c", restoredRep.rule.replaceWith)
        assertEquals("", restoredRep.fields["note"])
    }
}
