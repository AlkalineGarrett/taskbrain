package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Mirror of web `insertEmptyLine.test.ts`. */
class InsertEmptyLineTest {
    /** root ─ a ─ child, b */
    private fun controller() = controllerWithTabs(
        "Title" to listOf("root"),
        "a" to listOf("a"),
        "\tchild" to listOf("child"),
        "b" to listOf("b"),
    )

    private fun EditorController.shape() = state.lines.map { Triple(it.text, it.branchIds.first(), it.parentBranchId) }

    @Test
    fun `index 0 empties the root in place and moves its text to a new top-level line 1`() {
        val c = controller()
        c.insertEmptyLine(0, 0)
        val moved = c.state.lines[1].branchIds.first()
        assertNotEquals("root", moved)
        assertEquals(
            listOf(
                Triple("", "root", null),
                Triple("Title", moved, "root"),
                Triple("a", "a", "root"),
                Triple("child", "child", "a"),
                Triple("b", "b", "root"),
            ),
            c.shape(),
        )
        assertEquals(0, c.state.focusedLineIndex)
    }

    @Test
    fun `inserts at the given depth without reparenting neighbors`() {
        val c = controller()
        c.insertEmptyLine(3, 1)
        val id = c.state.lines[3].branchIds.first()
        assertEquals(
            listOf(
                Triple("Title", "root", null),
                Triple("a", "a", "root"),
                Triple("child", "child", "a"),
                Triple("", id, "a"),
                Triple("b", "b", "root"),
            ),
            c.shape(),
        )
        assertEquals(3, c.state.focusedLineIndex)
    }

    @Test
    fun `appends at the end of the note`() {
        val c = controller()
        c.insertEmptyLine(4, 0)
        assertEquals(Triple("", c.state.lines[4].branchIds.first(), "root"), c.shape().last())
        assertEquals(4, c.state.focusedLineIndex)
    }

    @Test
    fun `is one undo step`() {
        val c = controller()
        val before = c.shape()
        c.insertEmptyLine(0, 0)
        c.undo()
        assertEquals(before, c.shape())
    }
}
