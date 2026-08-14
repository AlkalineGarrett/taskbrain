package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A whole-line (gutter) selection deletes the selected lines entirely — no empty
 * line is left behind — even when the selection reaches the last line of the note.
 * The only exception is selecting the whole note, which must retain one empty line.
 *
 * Exercises the real gutter path: [EditorState.selectLineRange] (what the gutter
 * drag calls) followed by [EditorState.deleteSelectionInternal] (the core of cut /
 * delete). Cross-platform mirror: web/src/__tests__/editor/gutterSelectionCut.test.ts.
 */
class GutterSelectionCutTest {

    private fun stateOf(text: String): EditorState =
        EditorState().apply { initFromText(text) }

    @Test
    fun `gutter-cut a middle line leaves no empty line`() {
        val state = stateOf("l0\nl1\nl2")
        state.selectLineRange(1..1)
        state.deleteSelectionInternal()
        assertEquals("l0\nl2", state.text)
        assertEquals(2, state.lines.size)
    }

    @Test
    fun `gutter-cut the last line leaves no empty line`() {
        val state = stateOf("l0\nl1\nl2")
        state.selectLineRange(2..2)
        state.deleteSelectionInternal()
        assertEquals("l0\nl1", state.text)
        assertEquals(2, state.lines.size)
    }

    @Test
    fun `gutter-cut multiple lines ending at the last line leaves no empty line`() {
        val state = stateOf("l0\nl1\nl2\nl3")
        state.selectLineRange(1..3)
        state.deleteSelectionInternal()
        assertEquals("l0", state.text)
        assertEquals(1, state.lines.size)
    }

    @Test
    fun `gutter-cut the first line leaves no empty line`() {
        val state = stateOf("l0\nl1\nl2")
        state.selectLineRange(0..0)
        state.deleteSelectionInternal()
        assertEquals("l1\nl2", state.text)
        assertEquals(2, state.lines.size)
    }

    @Test
    fun `gutter-cut every line retains one empty line`() {
        val state = stateOf("l0\nl1\nl2")
        state.selectLineRange(0..2)
        state.deleteSelectionInternal()
        assertEquals("", state.text)
        assertEquals(1, state.lines.size)
    }
}
