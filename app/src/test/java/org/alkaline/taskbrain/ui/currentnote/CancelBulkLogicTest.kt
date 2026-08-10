package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirror of web: CancelBulkLogic.test.ts. */
class CancelBulkLogicTest {

    private fun controllerWith(vararg lines: String): Pair<EditorController, EditorState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText(lines.joinToString("\n"))
        state.focusedLineIndex = 0
        return controller to state
    }

    private fun selectLines(state: EditorState, startIdx: Int, endIdx: Int) {
        val start = state.getLineStartOffset(startIdx)
        val end = state.getLineStartOffset(endIdx) + state.lines[endIdx].text.length
        state.setSelection(start, end)
    }

    private fun id(state: EditorState, i: Int) = state.lines[i].effectiveId

    private fun texts(state: EditorState) = state.lines.map { it.text }

    // ==================== check propagation (#3/#5) ====================

    @Test
    fun `checking a box sets same-level task lines in the selection to checked`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B", "☐ C")
        selectLines(state, 1, 3)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "☑ B", "☑ C"), texts(state))
    }

    @Test
    fun `sets to the anchor final state - unchecking propagates unchecked`() {
        val (controller, state) = controllerWith("Tasks", "☑ A", "☑ B")
        selectLines(state, 1, 2)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☐ A", "☐ B"), texts(state))
    }

    @Test
    fun `overrides a cancelled sibling when bulk-checking (D2)`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "⊘ B")
        selectLines(state, 1, 2)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "☑ B"), texts(state))
    }

    @Test
    fun `affects only the anchor level - not children or other levels`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "\t☐ A1", "☐ B")
        selectLines(state, 1, 3)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "☐ A1", "☑ B"), texts(state))
    }

    @Test
    fun `skips non-task lines inside the selection`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "plain", "☐ B")
        selectLines(state, 1, 3)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "plain", "☑ B"), texts(state))
    }

    @Test
    fun `does not propagate without a multi-line selection`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "☐ B"), texts(state))
    }

    @Test
    fun `does not propagate when the tapped box is outside the selection (D4)`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B", "☐ C")
        selectLines(state, 2, 3)
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Tasks", "☑ A", "☐ B", "☐ C"), texts(state))
    }

    // ==================== cancelTasks (#2/#4) ====================

    @Test
    fun `cancels same-level task lines in the selection, not children`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B", "\t☐ B1", "☐ C")
        selectLines(state, 1, 4)
        controller.cancelTasks(id(state, 1))
        assertEquals(listOf("Tasks", "⊘ A", "⊘ B", "☐ B1", "⊘ C"), texts(state))
    }

    @Test
    fun `cancels checked and unchecked siblings alike`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☑ B")
        selectLines(state, 1, 2)
        controller.cancelTasks(id(state, 1))
        assertEquals(listOf("Tasks", "⊘ A", "⊘ B"), texts(state))
    }

    @Test
    fun `cancels just the anchor line when there is no multi-line selection`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B")
        controller.cancelTasks(id(state, 1))
        assertEquals(listOf("Tasks", "⊘ A", "☐ B"), texts(state))
    }

    @Test
    fun `cancelTasks is a no-op when the anchor is not a task line`() {
        val (controller, state) = controllerWith("Tasks", "plain", "☐ B")
        controller.cancelTasks(id(state, 1))
        assertEquals(listOf("Tasks", "plain", "☐ B"), texts(state))
    }

    @Test
    fun `cancelled lines are marked recently-closed so they fade before hiding`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B")
        selectLines(state, 1, 2)
        controller.cancelTasks(id(state, 1))
        assertEquals(setOf(1, 2), controller.recentlyCheckedIndices)
    }

    // ============ continuation: cancelled never births a cancelled line ============

    @Test
    fun `splitting at end of a cancelled line unchecks the new line`() {
        val (controller, state) = controllerWith("Root", "⊘ abandoned")
        state.lines[1].updateFull("⊘ abandoned", "⊘ abandoned".length)
        controller.splitLine(id(state, 1))
        assertEquals(listOf("Root", "⊘ abandoned", "☐ "), texts(state))
    }

    @Test
    fun `splitting a cancelled line at start of content unchecks the emptied current line`() {
        val (controller, state) = controllerWith("Root", "⊘ all content")
        state.lines[1].updateFull("⊘ all content", 2) // cursor right after the "⊘ " prefix
        controller.splitLine(id(state, 1))
        assertEquals(listOf("Root", "☐ ", "⊘ all content"), texts(state))
    }

    // ==================== uncancelLine ====================

    @Test
    fun `uncancelLine reactivates a cancelled line to unchecked`() {
        val (controller, state) = controllerWith("Tasks", "⊘ A")
        controller.uncancelLine(id(state, 1))
        assertEquals("☐ A", state.lines[1].text)
    }

    @Test
    fun `uncancelLine is a no-op on a non-task line`() {
        val (controller, state) = controllerWith("Tasks", "plain")
        controller.uncancelLine(id(state, 1))
        assertEquals("plain", state.lines[1].text)
    }
}
