package app.noveltts.data.config

import app.noveltts.domain.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReplacementImportTest {
    @get:Rule val temp = TemporaryFolder()
    private fun rule(id: String, find: String = id, to: String = "new-$id", name: String = id) =
        ReplacementRule(id = id, name = name, find = find, replaceWith = to)
    private fun preview(items: List<ReplacementRule>, current: RuleSet<ReplacementRule> = RuleSet(), name: String = "A.yaml") =
        RulesImport.previewReplacements(RulesImport.exportReplacements(RuleSet(items = items)), current.groups, current.items, sourceName = name)

    @Test fun yamlKeepsInterleavedOrderFlagsWhitespaceAndDuplicateNames() {
        val text = """
            !!org.nobody.multitts.tts.replace.ReplaceConfig
            replaces:
            - {name: same, source: a, target: ' x ', group: first, activate: false, regex: false}
            - {name: same, source: b, target: '', group: other, activate: true, regex: false}
            - {name: third, source: c, target: z, group: first, activate: true, regex: false}
        """.trimIndent()
        val p = RulesImport.previewReplacements(text, emptyList(), emptyList(), sourceName = "source.yaml")
        assertEquals(3, p.detectedCount)
        assertTrue(p.failures.isEmpty())
        assertEquals(listOf("same", "same", "third"), p.entries.map { it.rule.name })
        val merged = RulesImport.mergeReplacements(p, RuleSet(), RuleImportStrategy.SKIP)
        assertEquals(listOf("a", "b", "c"), merged.items.map { it.find })
        assertEquals(listOf(" x ", "", "z"), merged.items.map { it.replaceWith })
        assertFalse(merged.items.first().enabled)
        assertTrue(merged.items.all { it.importSourceName == "source.yaml" })
    }

    @Test fun mixedInvalidEntriesHavePositionsAndReasonsAndDoNotBlockValidOnes() {
        val text = """{"schema":2,"items":[{"find":"a","replaceWith":"b"},7,{"find":""},{"find":"[","isRegex":true},{"find":"(x)","isRegex":true,"replaceWith":"${'$'}2"},{"find":"ok","isRegex":"yes"}]}"""
        val p = RulesImport.previewReplacements(text, emptyList(), emptyList())
        assertEquals(6, p.detectedCount)
        assertEquals(1, p.entries.size)
        assertEquals(listOf(2, 3, 4, 5, 6), p.failures.map { it.position })
        assertTrue(p.failures.all { it.reason.isNotBlank() })
        val merged = RulesImport.mergeReplacementsResult(p, RuleSet(), RuleImportStrategy.SKIP)
        assertEquals(1, merged.report.imported)
        assertEquals(6, merged.report.imported + merged.report.failures.size + merged.report.skipped.size)
    }

    @Test fun aThenBThenCAreComparedByContentAndRetainSourcesAcrossReload() {
        val repo = RulesRepository(temp.newFolder())
        val a = preview(listOf(rule("a", "银行", "银杭"), rule("a2", "…", "。")))
        RuleMutations(repo).applyReplacements(a, RuleImportStrategy.SKIP)
        val afterA = repo.loadReplacements()
        val b = preview(listOf(rule("b", "银行", "银杭", "different-name"), rule("b2", "音乐", "音岳")), afterA, "B.yaml")
        assertEquals(1, b.conflictCount)
        assertEquals(RuleImportConflict.SAME_CONTENT, b.entries.first().conflict)
        assertEquals("A.yaml", b.entries.first().matches.single().sourceName)
        val appliedB = RuleMutations(repo).applyReplacements(b, RuleImportStrategy.SKIP) as RulesImportApplyResult.Applied
        assertEquals(1, appliedB.report.imported)
        assertEquals(1, appliedB.report.skipped.size)
        val reloaded = repo.loadReplacements()
        val c = preview(listOf(rule("c", "…", "。"), rule("c2", "音乐", "音月"), rule("c3", "新词", "新读法")), reloaded, "C.yaml")
        assertEquals(2, c.conflictCount)
        assertEquals(setOf("A.yaml", "B.yaml"), c.entries.flatMap { it.matches }.map { it.sourceName }.toSet())
        assertEquals(RuleImportConflict.SAME_FIND, c.entries[1].conflict)
        assertEquals("音岳", c.entries[1].matches.single().replacement)
        val appliedC = RuleMutations(repo).applyReplacements(c, RuleImportStrategy.SKIP) as RulesImportApplyResult.Applied
        assertEquals(1, appliedC.report.imported)
        assertEquals(2, appliedC.report.skipped.size)
        assertEquals(4, repo.loadReplacements().items.size)
        val repeated = preview(listOf(rule("c3", "新词", "新读法")), repo.loadReplacements(), "renamed-C.yaml")
        assertEquals(1, repeated.conflictCount)
    }

    @Test fun sameNamesAreNotDuplicatesAndScopeAndLiteralRegexRemainDistinct() {
        val current = RuleSet(items = listOf(rule("a", "a", "b", "same")))
        val p = preview(listOf(rule("b", "x", "y", "same"), rule("r", "a", "b").copy(isRegex = true),
            rule("s", "a", "b").copy(scope = ReplacementScope.DIALOGUE)), current)
        assertEquals(0, p.conflictCount)
        assertEquals(4, RulesImport.mergeReplacements(p, current, RuleImportStrategy.SKIP).items.size)
    }

    @Test fun preserveBothThenCompareOneEntryAgainstSeveralSourcesWithoutDoubleCounting() {
        val a = RulesImport.mergeReplacements(preview(listOf(rule("a", "word", "one"))), RuleSet(), RuleImportStrategy.SKIP)
        val b = preview(listOf(rule("b", "word", "one")), a, "B.yaml").copy(keepBoth = true)
        val both = RulesImport.mergeReplacements(b, a, RuleImportStrategy.SKIP)
        val c = preview(listOf(rule("c", "word", "two")), both, "C.yaml")
        assertEquals(1, c.conflictCount)
        assertEquals(2, c.entries.single().matches.size)
        val replaced = RulesImport.mergeReplacementsResult(c, both, RuleImportStrategy.OVERWRITE)
        assertEquals(1, replaced.configuration.items.size)
        assertEquals(1, replaced.report.imported)
        assertEquals(2, replaced.report.overwritten)
        assertEquals("C.yaml", replaced.configuration.items.single().importSourceName)
    }

    @Test fun duplicatesWithinFileAreReportedAndStrategiesHaveBalancedCounts() {
        val p = preview(listOf(rule("a", "x", "a"), rule("b", "x", "a"), rule("c", "x", "b")))
        assertEquals(2, p.conflictCount)
        assertTrue(p.entries.drop(1).flatMap { it.matches }.all { it.sourceName == "本次文件" })
        val skip = RulesImport.mergeReplacementsResult(p, RuleSet(), RuleImportStrategy.SKIP)
        assertEquals(1, skip.configuration.items.size)
        assertEquals(2, skip.report.skipped.size)
        assertEquals("a", skip.configuration.items.single().id)
        assertEquals("a", skip.configuration.items.single().replaceWith)
        val both = RulesImport.mergeReplacementsResult(p.copy(keepBoth = true), RuleSet(), RuleImportStrategy.SKIP)
        assertEquals(3, both.configuration.items.size)
        assertEquals(3, both.report.imported)
        assertEquals(listOf("a", "a", "b"), both.configuration.items.map { it.replaceWith })
        val overwrite = RulesImport.mergeReplacementsResult(p, RuleSet(), RuleImportStrategy.OVERWRITE)
        assertEquals(1, overwrite.report.imported)
        assertEquals(2, overwrite.report.skipped.size)
        assertEquals(0, overwrite.report.overwritten)
        assertEquals("b", overwrite.configuration.items.single().replaceWith)
    }

    @Test fun overwriteUsesIncomingFieldsButKeepsFirstOldSlotAndGroupSwitch() {
        val oldGroup = RuleGroup("old", "Existing", enabled = false, order = 0)
        val otherGroup = RuleGroup("other", "Other", order = 1)
        val before = rule("before").copy(groupId = oldGroup.id, sortIndex = 0)
        val first = rule("first", "word", "old-a").copy(groupId = oldGroup.id, sortIndex = 1,
            importSourceId = "a", importSourceName = "A.yaml")
        val after = rule("after").copy(groupId = oldGroup.id, sortIndex = 2)
        val second = rule("second", "word", "old-b").copy(groupId = otherGroup.id,
            importSourceId = "b", importSourceName = "B.yaml")
        val current = RuleSet(groups = listOf(oldGroup, otherGroup), items = listOf(before, first, after, second))
        val incoming = rule("new", "word", "new-value", "new-name").copy(enabled = false)
        val p = preview(listOf(incoming), current, "C.yaml")
        val merged = RulesImport.mergeReplacementsResult(p, current, RuleImportStrategy.OVERWRITE)
        val actual = merged.configuration.items
        assertEquals(listOf("before", "first", "after"), actual.map { it.id })
        assertEquals(before, actual.first())
        assertEquals(after, actual.last())
        assertEquals(p.entries.single().rule.copy(id = first.id, groupId = first.groupId, sortIndex = first.sortIndex), actual[1])
        assertEquals(oldGroup, merged.configuration.groups.single { it.id == oldGroup.id })
        assertFalse(actual[1].enabled)
        assertEquals(2, merged.report.overwritten)
        assertEquals(1, merged.report.imported)
        assertTrue(merged.report.skipped.isEmpty())
    }

    @Test fun stalePreviewRefreshesSourcesAndAllInvalidCannotClearCurrentRules() {
        val repo = RulesRepository(temp.newFolder())
        val p = preview(listOf(rule("a")))
        repo.saveReplacements(RuleSet(items = listOf(rule("other", "a", "changed").copy(importSourceId = "b", importSourceName = "B.yaml"))))
        val changed = RuleMutations(repo).applyReplacements(p, RuleImportStrategy.SKIP) as RulesImportApplyResult.PreviewChanged
        assertEquals("B.yaml", changed.preview.entries.single().matches.single().sourceName)
        assertEquals(1, repo.loadReplacements().items.size)
        val invalid = RulesImport.previewReplacements("replaces:\n- {source: '', target: x}", repo.loadReplacements().groups, repo.loadReplacements().items)
        assertThrows(IllegalArgumentException::class.java) { RuleMutations(repo).applyReplacements(invalid, RuleImportStrategy.REPLACE_ALL) }
        assertEquals("changed", repo.loadReplacements().items.single().replaceWith)
    }

    @Test fun zipUsesOneManifestAndRejectsAmbiguityMissingManifestAndOversizedExpandedData() {
        fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip -> entries.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
        }.toByteArray()
        val yaml = "replaces:\n- {source: a, target: b}"
        assertEquals(yaml, RulesImport.readReplacementText(zip("nested/replaces.yaml" to yaml).inputStream()))
        assertThrows(IllegalArgumentException::class.java) { RulesImport.readReplacementText(zip("replaces.yaml" to yaml, "nested/replaces.yml" to yaml).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { RulesImport.readReplacementText(zip("voices.yaml" to yaml).inputStream()) }
        assertThrows(java.io.IOException::class.java) { RulesImport.readReplacementText(zip("replaces.yaml" to "x".repeat(RulesImport.MAX_FILE_BYTES + 1)).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { RulesImport.previewReplacements("!!java.net.URL ['https://example.invalid']", emptyList(), emptyList()) }
    }

    @Test fun maxItemsAndSourceMetadataRoundTrip() {
        val many = JSONObject().put("schema", 2).put("items", JSONArray().apply {
            repeat(5001) { put(JSONObject().put("find", "x$it")) }
        })
        assertThrows(IllegalArgumentException::class.java) { RulesImport.previewReplacements(many.toString(), emptyList(), emptyList()) }
        val r = rule("one").copy(importSourceId = "source-id", importSourceName = "Source.yaml")
        val exported = RulesImport.exportReplacements(RuleSet(items = listOf(r)))
        assertEquals(r, RulesImport.previewReplacements(exported, emptyList(), emptyList()).entries.single().rule)
        assertEquals(r, RuleDrafts.readReplacement(exported).rule)
    }

    @Test fun generatedJsonIdsDoNotCreateFalseCrossFileConflictsAndBackupCanRestoreEmptyRules() {
        val a = RulesImport.previewReplacements("""{"schema":2,"items":[{"find":"a"}]}""", emptyList(), emptyList())
        val saved = RulesImport.mergeReplacements(a, RuleSet(), RuleImportStrategy.SKIP)
        val b = RulesImport.previewReplacements("""{"schema":2,"items":[{"find":"b"}]}""", saved.groups, saved.items)
        assertEquals(0, b.conflictCount)
        val emptyBackup = RulesImport.previewReplacements(RulesImport.exportReplacements(RuleSet()), saved.groups, saved.items, externalImport = false)
        assertTrue(RulesImport.mergeReplacements(emptyBackup, saved, RuleImportStrategy.REPLACE_ALL).items.isEmpty())
    }

    @Test fun declaredGroupAndItemOrderWinsOverJsonArrayOrder() {
        val source = RuleSet(groups = listOf(RuleGroup("b", "B", order = 200), RuleGroup("a", "A", order = 100)),
            items = listOf(rule("b").copy(groupId = "b"), rule("a2").copy(groupId = "a", sortIndex = 2), rule("a1").copy(groupId = "a", sortIndex = 1)))
        val p = RulesImport.previewReplacements(RulesImport.exportReplacements(source), emptyList(), emptyList())
        assertEquals(listOf("a1", "a2", "b"), RulesImport.mergeReplacements(p, RuleSet(), RuleImportStrategy.SKIP).items.map { it.id })
    }
}
