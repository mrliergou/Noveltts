package app.noveltts.data.config

import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RoleMatchMode
import app.noveltts.domain.RoleMatchScope
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.TextPipeline
import app.noveltts.domain.VoiceSelectionMode
import app.noveltts.domain.VoicePreference
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RulesRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    private fun role(id: String, name: String = id) = RoleRule(
        id = id, name = name, pattern = "master|teacher", voiceIds = listOf("a", "b"),
        matchScope = RoleMatchScope.AUTO, speechRate = 1.35f, speechPitch = 0.8f,
        speechVolume = 0.45f, enabled = false, voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN,
    )

    private fun simpleRole(id: String) = RoleRule(id = id, name = id, pattern = id, voiceIds = listOf("voice"))
    private fun replacement(id: String) = ReplacementRule(id = id, name = id, find = id, replaceWith = "value")
    private fun root(items: String, schema: Int = 2) = """{"schema":$schema,"items":$items}"""

    private fun storedRoles(text: String): RuleSet<RoleRule> {
        val directory = temp.newFolder()
        File(directory, "roles.json").writeText(text)
        return RulesRepository(directory).loadRoles()
    }

    private fun importedRoles(text: String) = RulesImport.previewRoles(text, emptyList(), emptyList())

    @Test
    fun missingFilescorruptFilesAndUnsupportedSchemasEnforceBoundaries() {
        val directory = temp.newFolder("config")
        val repository = RulesRepository(directory)
        assertEquals(RuleSet<RoleRule>(), repository.loadRoles())
        assertEquals(RuleSet<ReplacementRule>(), repository.loadReplacements())
        assertFalse(File(directory, "roles.json").exists())

        val broken = """{"schema":2,"items":[{"id":"""
        File(directory, "roles.json").writeText(broken)
        assertThrows(RulesStoreException::class.java) { repository.loadRoles() }
        assertEquals(broken, File(directory, "roles.json").readText())
        assertEquals(broken, File(directory, "roles.json.corrupt").readText())
        assertFalse(File(directory, "roles.json.bak").exists())

        File(directory, "replacements.json").writeText("""{"schema":2,"items":"oops"}""")
        assertThrows(RulesStoreException::class.java) { repository.loadReplacements() }
        assertTrue(File(directory, "replacements.json.corrupt").exists())

        val nonObject = """{"schema":2,"items":[{"id":"a","name":"甲","pattern":"甲","voiceIds":["v"]},"oops"]}"""
        val dir2 = temp.newFolder("config2")
        File(dir2, "roles.json").writeText(nonObject)
        assertThrows(RulesStoreException::class.java) { RulesRepository(dir2).loadRoles() }
        assertEquals(nonObject, File(dir2, "roles.json").readText())

        for (badSchema in listOf(1, 3)) {
            val dirSchema = temp.newFolder("schema-$badSchema")
            val content = """{"schema":$badSchema,"groups":[],"items":[]}"""
            File(dirSchema, "roles.json").writeText(content)
            assertThrows(RulesStoreException::class.java) { RulesRepository(dirSchema).loadRoles() }
            assertEquals(content, File(dirSchema, "roles.json").readText())
            assertFalse(File(dirSchema, "roles.json.bak").exists())
        }
    }

    @Test
    fun codecRoundTripsAllV2FieldsAndNormalizesIdsGroupsAndEnums() {
        val idJson = root("""[{"name":"  Alice  ","pattern":"a"},{"pattern":"b"},{"name":"Alice","pattern":"c"}]""")
        val stored = storedRoles(idJson).items
        val imported = importedRoles(idJson).entries.map { it.rule }
        assertEquals(listOf("Alice", "role-1", "Alice#2"), stored.map { it.id })
        assertEquals(listOf("import-role-0", "import-role-1", "import-role-2"), imported.map { it.id })
        assertEquals(listOf("Alice", "b", "Alice"), stored.map { it.name })
        assertEquals(stored.map { it.name }, imported.map { it.name })

        val enumJson = root(
            """[{"id":"r","pattern":"r","matchMode":"future","matchScope":"future",
                "voiceSelectionMode":"future","contextChars":9000,"speechRate":"NaN","speechPitch":99,"speechVolume":-1,
                "voiceIds":["",null,"noveltts:new"]}]""",
        )
        val expectedFallback = RoleRule(
            id = "r", name = "r", pattern = "r", voiceIds = listOf("noveltts:new"),
            contextChars = 2000, speechRate = 1f, speechPitch = 4f, speechVolume = 0f,
        )
        assertEquals(expectedFallback, storedRoles(enumJson).items.single())
        assertEquals(expectedFallback, importedRoles(enumJson).entries.single().rule)
        assertEquals(expectedFallback.copy(name = ""), RuleDrafts.readRole(enumJson).rule)

        val groupJson = """{"schema":2,"groups":[null,1,{"id":""},{"id":"g","name":"","enabled":false},
            {"id":"g","name":"ignored"}],"items":[{"id":"r","pattern":"r","groupId":"missing"}]}"""
        val expectedGroups = listOf(RuleGroup.DEFAULT, RuleGroup(id = "g", name = "g", enabled = false))
        assertEquals(expectedGroups, storedRoles(groupJson).groups)
        assertEquals(expectedGroups, importedRoles(groupJson).groups)
        assertEquals(RuleGroup.DEFAULT_ID, storedRoles(groupJson).items.single().groupId)

        val fullRole = RoleRule(
            id = "r", name = "Alice", pattern = "a.*", voiceIds = listOf("noveltts:a", "noveltts:b"),
            priority = 7, onlyDialogue = false, enabled = false, groupId = "g", matchMode = RoleMatchMode.EXACT,
            voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN, sortIndex = 8, matchScope = RoleMatchScope.NEXT_NARRATION,
            contextChars = 123, speechRate = 1.5f, speechPitch = 0.5f, speechVolume = 0.75f,
            voicePreference = VoicePreference.FEMALE,
        )
        val set = RuleSet(listOf(RuleGroup.DEFAULT, RuleGroup(id = "g", name = "G", enabled = false, order = 200)), listOf(fullRole))
        val directory = temp.newFolder()
        val repo = RulesRepository(directory)
        repo.saveRoles(set)
        val exported = RulesImport.exportRoles(set)
        val storedJson = JSONObject(File(directory, "roles.json").readText())
        val externalJson = JSONObject(exported)
        assertEquals(storedJson.getJSONArray("items").toString(), externalJson.getJSONArray("items").toString())
        assertEquals(17, externalJson.getJSONArray("items").getJSONObject(0).length())
        assertEquals("FEMALE", externalJson.getJSONArray("items").getJSONObject(0).getString("voicePreference"))
        assertFalse(externalJson.getJSONArray("items").getJSONObject(0).has("voiceId"))
        assertEquals(set, repo.loadRoles())
        assertEquals(fullRole, importedRoles(exported).entries.single().rule)
        assertEquals(fullRole, RuleDrafts.readRole(exported).rule)

        val repJson = root(
            """[{"find":"","name":"ignored"},{"find":" ","name":"  ","scope":"ROLE",
                "targetRoleId":"missing-role","replaceWith":"x","isRegex":true,"sortIndex":3,"enabled":false}]""",
        )
        val repDir = temp.newFolder()
        File(repDir, "replacements.json").writeText(repJson)
        val storedRep = RulesRepository(repDir).loadReplacements().items.single()
        val expectedRep = ReplacementRule(
            id = "replacement-1", name = " ", find = " ", replaceWith = "x",
            isRegex = true, enabled = false, sortIndex = 3, scope = ReplacementScope.ROLE, targetRoleId = "missing-role",
        )
        assertEquals(expectedRep, storedRep)
        RulesRepository(repDir).saveReplacements(RuleSet(items = listOf(storedRep)))
        val encodedRep = JSONObject(File(repDir, "replacements.json").readText()).getJSONArray("items")
        assertEquals(10, encodedRep.getJSONObject(0).length())
    }

    @Test
    fun roleAndReplacementUpsertsPreserveBackupsGroupsSortPositionsAndUniqueNames() {
        val directory = temp.newFolder()
        val repository = RulesRepository(directory)
        repository.saveRoles(RuleSet(items = listOf(role("before"))))
        repository.upsertRole(role("draft"), requireUniqueName = true)
        assertEquals(role("draft").copy(sortIndex = 1), repository.loadRoles().items.single { it.id == "draft" })
        assertEquals("before", JSONObject(File(directory, "roles.json.bak").readText()).getJSONArray("items").getJSONObject(0).getString("id"))

        val previous = File(directory, "roles.json").readText()
        assertThrows(IllegalArgumentException::class.java) {
            repository.upsertRole(role("second", " draft "), requireUniqueName = true)
        }
        assertEquals(previous, File(directory, "roles.json").readText())

        val booksDir = temp.newFolder()
        val books = BookRolesRepository(booksDir)
        books.create(BookRoleProfile(name = "本书"))
        books.saveCharacter(books.load().books.single(), BookCharacter("c", "易心", listOf("小易"), "noveltts:pack:fake:missing"), emptySet())
        val source = books.load().books.single()
        val bookRules = RulesRepository(booksDir)
        val draft = source.globalRoleDraft("c")
        bookRules.upsertRole(draft, requireNew = true)
        assertThrows(RulesStoreException::class.java) {
            bookRules.upsertRole(draft.copy(voiceIds = listOf("overwrite")), requireNew = true)
        }
        assertEquals(draft, bookRules.loadRoles().items.single())

        val editorDir = temp.newFolder()
        val editorRepo = RulesRepository(editorDir)
        val latestGroup = RuleGroup(id = "latest", name = "Latest", order = 800)
        editorRepo.saveRoles(RuleSet(groups = listOf(RuleGroup.DEFAULT, latestGroup), items = listOf(simpleRole("before"))))
        val newGroup = RuleGroup(id = "new", name = "New", order = 1)
        val savedRoleSet = editorRepo.upsertRole(simpleRole("draft"), newGroup = newGroup)
        assertEquals(900, savedRoleSet.groups.single { it.id == newGroup.id }.order)

        val target = RuleGroup(id = "target", name = "Target")
        val other = replacement("other").copy(sortIndex = 7)
        editorRepo.saveReplacements(
            RuleSet(
                groups = listOf(RuleGroup.DEFAULT, target),
                items = listOf(other, replacement("first").copy(groupId = target.id), replacement("last").copy(groupId = target.id, sortIndex = 10)),
            ),
        )
        val inserted = editorRepo.upsertReplacement(replacement("middle").copy(groupId = target.id, sortIndex = 1))
        assertEquals(listOf("first", "middle", "last"), inserted.items.filter { it.groupId == target.id }.map { it.id })
        assertEquals(other, inserted.items.single { it.id == "other" })
        assertEquals(RuleGroup.DEFAULT_ID, editorRepo.upsertRole(simpleRole("r").copy(groupId = "removed")).items.single { it.id == "r" }.groupId)
        assertEquals(RuleGroup.DEFAULT_ID, editorRepo.upsertReplacement(replacement("p").copy(groupId = "removed")).items.single { it.id == "p" }.groupId)
    }

    @Test
    fun ruleMutationsEnforceOptimisticConcurrencyDragAnchorsAndTargetedReplacements() {
        val repo = RulesRepository(temp.newFolder())
        val original = repo.upsertRole(simpleRole("a")).items.single()
        repo.upsertRole(original.copy(name = "Changed"))
        assertThrows(RulesStoreException::class.java) { repo.upsertRole(original.copy(pattern = "draft"), expected = original) }
        RuleMutations(repo).roles { it.copy(items = emptyList()) }
        assertThrows(RulesStoreException::class.java) { repo.upsertRole(original, expected = original) }

        RuleImportStrategy.entries.forEach { strategy ->
            val importRepo = RulesRepository(temp.newFolder())
            importRepo.upsertRole(simpleRole("a"))
            val current = importRepo.loadRoles()
            val preview = RulesImport.previewRoles(RulesImport.exportRoles(RuleSet(items = listOf(simpleRole("b")))), current.groups, current.items)
            importRepo.upsertRole(simpleRole("c"))
            val result = RuleMutations(importRepo).applyRoles(preview, strategy)
            assertTrue(result is RulesImportApplyResult.PreviewChanged)
            val refreshed = (result as RulesImportApplyResult.PreviewChanged).preview
            assertTrue(RuleMutations(importRepo).applyRoles(refreshed, strategy) is RulesImportApplyResult.Applied)
        }

        val ids = listOf("a", "b", "c", "d")
        assertEquals(RuleMutations.MoveAnchor("c", false), RuleMutations.anchor(ids, "a", 2))
        assertEquals(RuleMutations.MoveAnchor("b", false), RuleMutations.anchor(ids, "c", 1))
        assertEquals(RuleMutations.MoveAnchor("d", true), RuleMutations.anchor(ids, "a", Int.MAX_VALUE))
        assertNull(RuleMutations.anchor(ids, "b", 2))
        val anchor = requireNotNull(RuleMutations.anchor(ids, "a", 2))
        val current = RuleSet(items = ids.mapIndexed { index, id -> simpleRole(id).copy(sortIndex = index) })
        val moved = RuleMutations.move(current, "a", RuleGroup.DEFAULT_ID, anchor.id, anchor.after, { it.id }, { it.groupId }, { it.sortIndex }) { r, g, i ->
            r.copy(groupId = g, sortIndex = i)
        }
        assertEquals(listOf("b", "a", "c", "d"), moved.items.map { it.id })

        val targetDir = temp.newFolder()
        val targetRepo = RulesRepository(targetDir)
        targetRepo.upsertRole(simpleRole("a"))
        targetRepo.upsertReplacement(ReplacementRule(id = "r", name = "r", find = "hello", replaceWith = "changed", scope = ReplacementScope.ROLE, targetRoleId = "a"))
        val beforeBytes = File(targetDir, "replacements.json").readBytes()
        RuleMutations(targetRepo).roles { it.copy(items = it.items.filterNot { r -> r.id == "a" }) }
        assertArrayEquals(beforeBytes, File(targetDir, "replacements.json").readBytes())
        val pipelineResult = TextPipeline.build("hello", BuiltInRoleSettings(), emptyList(), targetRepo.loadReplacements().items, false)
        assertEquals("hello", pipelineResult.segments.single().text)
        assertTrue(pipelineResult.issues.any { it.ruleId == "r" })

        val oldGroup = RuleGroup(id = "g", name = "Old", order = 100)
        val latestGroup = oldGroup.copy(name = "Concurrent", order = 900)
        val savedGroup = RuleMutations.saveGroup(RuleSet<RoleRule>(groups = listOf(RuleGroup.DEFAULT, latestGroup)), oldGroup.copy(enabled = false), oldGroup)
        assertEquals(latestGroup.copy(enabled = false), savedGroup.groups.single { it.id == "g" })

        // File-stamp cache hits on unchanged file and invalidates immediately on same-length external edits
        val cacheDir = temp.newFolder()
        val cacheRepo = RulesRepository(cacheDir)
        cacheRepo.saveReplacements(RuleSet(items = listOf(ReplacementRule(id = "r1", name = "n1", find = "aaa", replaceWith = "bbb"))))
        val firstLoad = cacheRepo.loadReplacements()
        val secondLoad = cacheRepo.loadReplacements()
        assertTrue(firstLoad === secondLoad)
        val repFile = File(cacheDir, "replacements.json")
        repFile.writeText(repFile.readText().replace("bbb", "ccc"))
        val afterExternalEdit = cacheRepo.loadReplacements()
        assertEquals("ccc", afterExternalEdit.items.single().replaceWith)
    }

    @Test
    fun racyCleanMetaShortCircuitsStableFilesAndStillInvalidatesOnEdit() {
        val meta = ConfigFileMeta(size = 128L, lastModifiedMillis = 10_000L, fileKey = "ino-1")
        assertFalse(meta.isRacyClean(nowMillis = 11_999L, verifiedAtMillis = 12_000L))
        assertFalse(meta.isRacyClean(nowMillis = 15_000L, verifiedAtMillis = 11_999L))
        assertFalse(meta.isRacyClean(nowMillis = 9_000L, verifiedAtMillis = 15_000L))
        assertTrue(meta.isRacyClean(nowMillis = 12_000L, verifiedAtMillis = 12_000L))

        val dir = temp.newFolder("racy-clean")
        val repo = RulesRepository(dir)
        repo.saveReplacements(RuleSet(items = listOf(ReplacementRule(id = "r1", name = "n1", find = "foo", replaceWith = "bar"))))
        val repFile = File(dir, "replacements.json")
        assertTrue(repFile.setLastModified(System.currentTimeMillis() - 10_000L))

        val loaded1 = repo.loadReplacements()
        val loaded2 = repo.loadReplacements()
        assertTrue(loaded1 === loaded2)

        repFile.writeText(repFile.readText().replace("bar", "baz"))
        val reloaded = repo.loadReplacements()
        assertEquals("baz", reloaded.items.single().replaceWith)
    }
}
