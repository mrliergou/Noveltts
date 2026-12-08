package app.noveltts.ui.books

import app.noveltts.domain.BookCharacter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BookEditorValidationTest {
    @Test fun rejectsEmptyLongAndControlCharacterNames() {
        assertNotNull(bookNameError("   ", false))
        assertNotNull(bookNameError("x".repeat(81), false))
        assertNotNull(bookNameError("x".repeat(61), true))
        assertNotNull(bookNameError("a\tb", true))
        assertNull(bookNameError("  Reader  ", true))
    }

    @Test fun normalizesAliasesLikeRepositoryWithoutCountingDuplicates() {
        val aliases = (1..30).joinToString("\n") { " second " } + "\n first \n\n"
        assertEquals(listOf("second"), bookAliases(aliases, "first"))
        assertNull(bookCharacterErrors("first", aliases, "a", emptyList()).second)
    }

    @Test fun detectsNameCollisionWithAnotherPersonsAlias() {
        val other = BookCharacter(id = "other", name = "Alice", aliases = listOf("Captain"))
        assertNotNull(bookCharacterErrors(" Captain ", "", "new", listOf(other)).first)
    }

    @Test fun detectsAliasCollisionWithoutRejectingOwnExistingAliases() {
        val self = BookCharacter(id = "self", name = "Alice", aliases = listOf("Captain"))
        val other = BookCharacter(id = "other", name = "Bob")
        assertNull(bookCharacterErrors("Alice", "Captain", "self", listOf(self, other)).second)
        assertNotNull(bookCharacterErrors("Alice", "Bob", "self", listOf(self, other)).second)
    }

    @Test fun rejectsTooManyOrMalformedAliases() {
        assertNotNull(bookCharacterErrors("Alice", (1..17).joinToString("\n") { "alias$it" }, "a", emptyList()).second)
        assertNotNull(bookCharacterErrors("Alice", "x".repeat(61), "a", emptyList()).second)
        assertNotNull(bookCharacterErrors("Alice", "alias\tvalue", "a", emptyList()).second)
        assertNull(bookCharacterErrors("Alice", (1..16).joinToString("\n") { "alias$it" }, "a", emptyList()).second)
    }
}
