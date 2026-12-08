package app.noveltts.ui.rules

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class RolePatternFieldTest {
    @Test fun barIsInsertedAtTheCursorAndRunsAsAnAlternative() {
        val field = TextFieldValue("家老学堂家老", TextRange(2)).insertRoleSymbol("|")
        assertEquals("家老|学堂家老", field.text)
        assertEquals(TextRange(3), field.selection)
        assertTrue(Regex(field.text).matches("学堂家老"))
    }

    @Test fun pairsWrapTheSelectionAndPlaceTheCursorInsideAnEmptyPair() {
        val field = TextFieldValue("前家老后", TextRange(3, 1)).insertRoleSymbol("()")
        assertEquals("前(家老)后", field.text)
        assertEquals(TextRange(2, 4), field.selection)
        for (pair in listOf("[]", "{}")) {
            val empty = TextFieldValue("甲乙", TextRange(1)).insertRoleSymbol(pair)
            assertEquals("甲${pair}乙", empty.text)
            assertEquals(TextRange(2), empty.selection)
        }
    }

    @Test fun singleTokenReplacesSelectedTextAndCommitsImeComposition() {
        val field = TextFieldValue("前一后", TextRange(1, 2), TextRange(1, 2)).insertRoleSymbol("\\")
        assertEquals("前\\后", field.text)
        assertEquals(TextRange(2), field.selection)
        assertNull(field.composition)
    }
}
