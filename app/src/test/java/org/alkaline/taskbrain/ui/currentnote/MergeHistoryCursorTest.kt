package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Merge history (`branchIdContentLengths`) is identity data: which id owns which part of a merged
 * line. A cursor move must not erase it, or the next split hands the absorbed line a fresh id and
 * its doc (and per-line history) is lost. Parity: web mergeHistoryCursor.test.ts.
 */
class MergeHistoryCursorTest {
    private fun merged(): Triple<EditorController, EditorState, LineState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText("Title\nA\nB")
        state.lines[2].updateFull("B", 0)
        state.focusedLineIndex = 2
        controller.deleteBackward(state.lines[2].effectiveId)
        return Triple(controller, state, state.lines[1])
    }

    @Test fun `keeps the absorbed id when the line is split again after the cursor moved`() {
        val (controller, state, line) = merged()
        val (first, second) = line.branchIds
        controller.setCursor(line.effectiveId, 0)
        controller.setCursor(line.effectiveId, 1)
        controller.splitLine(line.effectiveId)
        assertEquals(listOf("A" to first, "B" to second), state.lines.drop(1).map { it.text to it.branchIds.first() })
    }

    @Test fun `drops merge history once the text actually changes`() {
        val (_, _, line) = merged()
        line.updateFull("AxB", 2)
        assertEquals(emptyList<Int>(), line.branchIdContentLengths)
    }

    // Parity: web "moving lines keeps each line object".
    @Test fun `moving a line moves the object itself, with its merge history`() {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText("Title\nA\nB\nC")
        val c = state.lines[3]
        c.branchIds = listOf(c.branchIds.first(), "mx")
        c.branchIdContentLengths = listOf(1, 0)
        c.moveCursor(1)
        state.focusedLineIndex = 3
        org.junit.Assert.assertTrue(controller.moveUp())
        assertEquals(listOf("Title", "A", "C", "B"), state.lines.map { it.text })
        org.junit.Assert.assertSame(c, state.lines[2])
        assertEquals(listOf(1, 0), c.branchIdContentLengths)
        // (No cursor assertion: Android selects the moved range after a move, by design.)
    }
}
