package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.hopperVisibleBranchIds
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Editor-authoritative hopper window (deferred fix (A) — the local-first
 * principle), with the correct advance timing: the window is FROZEN while the user
 * checks items and only ADVANCES at save (`CurrentNoteViewModel.saveAll` calls
 * [InlineEditSession.recomputeHopperVisibleIds] right after `sortCompletedToBottom`).
 * So checking a line keeps it visible in place (a spurious check is trivially undone
 * before save) and does NOT pop the next unchecked item in; on save the checked
 * items drop and the next rise, with no store round-trip.
 *
 * Mirror of web: InlineEditSessionHopper.test.ts.
 */
class InlineEditSessionHopperTest {

    /** Tasks with four unchecked direct children A,B,C,D (real backing ids). */
    private fun backing(): List<NoteLine> = listOf(
        NoteLine("Tasks", "n1", parentBranchId = null),
        NoteLine("☐ A", "a", parentBranchId = "n1"),
        NoteLine("☐ B", "b", parentBranchId = "n1"),
        NoteLine("☐ C", "c", parentBranchId = "n1"),
        NoteLine("☐ D", "d", parentBranchId = "n1"),
    )

    private fun hopperSession(lines: List<NoteLine>, n: Int): InlineEditSession {
        val editorState = EditorState()
        editorState.initFromNoteLines(lines, preserveCursor = false)
        val controller = EditorController(editorState)
        return InlineEditSession(
            noteId = "n1",
            savedBaseline = editorState.text,
            editorState = editorState,
            controller = controller,
        ).also { it.initHopper(hopperVisibleBranchIds(lines, n), lines) }
    }

    /** Simulate a save: sort completed to the bottom, then advance the window — the
     *  exact sequence in CurrentNoteViewModel.saveAll. */
    private fun save(session: InlineEditSession) {
        session.controller.sortCompletedToBottom()
        session.recomputeHopperVisibleIds()
    }

    @Test
    fun `seeds the visible window to the first N unchecked children`() {
        assertEquals(setOf("n1", "a", "b"), hopperSession(backing(), 2).hopperVisibleIds)
    }

    @Test
    fun `checking a visible item does not advance the window or pop the next item in`() {
        val session = hopperSession(backing(), 2)
        session.controller.toggleCheckboxOnLine("a")
        // Window frozen — A stays in it (still visible), D has NOT popped in.
        assertEquals(setOf("n1", "a", "b"), session.hopperVisibleIds)
    }

    @Test
    fun `save advances the window - checked item drops, next unchecked rises`() {
        val session = hopperSession(backing(), 2)
        session.controller.toggleCheckboxOnLine("a")
        save(session)
        assertEquals(setOf("n1", "b", "c"), session.hopperVisibleIds)
    }

    @Test
    fun `advances even when the checked item is the last one (no-op reorder edge)`() {
        val threeChildren = listOf(
            NoteLine("Tasks", "n1", parentBranchId = null),
            NoteLine("☐ A", "a", parentBranchId = "n1"),
            NoteLine("☐ B", "b", parentBranchId = "n1"),
            NoteLine("☐ C", "c", parentBranchId = "n1"),
        )
        val session = hopperSession(threeChildren, 3)
        assertEquals(setOf("n1", "a", "b", "c"), session.hopperVisibleIds)
        session.controller.toggleCheckboxOnLine("c")
        assertEquals(setOf("n1", "a", "b", "c"), session.hopperVisibleIds) // frozen
        save(session)
        assertEquals(setOf("n1", "a", "b"), session.hopperVisibleIds) // C dropped
    }

    @Test
    fun `multiple checks before a single save all drop together, next ones rise`() {
        val session = hopperSession(backing(), 2)
        session.controller.toggleCheckboxOnLine("a")
        session.controller.toggleCheckboxOnLine("b")
        assertEquals(setOf("n1", "a", "b"), session.hopperVisibleIds) // frozen
        save(session)
        assertEquals(setOf("n1", "c", "d"), session.hopperVisibleIds)
    }

    @Test
    fun `unchecking before save leaves the frozen window intact`() {
        val session = hopperSession(backing(), 2)
        session.controller.toggleCheckboxOnLine("a")
        session.controller.toggleCheckboxOnLine("a")
        assertEquals(setOf("n1", "a", "b"), session.hopperVisibleIds)
        save(session)
        assertEquals(setOf("n1", "a", "b"), session.hopperVisibleIds)
    }
}
