package app.noveltts.data.config

import app.noveltts.domain.*
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/** Opt-in: exercise the product importer against private originals, never regenerate or modify those originals. */
class ReplacementFixtureAssessmentTest {
    @Test(timeout = 120_000)
    fun assessOriginalFilesThroughCurrentImporterAndPipeline() {
        assumeTrue(System.getenv("NOVELTTS_FIXTURE_ASSESSMENT") == "1")
        val root = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "test-fixtures/replacements").isDirectory }
        val sources = listOf("multitts-replacements-original.yaml" to 781, "multitts-polyphones-xinyuanchuyu-original.zip" to 293)
        val reports = JSONArray()
        var combined = RuleSet<ReplacementRule>()
        val book = BookRoleProfile(id = "assessment", name = "assessment", characters =
            listOf("方源", "方正", "单于", "长孙").mapIndexed { index, name -> BookCharacter(id = "person-$index", name = name, voiceId = "voice-$index") })
        val effective = book.withRules(RuleSet(), "dialogue")
        val inputs = linkedMapOf(
            "punctuation" to "方源说道：“你好……价格是3/4=0.75，520也可以。”",
            "polyphones" to "方源说道：“银行行长重新走了一行，长大后了解重庆的音乐。”",
            "quotes" to "方源问道：「你还好吗？」\n方正答道：“我很好！”",
            "names" to "单于说道：“请让长孙进来。”\n长孙答道：“好。”",
        )
        File(root, "test-fixtures/novels").listFiles()!!.single { it.extension == "txt" }.bufferedReader().use { reader ->
            reader.lineSequence().map { it.trim() }.filter { it.length in 100..1500 }.take(12)
                .forEachIndexed { index, text -> inputs["novel-${index + 1}"] = text }
        }
        for ((fileName, expectedCount) in sources) {
            val file = File(root, "test-fixtures/replacements/$fileName")
            val text = file.inputStream().use(RulesImport::readReplacementText)
            val before = file.readBytes().let { java.security.MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { byte -> "%02x".format(byte) } }
            val source = Yaml(SafeConstructor(LoaderOptions())).load<Map<String, Any?>>(
                text.substringAfter('\n'),
            ).getValue("replaces") as List<*>
            val raw = source.map { it as Map<*, *> }
            val started = System.nanoTime()
            val preview = RulesImport.previewReplacements(text, emptyList(), emptyList(), sourceName = fileName)
            assertEquals(expectedCount, preview.detectedCount)
            assertTrue(preview.failures.toString(), preview.failures.isEmpty())
            assertEquals(expectedCount, preview.entries.size)
            val all = RulesImport.mergeReplacements(preview.copy(keepBoth = true), RuleSet(), RuleImportStrategy.SKIP)
            assertEquals(raw.map { it["source"] }, all.items.map { it.find })
            assertEquals(raw.map { it["target"] }, all.items.map { it.replaceWith })
            assertEquals(raw.map { it["activate"] }, all.items.map { it.enabled })
            assertEquals(raw.map { it["regex"] }, all.items.map { it.isRegex })
            assertEquals(raw.map { it["name"] }, all.items.map { it.name })
            val skipped = RulesImport.mergeReplacementsResult(preview, RuleSet(), RuleImportStrategy.SKIP)
            assertEquals(expectedCount, skipped.report.imported + skipped.report.skipped.size)
            val repeated = RulesImport.previewReplacements(text, all.groups, all.items, sourceName = fileName)
            val repeatResult = RulesImport.mergeReplacementsResult(repeated, all, RuleImportStrategy.SKIP)
            assertEquals(0, repeatResult.report.imported)
            assertEquals(expectedCount, repeatResult.report.skipped.size)
            assertEquals(all, repeatResult.configuration)
            val againstPrevious = RulesImport.previewReplacements(text, combined.groups, combined.items, sourceName = fileName)
            val sourceCounts = JSONObject()
            againstPrevious.entries.flatMap { entry -> entry.matches.map { entry.position to it } }
                .groupBy { it.second.sourceName }.forEach { (name, matches) ->
                    sourceCounts.put(name, JSONObject().put("affectedIncoming", matches.map { it.first }.distinct().size)
                        .put("identical", matches.filter { it.second.conflict == RuleImportConflict.SAME_CONTENT }.map { it.first }.distinct().size)
                        .put("different", matches.filter { it.second.conflict != RuleImportConflict.SAME_CONTENT }.map { it.first }.distinct().size))
                }
            combined = RulesImport.mergeReplacements(againstPrevious.copy(keepBoth = true), combined, RuleImportStrategy.SKIP)
            fun plan(text: String, rules: List<ReplacementRule>) = TextPipeline.build(text,
                BuiltInRoleSettings().withVoices("narrator", "dialogue"), effective.items, rules, false,
                roleGroups = effective.groups, replacementGroups = all.groups,
                preferredRoleIds = book.characters.map { book.roleId(it.id) })
            val cases = JSONArray()
            inputs.forEach { (name, input) ->
                val baseline = plan(input, emptyList())
                val result = plan(input, all.items)
                assertTrue(result.issues.toString(), result.issues.isEmpty())
                val beforeRoles = baseline.segments.filter { it.isDialogue }.map { it.roleId }
                val afterRoles = result.segments.filter { it.isDialogue }.map { it.roleId }
                assertEquals(beforeRoles, afterRoles)
                cases.put(JSONObject().put("case", name).put("chars", input.length)
                    .put("issues", result.issues.size).put("roleSequenceChanged", beforeRoles != afterRoles)
                    .put("changedRules", result.replacements.size))
            }
            reports.put(JSONObject().put("file", fileName).put("sha256", before)
                .put("detected", expectedCount).put("valid", preview.entries.size).put("failed", preview.failures.size)
                .put("enabled", all.items.count { it.enabled }).put("groups", all.groups.size)
                .put("internalConflicts", preview.conflictCount).put("defaultImported", skipped.report.imported)
                .put("defaultSkipped", skipped.report.skipped.size).put("keepBothImported", all.items.size)
                .put("repeatSkipped", repeatResult.report.skipped.size).put("conflictsBySource", sourceCounts)
                .put("elapsedMsIncludingPipeline", (System.nanoTime() - started) / 1_000_000).put("cases", cases))
        }
        assertEquals(1074, combined.items.size)
        val output = File(root, ".tmp/replacement-import-20261207").apply { mkdirs() }
        File(output, "fixture-assessment.json").writeText(JSONObject().put("date", "2026-12-07")
            .put("scope", "JVM native YAML/ZIP import, conflict handling and text pipeline; no device or speech synthesis")
            .put("combinedKeepBoth", combined.items.size).put("sources", reports).toString(2))
    }
}
