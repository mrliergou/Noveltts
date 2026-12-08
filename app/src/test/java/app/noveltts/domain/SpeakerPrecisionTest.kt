package app.noveltts.domain

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Authored regression contrasts, not an accuracy benchmark on unseen novels. */
@RunWith(Parameterized::class)
class SpeakerPrecisionTest(private val id: String, private val row: List<String>) {
    @Test fun attributionMatchesAnnotatedCase() {
        val result = plan(row)
        val quotes = result.segments.filter { it.isDialogue }.groupBy { it.id.split(':')[1] }.values.toList()
        val actual = quotes.map { group ->
            assertEquals("One voice per quote: $id", 1, group.map { it.voiceId }.distinct().size)
            group.first().voiceId.orEmpty()
        }
        val confidence = quotes.map { it.first().attribution!!.confidence.name }
        val shape = result.segments.joinToString("\n") { "${it.id}\t${it.isDialogue}\t${it.text}" }
        val digest = MessageDigest.getInstance("SHA-256").digest(shape.toByteArray())
            .joinToString("") { "%02x".format(it) }
        println("PRECISION\t$id\t${row[1]}\t${row[4]}\t${actual.joinToString(",")}\t${row[5]}\t${confidence.joinToString(",")}\t$digest")
        assertEquals("Speaker: $id", row[4].split(','), actual)
        assertEquals("Confidence: $id", row[5].split(','), confidence)
        assertTrue("Unexpected pipeline issues: $id", result.issues.isEmpty())
        assertEquals(TextPipeline.normalize(row[6].replace("\\n", "\n")), result.transformedText)
        assertTrue(quotes.flatten().all { it.attribution!!.evidence.length <= Attribution.EVIDENCE_CHARS })
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = rows().map { arrayOf(it[0], it) }

        fun rows(): List<List<String>> = requireNotNull(
            SpeakerPrecisionTest::class.java.getResource("/attribution/precision-cases.tsv")
        ).readText().lineSequence().drop(1).filter { it.isNotBlank() }.map {
            it.split('\t').also { columns -> require(columns.size == 7) }
        }.toList()

        fun roles(mode: String): List<RoleRule> {
            fun role(id: String, name: String, pattern: String = name) = RoleRule(
                id = id, name = name, pattern = pattern, voiceIds = listOf(id), matchScope = RoleMatchScope.AUTO
            )
            val y = role("yixin", "易心", when (mode) {
                "alias" -> "易心|小易"
                "collision" -> "易心|师父"
                else -> "易心"
            })
            val x = role("xushan", "许山", when (mode) {
                "alias" -> "许山|师尊|許山"
                "short_first" -> "许|许山"
                "collision" -> "许山|师父"
                "regex" -> "许[山峰]"
                else -> "许山"
            })
            return when (mode) {
                "yixin" -> listOf(y)
                "overlap" -> listOf(y, role("short", "山"), x)
                else -> listOf(y, x)
            }
        }

        fun plan(row: List<String>): TextPipelineResult = TextPipeline.build(
            row[6].replace("\\n", "\n"),
            BuiltInRoleSettings().withVoices("narrator", "dialogue"),
            roles(row[2]),
            emptyList(),
            true,
            unattributedPolicy = if (row[3] == "default") UnattributedPolicy.DEFAULT_VOICE else UnattributedPolicy.INHERIT,
        )
    }
}

