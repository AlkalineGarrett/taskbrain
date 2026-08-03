package org.alkaline.taskbrain.ui.currentnote.undo

import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.controllerWith
import org.alkaline.taskbrain.ui.currentnote.initFromText
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Stage 6 (undo id-ification): undo snapshots and the editing-line grouping key
 * reference lines by [LineState.effectiveId] instead of array index. The snapshot
 * restores its whole array verbatim, so the id path agrees with the old index for
 * lines that carry an id; the positional field remains only as the fallback for a
 * tempId-only line whose id doesn't survive the rebuild.
 */
class UndoFocusIdTest {

    @Test
    fun `undo restores focus to the line bearing the captured focused id`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("A"),
            "B" to listOf("B"),
        )
        c.undoManager.setBaseline(c.state)
        // Focus B and edit it — that captures an undo boundary with B's id.
        c.setCursor(c.state.lines[2].effectiveId, 1)
        c.updateLineContent(c.state.lines[2].effectiveId, "B-edited", 8)
        // Move focus elsewhere, then undo.
        c.setCursor(c.state.lines[0].effectiveId, 0)
        c.undo()
        // Focus returns to the line whose effectiveId is "B" (the captured id).
        val focused = c.state.lines[c.state.focusedLineIndex]
        assertEquals("B", focused.effectiveId)
        assertEquals("B", focused.text)
    }

    @Test
    fun `tempId-only focused line falls back to the clamped snapshot position on undo`() {
        // Line 1 has no branchId → its effectiveId is a tempId, which will NOT
        // survive the rebuild in restoreFromSnapshot (fresh tempId minted). The
        // positional fallback must still land focus on the right row.
        val state = EditorState()
        state.initFromText("first\nsecond\nthird")
        val c = EditorController(state)
        c.undoManager.setBaseline(state)
        val tempFocusId = state.lines[1].effectiveId
        // effectiveId of a branchId-less line is its tempId.
        assertEquals(state.lines[1].tempId, tempFocusId)

        c.setCursor(tempFocusId, 0)
        c.updateLineContent(tempFocusId, "second-edited", 13)
        c.setCursor(state.lines[0].effectiveId, 0)
        c.undo()

        // The captured tempId can't resolve after rebuild, so the clamped index
        // (1) is used — focus lands back on the middle row.
        assertEquals(1, c.state.focusedLineIndex)
        assertEquals("second", c.state.lines[1].text)
    }

    @Test
    fun `editing-line grouping key is id-based and survives a reorder of lines`() {
        val state = EditorState()
        state.initFromNoteLines(
            listOf("A" to listOf("A"), "B" to listOf("B")),
            preserveCursor = false,
        )
        val um = UndoManager()
        state.focusedLineIndex = 0
        um.beginEditingLine(state, state.focusedLineId) // pending captured for id "A"
        state.lines[0].updateFull("A2", 2)              // edit A

        // Reorder A to the end WITHOUT a fresh capture: [B, A2]. Focus still A.
        val a = state.lines.removeAt(0)
        state.lines.add(a)
        state.focusedLineIndex = 1
        assertEquals("A", state.focusedLineId)

        // Same logical line (id "A") — must not open a new undo group, so the
        // original pre-edit pending ([A, B]) is what commits and undo restores.
        um.beginEditingLine(state, state.focusedLineId)
        um.commitPendingUndoState(state)
        val snap = um.undo(state)
        assertEquals(listOf("A", "B"), snap!!.lineContents)
    }
}
