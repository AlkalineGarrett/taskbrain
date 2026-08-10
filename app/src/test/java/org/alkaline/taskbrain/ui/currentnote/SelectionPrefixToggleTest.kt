package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A whole-line (gutter) selection must survive a command-bar prefix toggle: the
 * selection start must stay at the beginning of the first selected line (not
 * slide onto the prior line), and the selection must still cover exactly the
 * originally selected lines. Mirror of web CommandBarPrefixToggle.test.ts.
 */
class SelectionPrefixToggleTest {

    private fun controllerWith(text: String): Pair<EditorController, EditorState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromText(text)
        return controller to state
    }

    private fun selectWholeLines(state: EditorState, startIdx: Int, endIdx: Int) {
        val start = state.getLineStartOffset(startIdx)
        val end = state.getLineStartOffset(endIdx) + state.lines[endIdx].text.length
        state.setSelection(start, end)
        state.focusedLineIndex = startIdx
    }

    @Test
    fun `removing checkboxes keeps the selection on the same lines`() {
        val (controller, state) = controllerWith("Title\n☑ a\n☑ b")
        selectWholeLines(state, 1, 2)
        controller.toggleCheckbox() // checked -> none
        assertEquals(listOf("Title", "a", "b"), state.lines.map { it.text })
        assertEquals(state.getLineStartOffset(1), state.selection.start)
        assertEquals(state.getLineStartOffset(2) + state.lines[2].text.length, state.selection.end)
        assertEquals(1..2, state.getSelectedLineRange())
    }

    @Test
    fun `adding checkboxes grows the selection to include the new prefixes`() {
        val (controller, state) = controllerWith("Title\na\nb")
        selectWholeLines(state, 1, 2)
        controller.toggleCheckbox() // none -> unchecked
        assertEquals(listOf("Title", "☐ a", "☐ b"), state.lines.map { it.text })
        assertEquals(state.getLineStartOffset(1), state.selection.start)
        assertEquals(state.getLineStartOffset(2) + state.lines[2].text.length, state.selection.end)
        assertEquals(1..2, state.getSelectedLineRange())
    }
}
