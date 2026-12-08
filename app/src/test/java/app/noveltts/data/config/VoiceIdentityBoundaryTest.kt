package app.noveltts.data.config

import app.noveltts.data.backup.BackupCredentials
import app.noveltts.data.backup.BackupManager
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceOverride
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.data.voicepack.VoiceRegistry
import app.noveltts.domain.*
import app.noveltts.engine.PlannedSegment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceIdentityBoundaryTest {
    @get:Rule val temp = TemporaryFolder()
    private val old = "multitts:pack:edgetts:voice"
    private val main = "noveltts:pack:edgetts:voice"
    private fun voice(id: String) = VoiceDescriptor(id, "pack", "pack", "edgetts", "voice", "voice", "voice",
        "zh-CN", 0, false, 24000, 1f, 1f, 1f, "", false, true, null)

    @Test fun generatedIdentityDoesNotTreatOldPrefixAsAnAlias() {
        assertEquals(main, VoiceRegistry.systemName("pack", "edgetts", "voice"))
        assertTrue(VoiceId.belongsToPack(main, "pack"))
        assertFalse(VoiceId.belongsToPack(old, "pack"))
        assertFalse(VoiceId.belongsToPack(main, "pac"))
    }

    @Test fun storedRulesAndDraftBaselinesPreserveReferencesAndUserText() {
        val root = JSONObject().put("schema", 2).put("items", JSONArray().put(JSONObject()
            .put("id", "r").put("name", old).put("pattern", old).put("voiceIds", JSONArray(listOf(old, main)))))
        val directory = temp.newFolder()
        val file = File(directory, "roles.json").apply { writeText(root.toString()) }
        val loaded = RulesRepository(directory).loadRoles()
        assertEquals(listOf(old, main), loaded.items.single().voiceIds)
        assertEquals(old, loaded.items.single().pattern)
        assertEquals(root.toString(), file.readText())
        val legacyRule = loaded.items.single().copy(voiceIds = listOf(old))
        val draft = RuleDrafts.readRole(RuleDrafts.encodeRole(legacyRule, loaded.groups, old,
            mapOf("pattern" to old), expected = legacyRule))
        assertEquals(listOf(old), draft.rule.voiceIds)
        assertEquals(listOf(old), draft.expected!!.voiceIds)
        assertEquals(old, draft.fields["pattern"])
        assertEquals(old, draft.newGroupName)
        RulesRepository(directory).saveRoles(loaded)
        assertEquals(old, JSONObject(file.readText()).getJSONArray("items").getJSONObject(0).getJSONArray("voiceIds").getString(0))
    }

    @Test fun bookPoolReferencesStayDistinctAndMissingBindingSurvives() {
        val book = BookRoleProfile("book", "name", listOf(main), listOf(BookCharacter("c", "person", voiceId = main)), revision = "book-rev")
        val library = BookLibrary(listOf(book), "book", "library-rev")
        val json = JSONObject(BookLibraryJson.encode(library))
        val stored = json.getJSONArray("books").getJSONObject(0)
        stored.put("voicePool", JSONArray(listOf(old, main)))
        stored.getJSONArray("characters").getJSONObject(0).put("voiceId", "multitts:missing:e:v")
        val restored = BookLibraryJson.decode(json.toString())
        assertEquals(listOf(old, main), restored.books.single().voicePool)
        assertEquals("multitts:missing:e:v", restored.books.single().characters.single().voiceId)
        assertEquals("library-rev", restored.revision)
        assertEquals("book-rev", restored.books.single().revision)
        assertEquals("book", restored.activeBookId)
    }

    @Test fun overrideReferencesNeverMergeEvenWhenSuffixMatches() {
        val value = VoiceOverride(alias = old, favorite = true)
        assertEquals(mapOf(old to value, main to value), VoiceOverrides.decode(VoiceOverrides.encode(mapOf(old to value, main to value))))
        val json = JSONObject(VoiceOverrides.encode(mapOf(main to value)))
        val entries = json.getJSONObject("entries")
        entries.put(old, JSONObject(entries.getJSONObject(main).toString()))
        assertEquals(mapOf(old to value, main to value), VoiceOverrides.decode(json.toString()))
        entries.getJSONObject(old).put("alias", "conflicting edit")
        assertEquals(value.copy(alias = "conflicting edit"), VoiceOverrides.decode(json.toString())[old])
        assertEquals(value, VoiceOverrides.decode(json.toString())[main])
    }

    @Test fun repositoryPreservesMissingBindingsUntilExplicitlyReassigned() {
        val directory = temp.newFolder()
        val books = BookRolesRepository(directory)
        val initial = books.create(BookRoleProfile("book", "name", voicePool = listOf(old)), select = true).activeBook!!
        val saved = books.saveCharacter(initial,
            BookCharacter("c", "person", voiceId = old, voiceMode = BookVoiceMode.FIXED), setOf(old))
        assertEquals(listOf(old), saved.books.single().voicePool)
        assertEquals(saved, books.load())
        val prepared = books.prepare(setOf(main)).books.single()
        assertEquals(old, prepared.characters.single().voiceId)
        val rebound = books.saveCharacter(prepared, prepared.characters.single().copy(voiceId = main), setOf(main))
        assertEquals(main, rebound.books.single().characters.single().voiceId)
        val rules = RulesRepository(directory)
        val role = RoleRule(id = "r", name = "name", pattern = "pattern", voiceIds = listOf(old, main))
        val ruleSet = rules.upsertRole(role)
        assertEquals(listOf(old, main), ruleSet.items.single().voiceIds)
        assertEquals(ruleSet, rules.loadRoles())
    }

    @Test fun profilesPreserveAllReferencesAndHintsWithoutConversion() {
        val profile = ReadingProfile("p", old, old, old, old, listOf(old), listOf(old),
            voiceHints = mapOf(old to old, main to old), groupHints = mapOf(old to old))
        val result = ReadingProfiles.decode(ReadingProfiles.encode(listOf(profile))).single()
        assertEquals(listOf(old, old, old), listOf(result.narratorVoice, result.dialogueVoice, result.systemVoice))
        assertEquals(mapOf(old to old, main to old), result.voiceHints)
        assertEquals(mapOf(old to old), result.groupHints)
        assertEquals(old, result.name)
        val json = ReadingProfiles.toArray(listOf(profile))
        json.getJSONObject(0).put("narratorVoice", old)
        assertEquals(old, ReadingProfiles.fromArray(json).single().narratorVoice)
    }

    @Test fun currentBackupReportsMissingReferencesAndAllowsExplicitMapping() {
        val role = RoleRule(id = "r", name = old, pattern = old, voiceIds = listOf(old))
        val text = BackupManager.exportJson(RuleSet(items = listOf(role)), RuleSet(), mapOf("narratorVoice" to old),
            credentials = BackupCredentials(old, old), voiceHints = mapOf(old to old))
        val root = JSONObject(text)
        assertEquals(old, root.getJSONObject("settings").getString("narratorVoice"))
        root.getJSONObject("settings").put("narratorVoice", old)
        root.getJSONArray("roles").getJSONObject(0).put("voiceIds", JSONArray(listOf(old, main)))
        root.put("voiceHints", JSONObject(mapOf(old to old)))
        val parsed = BackupManager.parse(root.toString())
        assertEquals(old, parsed.settings["narratorVoice"])
        assertEquals(BackupCredentials(old, old), parsed.credentials)
        assertEquals(mapOf(old to old), parsed.voiceHints)
        val preview = BackupManager.previewRestore(parsed, emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(listOf(old, main), preview.roles.entries.single().rule.voiceIds)
        assertEquals(old, preview.roles.entries.single().rule.pattern)
        assertEquals(listOf(old), BackupManager.missingVoiceIds(preview, setOf(main)))
        val mapped = BackupManager.remapVoices(preview, mapOf(old to main))
        assertTrue(BackupManager.missingVoiceIds(mapped, setOf(main)).isEmpty())
        assertEquals(listOf(main), mapped.roles.entries.single().rule.voiceIds)
        assertEquals(main, mapped.backup.settings["narratorVoice"])
        assertEquals(old, preview.roles.entries.single().rule.voiceIds.first())
    }

    @Test fun snapshotKeepsMissingReferenceAndUsesVisibleFallback() {
        val planned = PlannedSegment(PipelineSegment(old, true, main, id = "segment", requestedVoiceId = main),
            voice(main), standbyVoice = voice(main), useDefaultStandby = true)
        val array = ReadingSnapshot.encode(listOf(planned))
        assertEquals(planned, ReadingSnapshot.decode(array, listOf(voice(main)), main, main).single())
        array.getJSONObject(0).put("voiceId", old).put("requestedVoiceId", old).put("standbyVoiceId", old)
        val result = ReadingSnapshot.decode(array, listOf(voice(main)), old, old).single()
        assertEquals(old, result.segment.requestedVoiceId)
        assertEquals(old, result.segment.text)
        assertEquals(main, result.voice.systemName)
        assertNotNull(result.segment.fallbackReason)
        array.getJSONObject(0).put("requestedVoiceId", "multitts:missing:e:v").put("voiceId", "multitts:missing:e:v")
        val missing = ReadingSnapshot.decode(array, listOf(voice(main)), old, old).single()
        assertEquals("multitts:missing:e:v", missing.segment.requestedVoiceId)
        assertEquals(old, missing.segment.text)
        assertNotNull(missing.segment.fallbackReason)
    }
}
