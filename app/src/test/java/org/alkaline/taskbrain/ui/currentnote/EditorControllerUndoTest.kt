package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Controller-level undo/redo coverage, driven from a freshly-LOADED editor — the
 * layer the isolated UndoManager tests never exercise. Those tests manually call
 * `beginEditingLine` to arm the pending snapshot, so they can't catch a real
 * mutation path that FORGETS to arm/mark undo. Every recent undo regression
 * (first-edit-after-load lost, canUndo not lighting up after split/indent, typing
 * after paste dropped) lived exactly here.
 *
 * `loaded()` replicates the production load path (CurrentNoteScreen: setBaseline
 * then beginEditingLine) so `canUndo` starts false with a pending armed.
 */
class EditorControllerUndoTest {

    private fun loaded(vararg lines: String): Pair<EditorState, EditorController> {
        val state = EditorState()
        state.initFromNoteLines(lines.mapIndexed { i, t -> t to listOf("id$i") }, preserveCursor = false)
        val controller = EditorController(state)
        controller.undoManager.setBaseline(state)
        controller.undoManager.beginEditingLine(state, state.focusedLineId)
        return state to controller
    }

    private fun typeAtEnd(state: EditorState, controller: EditorController, ch: String) {
        val line = state.lines[state.focusedLineIndex]
        val end = line.content.length
        controller.replaceRange(line.tempId, end..(end - 1), ch) // empty range = insert
    }

    @Test
    fun `canUndo is false immediately after load`() {
        val (_, controller) = loaded("hello")
        assertFalse(controller.undoManager.canUndo)
    }

    @Test
    fun `first content edit after load lights up canUndo`() {
        val (state, controller) = loaded("hello")
        typeAtEnd(state, controller, "!")
        assertTrue("the first edit after load must be undoable", controller.undoManager.canUndo)
    }

    @Test
    fun `split (newline) lights up canUndo before any further typing`() {
        val (state, controller) = loaded("hello world")
        val line = state.lines[0]
        controller.replaceRange(line.tempId, 5..4, "\n") // split at position 5
        assertTrue("a split must light up canUndo immediately", controller.undoManager.canUndo)
    }

    @Test
    fun `indent lights up canUndo immediately`() {
        // root, A, B — B (index 2) can indent under its preceding sibling A.
        val (state, controller) = loaded("root", "A", "B")
        state.selectLineRange(2..2)
        controller.indent()
        assertTrue("B should have indented", state.lines[2].text.startsWith("\t"))
        assertTrue("an indent must light up canUndo immediately", controller.undoManager.canUndo)
    }

    @Test
    fun `unindent lights up canUndo immediately`() {
        val (state, controller) = loaded("root", "A", "\tB")
        state.selectLineRange(2..2)
        controller.unindent()
        assertFalse("B should have unindented", state.lines[2].text.startsWith("\t"))
        assertTrue("an unindent must light up canUndo immediately", controller.undoManager.canUndo)
    }

    @Test
    fun `typing right after a paste is captured as its own undo step`() {
        val (state, controller) = loaded("hello")
        controller.paste("X")
        assertTrue("paste itself is undoable", controller.undoManager.canUndo)
        val afterPaste = state.lines.joinToString("\n") { it.text }
        typeAtEnd(state, controller, "Y")
        // Undo must peel off the post-paste typing FIRST (its own step), restoring
        // the just-pasted state — not jump straight past it (which would drop the
        // typed "Y" from history entirely, the bug this guards).
        controller.undo()
        assertEquals(afterPaste, state.lines.joinToString("\n") { it.text })
    }
}
