package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage 5 (editor id-addressing refactor): the public op APIs take a line's
 * stable [LineState.effectiveId], not an array index. The headline property is
 * that an op issued against an id lands on THAT line even after a reorder has
 * shifted its index — the exact class of bug (op hits whatever is now at the
 * old index) the index→id conversion exists to kill.
 *
 * Cross-platform mirror: web/src/__tests__/editor/idBasedOpAfterReorder.test.ts.
 */
class IdBasedOpAfterReorderTest {

    @Test
    fun `updateLineContent after a move hits the moved line, not its old index`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        // Capture A's stable id while it sits at index 1.
        val aId = c.state.lines[1].effectiveId
        assertEquals("A", c.state.lines[1].text)

        // Move A down: order becomes Root, B, A — A is now at index 2.
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        assertTrue(c.moveDown())
        assertEquals(listOf("Root", "B", "A"), c.state.lines.map { it.text })

        // Op by A's id must reach A (now index 2), not the line at index 1 (B).
        c.updateLineContent(aId, "A-edited", "A-edited".length)
        assertEquals(listOf("Root", "B", "A-edited"), c.state.lines.map { it.text })
    }

    @Test
    fun `toggleCheckboxOnLine after a move toggles the moved line`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "☐ task" to listOf("t"),
            "other" to listOf("o"),
        )
        val taskId = c.state.lines[1].effectiveId

        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        assertTrue(c.moveDown())
        assertEquals(listOf("Root", "other", "☐ task"), c.state.lines.map { it.text })

        c.toggleCheckboxOnLine(taskId)
        assertEquals("☑ task", c.state.lines[2].text)
        assertEquals("other", c.state.lines[1].text)
    }

    @Test
    fun `op against a stale id no-ops rather than corrupting another line`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
        )
        assertNull(c.indexOf("no-such-id"))
        // No throw, no mutation of any existing line.
        c.updateLineContent("no-such-id", "poison", 6)
        assertEquals(listOf("Root", "A"), c.state.lines.map { it.text })
    }
}
