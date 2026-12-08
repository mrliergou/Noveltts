package app.noveltts.data.backup

import app.noveltts.data.config.RulesRepository
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleSet
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestoreTransactionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun failedMultiStoreRestoreRollsBackFilesAndMemory() {
        val root = temp.newFolder("app")
        val role = File(root, "roles.json").apply { writeText("old rules") }
        val settings = File(root, "prefs.xml").apply { writeText("old settings") }
        val credentials = File(root, "secrets.xml").apply { writeText("old ciphertext") }
        val added = File(root, "added.json")
        var memoryRolledBack = false
        val transaction = RestoreTransaction(root, File(root, "journal"))
        assertThrows(IllegalStateException::class.java) {
            transaction.run(listOf(role, settings, credentials, added), { memoryRolledBack = true }) {
                role.writeText("new rules")
                settings.writeText("new settings")
                credentials.writeText("new ciphertext")
                added.writeText("new file")
                error("injected final-step failure")
            }
        }
        assertEquals("old rules", role.readText())
        assertEquals("old settings", settings.readText())
        assertEquals("old ciphertext", credentials.readText())
        assertFalse(added.exists())
        assertTrue(memoryRolledBack)
    }

    @Test
    fun coldStartRecoversPreparedJournalAndRejectsEscapingPaths() {
        val root = temp.newFolder("app")
        val journal = File(root, "journal").apply { mkdirs() }
        val target = File(root, "roles.json").apply { writeText("partial") }
        File(journal, "0.bak").writeText("original")
        val manifest = JSONObject().put("schema", 1).put("phase", "prepared").put(
            "entries",
            JSONArray().put(JSONObject().put("path", "roles.json").put("backup", "0.bak").put("existed", true)),
        )
        File(journal, "manifest.json").writeText(manifest.toString())
        assertTrue(RestoreTransaction(root, journal).recover())
        assertEquals("original", target.readText())

        journal.mkdirs()
        File(journal, "0.bak").writeText("bad")
        manifest.getJSONArray("entries").getJSONObject(0).put("path", "../outside.txt")
        File(journal, "manifest.json").writeText(manifest.toString())
        assertThrows(IllegalArgumentException::class.java) { RestoreTransaction(root, journal).recover() }
        assertFalse(File(root.parentFile, "outside.txt").exists())
    }

    @Test
    fun localRecoveryValidatesCandidatesAndKeepsTheOtherRuleFile() {
        val directory = temp.newFolder("config")
        val repository = RulesRepository(directory)
        val first = RoleRule(name = "first", pattern = "first", voiceIds = listOf("v"))
        repository.saveRoles(RuleSet(items = listOf(first)))
        repository.saveRoles(RuleSet(items = listOf(first.copy(name = "second"))))
        repository.saveReplacements(RuleSet())
        val other = File(directory, "replacements.json").readText()
        File(directory, "roles.json.corrupt").writeText("broken")
        val candidates = repository.recoveryCandidates()
        assertFalse(candidates.single { it.fileName.endsWith(".corrupt") }.valid)
        val backup = candidates.single { it.fileName == "roles.json.bak" }
        assertTrue(backup.valid)
        repository.restoreCandidate(backup)
        assertEquals("first", repository.loadRoles().items.single().name)
        assertEquals(other, File(directory, "replacements.json").readText())
        assertTrue(File(directory, "roles.json.before-recovery.bak").isFile)
    }
}
