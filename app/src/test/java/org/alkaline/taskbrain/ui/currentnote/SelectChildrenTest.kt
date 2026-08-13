package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Select children" — grows the selection to be subtree-complete (line + all
 * descendants), one-shot / grow-down, including hidden (completed) descendants.
 * Mirror of web: SelectChildren.test.ts.
 */
class SelectChildrenTest {

    private fun controllerWith(vararg lines: String): Pair<EditorController, EditorState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText(lines.joinToString("\n"))
        state.focusedLineIndex = 0
        return controller to state
    }

    /** Select the full lines [startIdx..endIdx] (gutter-style). */
    private fun selectLines(state: EditorState, startIdx: Int, endIdx: Int) {
        val start = state.getLineStartOffset(startIdx)
        val end = state.getLineStartOffset(endIdx) + state.lines[endIdx].text.length
        state.setSelection(start, end)
    }

    @Test
    fun `grows a parent selection to its whole subtree`() {
        val (c, s) = controllerWith("Root", "A", "\tA1", "\tA2", "\t\tA2a", "B")
        selectLines(s, 1, 1) // "A"
        assertTrue(c.canSelectChildren())
        c.selectChildren()
        assertEquals(1..4, s.getSelectedLineRange()) // A, A1, A2, A2a
    }

    @Test
    fun `is a no-op on a leaf line`() {
        val (c, s) = controllerWith("Root", "A", "B")
        selectLines(s, 1, 1)
        assertFalse(c.canSelectChildren())
        c.selectChildren()
        assertEquals(1..1, s.getSelectedLineRange())
    }

    @Test
    fun `extends a multi-line selection to the last line's descendants (grow-down)`() {
        val (c, s) = controllerWith("Root", "A", "B", "\tB1", "\tB2", "C")
        selectLines(s, 1, 2) // A, B — B's children B1/B2 sit after the selection
        assertTrue(c.canSelectChildren())
        c.selectChildren()
        assertEquals(1..4, s.getSelectedLineRange()) // A, B, B1, B2
    }

    @Test
    fun `is a no-op when already subtree-complete`() {
        val (c, s) = controllerWith("Root", "A", "\tA1", "B")
        selectLines(s, 1, 2) // A, A1 — already the whole A subtree
        assertFalse(c.canSelectChildren())
        c.selectChildren()
        assertEquals(1..2, s.getSelectedLineRange())
    }

    @Test
    fun `includes completed (hidden) descendants`() {
        // A checked child is structurally a descendant; getLogicalBlock ignores
        // visibility, so it's pulled in regardless of show-completed.
        val (c, s) = controllerWith("Root", "A", "\t☑ A1", "\tA2", "B")
        selectLines(s, 1, 1)
        c.selectChildren()
        assertEquals(1..3, s.getSelectedLineRange()) // A, ☑A1, A2
    }
}
