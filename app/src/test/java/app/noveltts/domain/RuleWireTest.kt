package app.noveltts.domain

import app.noveltts.rules.RuleWire
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RuleWireTest {
    @Test
    fun immutableRequestAndSubListViewsRoundTripIncludingAttribution() {
        val allRoles = listOf(
            RoleRule(id = "a", name = "Alice", pattern = "Alice", voiceIds = listOf("v", "standby").subList(0, 2), matchScope = RoleMatchScope.AUTO),
            RoleRule(id = "b", name = "Bob", pattern = "Bob", voiceIds = listOf("v2")),
        )
        val work = RuleWork("Alice said: “hello”.", roles = allRoles.subList(0, 1))
        fun roundTrip(value: Any): Any {
            val out = ByteArrayOutputStream()
            RuleWire.write(out, value)
            return RuleWire.read(ByteArrayInputStream(out.toByteArray()))
        }
        assertEquals(work, roundTrip(work))
        val preferred = work.copy(preferredRoleIds = listOf("a", "b").subList(0, 1))
        assertEquals(preferred, roundTrip(preferred))
        val result = RuleRuntime.local(work)
        assertEquals(result, roundTrip(result))
        val validation = work.copy(validation = "replacements", replacements = listOf(
            ReplacementRule(name = "valid", find = "a", replaceWith = "b", importSourceName = "A.yaml", importSourceId = "a"),
            ReplacementRule(name = "invalid", find = "[", replaceWith = "b", isRegex = true),
        ))
        assertEquals(validation, roundTrip(validation))
        val validationReply = RuleRuntime.local(validation)
        assertEquals(2, validationReply.validations.size)
        assertEquals(null, validationReply.validations.first())
        assertEquals(validationReply, roundTrip(validationReply))
    }

    @Test
    fun unexpectedClassesAreRejected() {
        val output = ByteArrayOutputStream()
        ObjectOutputStream(output).use { it.writeObject(File("private")) }
        assertThrows(IllegalArgumentException::class.java) { RuleWire.read(ByteArrayInputStream(output.toByteArray())) }
    }

    @Test
    fun bookPreferenceIsAppliedAfterWorkerRoundTripAndRemoteErrorsPropagate() {
        val local = RoleRule(id = "book:b:c", name = "易心", pattern = "易心", voiceIds = listOf("local"), matchScope = RoleMatchScope.AUTO)
        val global = local.copy(id = "global", voiceIds = listOf("global"))
        try {
            RuleRuntime.remote = { work, _ ->
                val output = ByteArrayOutputStream()
                RuleWire.write(output, work)
                val received = RuleWire.read(ByteArrayInputStream(output.toByteArray())) as RuleWork
                RuleRuntime.local(received)
            }
            val result = TextPipeline.build(
                "易心说：“你好。”",
                BuiltInRoleSettings().withVoices("narrator", "dialogue"),
                listOf(global, local),
                emptyList(),
                true,
                preferredRoleIds = listOf(local.id),
            )
            assertEquals("local", result.segments.single { it.isDialogue }.voiceId)

            RuleRuntime.remote = { _, _ -> RuleReply(error = "timeout") }
            assertThrows(PipelineLimitException::class.java) {
                TextPipeline.build("hello", BuiltInRoleSettings(), emptyList(), emptyList(), false)
            }
        } finally {
            RuleRuntime.remote = null
        }
    }
}
