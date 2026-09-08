package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun `propagates checked to same-level siblings while the anchor child gets implied-complete via cascade`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "\t☐ A1", "☐ B")
        selectLines(state, 1, 3)
        controller.toggleCheckboxOnLine(id(state, 1))
        // Sibling B → ☑ (same-level propagation); A1 → ▣ (parent-clear cascade), NOT ☑.
        assertEquals(listOf("Tasks", "☑ A", "▣ A1", "☑ B"), texts(state))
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
    fun `cancels same-level task lines in the selection - children are implied-completed not cancelled`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B", "\t☐ B1", "☐ C")
        selectLines(state, 1, 4)
        controller.cancelTasks(id(state, 1))
        // A/B/C are cancelled (⊘); B's child B1 is implied-complete (▣), not cancelled — cancel
        // closes B, so it cascades to B1 the same way checking would.
        assertEquals(listOf("Tasks", "⊘ A", "⊘ B", "▣ B1", "⊘ C"), texts(state))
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

    @Test
    fun `cancelling a parent implies-completes its descendants like checking`() {
        val (controller, state) = controllerWith("Tasks", "☐ Parent", "\t☐ Child", "\t\t☐ Grandchild", "\t☑ Done")
        controller.cancelTasks(id(state, 1))
        // Parent → ⊘; still-☐ governed descendants → ▣; the ☑ Done child (subtree) untouched.
        assertEquals(listOf("Tasks", "⊘ Parent", "▣ Child", "▣ Grandchild", "☑ Done"), texts(state))
    }

    @Test
    fun `uncancelling a parent reverts its implied descendants`() {
        val (controller, state) = controllerWith("Tasks", "⊘ Parent", "\t▣ Child", "\t\t▣ Grandchild")
        controller.uncancelLine(id(state, 1))
        assertEquals(listOf("Tasks", "☐ Parent", "☐ Child", "☐ Grandchild"), texts(state))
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

    // ==================== parent-clear cascade (Phase 6 ▣) ====================
    // Checking a parent implies-completes its still-☐ descendants (▣); already-closed
    // (☑/⊘) and non-task descendants are untouched. Fires only on check (☐→☑), and
    // only for parents that have descendants. See docs/unified-schedule.md.

    @Test
    fun `checking a parent flips its still-unchecked descendants to implied-complete`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child1", "\t☐ Child2")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "▣ Child1", "▣ Child2"), texts(state))
    }

    @Test
    fun `parent-clear cascade reaches grandchildren`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child", "\t\t☐ Grandchild")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "▣ Child", "▣ Grandchild"), texts(state))
    }

    @Test
    fun `parent-clear cascade leaves already-closed children as they are`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☑ Done", "\t⊘ Cancelled", "\t☐ Open")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "☑ Done", "⊘ Cancelled", "▣ Open"), texts(state))
    }

    @Test
    fun `parent-clear cascade skips non-task descendants`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\tplain note", "\t☐ Open")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "plain note", "▣ Open"), texts(state))
    }

    @Test
    fun `unchecking a parent reverts its implied-complete descendants to unchecked`() {
        val (controller, state) = controllerWith("Root", "☑ Parent", "\t▣ Done-by-implication", "\t☑ Done", "\t⊘ Cancelled")
        controller.toggleCheckboxOnLine(id(state, 1))
        // ▣ reverts to ☐; explicit ☑ and ⊘ are left alone.
        assertEquals(listOf("Root", "☐ Parent", "☐ Done-by-implication", "☑ Done", "⊘ Cancelled"), texts(state))
    }

    @Test
    fun `check then uncheck of a parent round-trips its descendants`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child1", "\t\t☐ Grandchild", "\t☐ Child2")
        controller.toggleCheckboxOnLine(id(state, 1)) // check → children imply-complete
        assertEquals(listOf("Root", "☑ Parent", "▣ Child1", "▣ Grandchild", "▣ Child2"), texts(state))
        controller.toggleCheckboxOnLine(id(state, 1)) // uncheck → back to the start
        assertEquals(listOf("Root", "☐ Parent", "☐ Child1", "☐ Grandchild", "☐ Child2"), texts(state))
    }

    @Test
    fun `reactivating a cancelled or implied parent reverts its implied descendants`() {
        val (c1, s1) = controllerWith("Root", "⊘ Parent", "\t▣ Child")
        c1.toggleCheckboxOnLine(id(s1, 1)) // ⊘ → ☐ opens the parent → revert
        assertEquals(listOf("Root", "☐ Parent", "☐ Child"), texts(s1))

        val (c2, s2) = controllerWith("Root", "▣ Parent", "\t▣ Child")
        c2.toggleCheckboxOnLine(id(s2, 1)) // ▣ → ☐ opens the parent → revert
        assertEquals(listOf("Root", "☐ Parent", "☐ Child"), texts(s2))
    }

    @Test
    fun `bulk-unchecking a selection reverts each same-level parent's implied descendants`() {
        val (controller, state) = controllerWith("Root", "☑ A", "\t▣ A1", "☑ B", "\t▣ B1")
        selectLines(state, 1, 4)
        controller.toggleCheckboxOnLine(id(state, 1)) // A and B propagate to ☐; each reverts its child
        assertEquals(listOf("Root", "☐ A", "☐ A1", "☐ B", "☐ B1"), texts(state))
    }

    @Test
    fun `cascade does not descend into a checked child's subtree (check and uncheck)`() {
        // Check: a ☐ grandchild under an explicitly-☑ child is NOT implied-completed.
        val (c1, s1) = controllerWith("Root", "☐ Parent", "\t☑ Child", "\t\t☐ Grandchild")
        c1.toggleCheckboxOnLine(id(s1, 1))
        assertEquals(listOf("Root", "☑ Parent", "☑ Child", "☐ Grandchild"), texts(s1))

        // Uncheck: a ▣ grandchild under a still-☑ child is NOT reverted (the child still implies it).
        val (c2, s2) = controllerWith("Root", "☑ Parent", "\t☑ Child", "\t\t▣ Grandchild")
        c2.toggleCheckboxOnLine(id(s2, 1))
        assertEquals(listOf("Root", "☐ Parent", "☑ Child", "▣ Grandchild"), texts(s2))
    }

    @Test
    fun `cascade does not descend into a cancelled child's subtree`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t⊘ Child", "\t\t☐ Grandchild")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "⊘ Child", "☐ Grandchild"), texts(state))
    }

    @Test
    fun `bulk-checking a selection cascades each same-level parent to its own descendants`() {
        val (controller, state) = controllerWith("Root", "☐ A", "\t☐ A1", "☐ B", "\t☐ B1")
        selectLines(state, 1, 4)
        controller.toggleCheckboxOnLine(id(state, 1))
        // A and B both propagate to ☑; each cascades to its own child.
        assertEquals(listOf("Root", "☑ A", "▣ A1", "☑ B", "▣ B1"), texts(state))
    }

    @Test
    fun `checking a childless task does not affect siblings`() {
        val (controller, state) = controllerWith("Root", "☐ A", "☐ B")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ A", "☐ B"), texts(state))
    }

    @Test
    fun `command-bar checkbox toggle cascades to descendants like a gutter tap`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child", "\t\t☐ Grandchild")
        state.focusedLineIndex = 1
        state.clearSelection()
        controller.toggleCheckbox() // ☐ Parent → ☑ via the command bar
        assertEquals(listOf("Root", "☑ Parent", "▣ Child", "▣ Grandchild"), texts(state))
    }

    @Test
    fun `command-bar removing a checked parent's checkbox reverts its implied descendants`() {
        val (controller, state) = controllerWith("Root", "☑ Parent", "\t▣ Child")
        state.focusedLineIndex = 1
        state.clearSelection()
        controller.toggleCheckbox() // ☑ → (checkbox removed) opens the parent → revert
        assertEquals(listOf("Root", "Parent", "☐ Child"), texts(state))
    }

    @Test
    fun `cascaded descendants are marked recently-closed so they fade`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child1", "\t☐ Child2")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(setOf(1, 2, 3), controller.recentlyCheckedIndices)
    }

    @Test
    fun `undo reverts the parent check and the cascade together`() {
        val (controller, state) = controllerWith("Root", "☐ Parent", "\t☐ Child")
        controller.toggleCheckboxOnLine(id(state, 1))
        assertEquals(listOf("Root", "☑ Parent", "▣ Child"), texts(state))
        controller.undo()
        assertEquals(listOf("Root", "☐ Parent", "☐ Child"), texts(state))
    }

    // ============ scroll preservation: gutter ops must not grab focus ============
    // A gutter checkbox / cancel / uncancel tap is a content mutation, NOT an edit
    // intent — the user tapped the prefix, not the text, and the text cursor is
    // usually on some other (earlier) line. Bumping focusVersion fires the
    // focus-grab LaunchedEffect, whose focusable() bring-into-view scrolls the
    // viewport to that stale focused line. On a multi-screen note that yanks the
    // view "to the beginning" / to wherever the cursor last was. These ops must
    // use requestSilentUpdate (stateVersion only), like move-line.

    @Test
    fun `toggling a checkbox on a non-focused line does not bump focusVersion`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B", "☐ C")
        state.focusedLineIndex = 0 // cursor up top; box tapped lower down
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.toggleCheckboxOnLine(id(state, 3))
        assertEquals("focusVersion must not change (would force a scroll)", focusBefore, state.focusVersion)
        assertTrue("stateVersion must bump so the glyph recomposes", state.stateVersion > stateBefore)
    }

    @Test
    fun `cancelTasks does not bump focusVersion`() {
        val (controller, state) = controllerWith("Tasks", "☐ A", "☐ B")
        state.focusedLineIndex = 0
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.cancelTasks(id(state, 2))
        assertEquals("focusVersion must not change (would force a scroll)", focusBefore, state.focusVersion)
        assertTrue("stateVersion must bump so the glyph recomposes", state.stateVersion > stateBefore)
    }

    @Test
    fun `uncancelLine does not bump focusVersion`() {
        val (controller, state) = controllerWith("Tasks", "⊘ A")
        state.focusedLineIndex = 0
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.uncancelLine(id(state, 1))
        assertEquals("focusVersion must not change (would force a scroll)", focusBefore, state.focusVersion)
        assertTrue("stateVersion must bump so the glyph recomposes", state.stateVersion > stateBefore)
    }

    // Command-bar prefix/structural ops are the same class: a prefix or depth
    // change is not a caret move, so they must not bump focusVersion either
    // (would scroll the viewport to an off-screen caret). See the audit in
    // EditorState (togglePrefixOnSelectedLines / indentInternal / unindentInternal).

    @Test
    fun `command-bar checkbox toggle does not bump focusVersion`() {
        val (controller, state) = controllerWith("Tasks", "A", "B")
        state.focusedLineIndex = 1
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.toggleCheckbox()
        assertEquals(focusBefore, state.focusVersion)
        assertTrue(state.stateVersion > stateBefore)
    }

    @Test
    fun `command-bar bullet toggle does not bump focusVersion`() {
        val (controller, state) = controllerWith("Tasks", "A", "B")
        state.focusedLineIndex = 1
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.toggleBullet()
        assertEquals(focusBefore, state.focusVersion)
        assertTrue(state.stateVersion > stateBefore)
    }

    @Test
    fun `indent does not bump focusVersion`() {
        // Index 2 (B) has a preceding sibling A to indent under (first-child indent
        // is a deliberate no-op, so a 2-line setup wouldn't exercise the path).
        val (controller, state) = controllerWith("Root", "A", "B")
        state.focusedLineIndex = 2
        state.clearSelection()
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.indent()
        assertEquals(focusBefore, state.focusVersion)
        assertTrue(state.stateVersion > stateBefore)
    }

    @Test
    fun `unindent does not bump focusVersion`() {
        val (controller, state) = controllerWith("Root", "A", "\tB")
        state.focusedLineIndex = 2
        state.clearSelection()
        val focusBefore = state.focusVersion
        val stateBefore = state.stateVersion
        controller.unindent()
        assertEquals(focusBefore, state.focusVersion)
        assertTrue(state.stateVersion > stateBefore)
    }
}
