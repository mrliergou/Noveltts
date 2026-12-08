package app.noveltts.ui.rules

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleDragControllerTest {
    @Test fun sourceLeavingCompositionDoesNotCancelTheDrop() {
        var droppedId: String? = null
        var droppedTarget: RuleDropTarget? = null
        val controller = RuleDragController { id, group, index -> droppedId = id; droppedTarget = RuleDropTarget(group, index) }
        controller.registerRow("role:source", "group", 0, Rect(0f, 0f, 100f, 80f), true)
        assertTrue(controller.startAt(Offset(25f, 40f)))
        controller.unregisterRow("role:source")
        controller.registerRow("role:later", "group", 12, Rect(0f, 180f, 100f, 280f), true)
        controller.drag(Offset(0f, 195f))
        assertEquals("role:source", controller.draggingKey)
        controller.end()
        assertEquals("source", droppedId)
        assertEquals(RuleDropTarget("group", 13), droppedTarget)
        assertNull(controller.draggingKey)
    }

    @Test fun removedHeadersCannotKeepAStaleGroupDestination() {
        var target: RuleDropTarget? = null
        val controller = RuleDragController { _, group, index -> target = RuleDropTarget(group, index) }
        controller.registerRow("role:source", "first", 0, Rect(0f, 0f, 100f, 80f), true)
        controller.startAt(Offset(25f, 40f))
        controller.registerHeader("removed", Rect(0f, 180f, 100f, 280f))
        controller.drag(Offset(0f, 195f))
        controller.unregisterHeader("removed")
        controller.registerRow("role:last", "last", 0, Rect(0f, 100f, 100f, 300f), true)
        controller.end()
        assertEquals(RuleDropTarget("last", 1), target)
    }

    @Test fun filteredRowsCannotStartADrag() {
        val controller = RuleDragController { _, _, _ -> error("Filtered row was dragged") }
        controller.registerRow("role:source", "group", 0, Rect(0f, 0f, 100f, 80f), false)
        assertFalse(controller.canDragAt(Offset(25f, 40f)))
        assertFalse(controller.startAt(Offset(25f, 40f)))
        assertNull(controller.draggingKey)
    }
}
