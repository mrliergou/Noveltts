package app.noveltts.ui.rules

import app.noveltts.data.config.ReplacementImportMatch
import app.noveltts.data.config.RuleImportConflict
import app.noveltts.data.config.RuleImportEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportConflictPresentationTest {
    private fun match(id: String, source: String, kind: RuleImportConflict) =
        ReplacementImportMatch(id, id, source, source, kind, "result", true, "find")

    @Test fun multipleStoredMatchesCountOneIncomingEntryPerSourceAndKeepOnlyThatSourcesDetails() {
        val sources = importConflictSources(listOf(
            RuleImportEntry("first", "group", RuleImportConflict.SAME_FIND, position = 1, matches = listOf(
                match("a1", "A", RuleImportConflict.SAME_CONTENT),
                match("a2", "A", RuleImportConflict.SAME_FIND),
                match("b1", "B", RuleImportConflict.SAME_CONTENT),
            )),
            RuleImportEntry("second", "group", RuleImportConflict.SAME_CONTENT, position = 2, matches = listOf(
                match("a3", "A", RuleImportConflict.SAME_CONTENT),
                match("a4", "A", RuleImportConflict.SAME_CONTENT),
            )),
        ))
        assertEquals(listOf("A", "B"), sources.map { it.name })
        assertEquals(1, sources[0].duplicateCount)
        assertEquals(1, sources[0].changedCount)
        assertEquals(listOf(1, 2), sources[0].entries.map { it.position })
        assertEquals(listOf("a1", "a2"), sources[0].entries.first().matches.map { it.ruleId })
        assertEquals(1, sources[1].duplicateCount)
        assertEquals(0, sources[1].changedCount)
        assertEquals(listOf("b1"), sources[1].entries.single().matches.map { it.ruleId })
    }

    @Test fun internalDuplicatesAndUnknownSourcesRemainSeparateAndNewRulesDoNotCreateSourceRows() {
        val sources = importConflictSources(listOf(
            RuleImportEntry("new", "group", RuleImportConflict.NONE, position = 1),
            RuleImportEntry("duplicate", "group", RuleImportConflict.SAME_CONTENT, position = 2, matches = listOf(
                match("earlier", "incoming", RuleImportConflict.SAME_CONTENT),
                match("stored", "existing", RuleImportConflict.SAME_CONTENT),
            )),
        ))
        assertEquals(listOf("incoming", "existing"), sources.map { it.name })
        assertTrue(sources.all { it.entries.size == 1 && it.entries.single().position == 2 })
        assertTrue(sources.all { it.duplicateCount == 1 && it.changedCount == 0 })
    }

    @Test fun identicallyNamedPackagesKeepTheirDistinctSourceIds() {
        val sources = importConflictSources(listOf(RuleImportEntry(
            "incoming", "group", RuleImportConflict.SAME_ID, position = 3,
            matches = listOf(
                match("a", "hashA", RuleImportConflict.SAME_ID).copy(sourceName = "rules.yaml"),
                match("b", "hashB", RuleImportConflict.SAME_CONTENT).copy(sourceName = "rules.yaml"),
            ),
        )))
        assertEquals(2, sources.size)
        assertEquals(listOf(1, 0), sources.map { it.changedCount })
        assertEquals(listOf("a", "b"), sources.map { it.entries.single().matches.single().ruleId })
    }
}
