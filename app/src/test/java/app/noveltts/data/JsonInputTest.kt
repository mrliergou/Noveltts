package app.noveltts.data

import app.noveltts.data.voicepack.PackInput
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsonInputTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun nested(depth: Int) = "[".repeat(depth) + "0" + "]".repeat(depth)

    @Test fun acceptsOneLeadingBomWithoutRelaxingNesting() {
        assertEquals(1, JsonInput.parseObject("\uFEFF{\"key\":1}").getInt("key"))
        assertThrows(IllegalArgumentException::class.java) { JsonInput.parseObject("\uFEFF\uFEFF{}") }
        assertThrows(IllegalArgumentException::class.java) { JsonInput.parseObject("\uFEFF{\"key\":" + nested(40) + "}") }
    }

    @Test fun acceptsStandardJsonAndBracketsInsideEscapedStrings() {
        val text = """{"text":"brackets [{]} and \"quote\" and \\ path","array":[true,false,null,-1.2e+3],"unicode":"\u4f60\u597d"}"""
        val root = JsonInput.parseObject(text, 2)
        assertEquals(4, root.getJSONArray("array").length())
        assertEquals("\u4f60\u597d", root.getString("unicode"))
    }

    @Test fun acceptsOnlyTheFourJsonWhitespaceCharactersOutsideStrings() {
        JsonInput.parseObject(" \t\r\n{\"key\":1}\r\n")
        for (char in listOf('\u0000', '\u000b', '\u001c', '\u0085', '\u00a0', '\u2003', '\ufeff')) {
            assertThrows("Accepted whitespace U+${char.code.toString(16)}", IllegalArgumentException::class.java) {
                JsonInput.checkDepth("{\"value\":true${char}\"hidden\":${nested(20)}}")
            }
        }
    }

    @Test fun exactDepthLimitIsAcceptedAndNextContainerIsRejected() {
        JsonInput.checkDepth(nested(JsonInput.MAX_DEPTH))
        assertThrows(IllegalArgumentException::class.java) { JsonInput.checkDepth(nested(JsonInput.MAX_DEPTH + 1)) }
    }

    @Test(timeout = 2000) fun hugeNestingFailsWithoutEnteringTheRecursiveParser() {
        assertThrows(IllegalArgumentException::class.java) { JsonInput.parseObject("{\"unused\":" + nested(100_000) + "}") }
    }

    @Test fun lenientStringsCommentsAndSeparatorsCannotHideContainers() {
        for (padding in listOf("'\"'", "/* \" */ 0", "// \"\n0", "# \"\n0", "true\"x\"", "unquoted", "\\\"x", "0;0", "0=0")) {
            val text = "{\"padding\":$padding,\"unused\":${nested(32)}}"
            assertThrows("Accepted lenient input: $padding", IllegalArgumentException::class.java) {
                JsonInput.checkDepth(text)
            }
        }
    }

    @Test fun mismatchedAndUnterminatedContainersFailClosed() {
        for (text in listOf("{]", "[}", "[]]", "{", "[", "{\"key\":\"unfinished", "{\"key\":\"raw\nnewline\"}")) {
            assertThrows("Accepted malformed input: $text", IllegalArgumentException::class.java) { JsonInput.checkDepth(text) }
        }
    }

    @Test fun legacyManifestJsonUsesTheSamePreflight() {
        val file = temporary.newFile().apply { writeText("{\"unused\":" + nested(32) + "}") }
        assertThrows(IllegalArgumentException::class.java) { PackInput.readJson(file) }
    }

    @Test fun normalLegacyManifestJsonStillLoads() {
        val file = temporary.newFile().apply { writeText("""{"id":"pack","voices":[]}""") }
        assertEquals("pack", PackInput.readJson(file).getString("id"))
    }
}
