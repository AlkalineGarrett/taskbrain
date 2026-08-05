package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3 torture tests for **identity-PRESERVING** ops. Each test:
 *   1. Snapshots branchIds before.
 *   2. Runs the op.
 *   3. Asserts every real id is preserved exactly (no removed, no added,
 *      no new sentinels).
 *
 * Identity-preserving ops are listed in `docs/line-id-stability-catalog.md`
 * Category A. If any op here ever allocates a sentinel or drops a real id,
 * this suite fails loud — which is exactly what Phase 4 (id-as-reference)
 * needs to rely on.
 *
 * Mirrors `web/src/__tests__/editor/IdStabilityPreserving.test.ts`.
 */
class IdStabilityPreservingTest {

    // ==================== text edit ====================

    @Test
    fun `text edit preserves head id when content is changed in place`() {
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "child A" to listOf("child_a_id"),
            "child B" to listOf("child_b_id"),
        )
        val before = snapshotIds(c.state)
        c.updateLineContent(c.state.lines[1].effectiveId, "child A — edited", "child A — edited".length)
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "text edit")
        assertEquals(listOf("child_a_id"), c.state.lines[1].branchIds)
    }

    @Test
    fun `text edit preserves head id when content is cleared to empty string`() {
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "a real line" to listOf("line_id"),
        )
        val before = snapshotIds(c.state)
        c.updateLineContent(c.state.lines[1].effectiveId, "", 0)
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "text edit to empty")
        assertEquals(listOf("line_id"), c.state.lines[1].branchIds)
    }

    // ==================== indent / unindent ====================

    @Test
    fun `indent preserves head id`() {
        // 'child' indents under its previous sibling 'sib' (decision #1: a first
        // child has no sibling to nest under, so indent would be a no-op).
        // Post-flip: indent moves depth into parentBranchId, not tabs in text.
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "sib" to listOf("sib_id"),
            "child" to listOf("child_id"),
        )
        c.state.focusedLineIndex = 2
        c.state.lines[2].updateFull("child", "child".length)
        val before = snapshotIds(c.state)
        c.indent()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "indent")
        assertEquals("child", c.state.lines[2].text)
        assertEquals(1, c.state.getIndentLevel(2))
        assertEquals(listOf("child_id"), c.state.lines[2].branchIds)
    }

    @Test
    fun `unindent preserves head id`() {
        // 'child' starts nested under top-level 'top' (depth expressed structurally
        // via parentBranchId, not tabs). Unindent drops it to top-level.
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "top" to listOf("top_id"),
            "child" to listOf("child_id"),
        )
        c.state.lines[1].parentBranchId = "parent_id"
        c.state.lines[2].parentBranchId = "top_id"
        c.state.focusedLineIndex = 2
        assertEquals(1, c.state.getIndentLevel(2))
        val before = snapshotIds(c.state)
        c.unindent()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "unindent")
        assertEquals("child", c.state.lines[2].text)
        assertEquals(0, c.state.getIndentLevel(2))
        assertEquals(listOf("child_id"), c.state.lines[2].branchIds)
    }

    @Test
    fun `repeated indent does not perturb branchIds`() {
        val c = controllerWith(
            "p" to listOf("p_id"),
            "c" to listOf("c_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("c", 1)
        val before = snapshotIds(c.state)
        c.indent()
        c.indent()
        c.indent()
        c.unindent()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "indent×3 then unindent")
    }

    // ==================== move up / move down ====================

    @Test
    fun `move up swaps the head ids of the moved and target indices`() {
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "first" to listOf("first_id"),
            "second" to listOf("second_id"),
        )
        c.state.focusedLineIndex = 2
        c.state.lines[2].updateFull("second", 0)
        val before = snapshotIds(c.state)
        val moved = c.moveUp()
        val after = snapshotIds(c.state)
        assertTrue(moved)
        expectStrictlyPreserved(before, after, "move up")
        expectHeadIdMoved(
            before, after,
            listOf(HeadMove(1, 2), HeadMove(2, 1)),
            "move up",
        )
    }

    @Test
    fun `move down swaps the head ids of the moved and target indices`() {
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "first" to listOf("first_id"),
            "second" to listOf("second_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("first", 0)
        val before = snapshotIds(c.state)
        val moved = c.moveDown()
        val after = snapshotIds(c.state)
        assertTrue(moved)
        expectStrictlyPreserved(before, after, "move down")
        expectHeadIdMoved(
            before, after,
            listOf(HeadMove(1, 2), HeadMove(2, 1)),
            "move down",
        )
    }

    @Test
    fun `move up at top is a no-op (no id mutation either way)`() {
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "first" to listOf("first_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("first", 0)
        val before = snapshotIds(c.state)
        c.moveUp()
        val after = snapshotIds(c.state)
        // First-line move-up is blocked because line 0 is the root; either way,
        // the id set must be preserved.
        expectStrictlyPreserved(before, after, "move up (top blocked)")
    }

    // ==================== toggle bullet / checkbox ====================

    @Test
    fun `toggleBullet preserves head id`() {
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "task" to listOf("task_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("task", 0)
        val before = snapshotIds(c.state)
        c.toggleBullet()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "toggle bullet")
        assertEquals(listOf("task_id"), c.state.lines[1].branchIds)
    }

    @Test
    fun `toggleCheckbox preserves head id`() {
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "task" to listOf("task_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("task", 0)
        val before = snapshotIds(c.state)
        c.toggleCheckbox()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "toggle checkbox")
        assertEquals(listOf("task_id"), c.state.lines[1].branchIds)
    }

    // ==================== recycle (Phase 1 op) ====================

    @Test
    fun `recycle preserves the head id of the moved line and its target`() {
        // Unchecked-only group of 3 siblings under a parent; cursor on the
        // first sibling. Recycle moves it past the next two same-state
        // same-indent siblings to the end of the run.
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "first" to listOf("first_id"),
            "second" to listOf("second_id"),
            "third" to listOf("third_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("first", 0)
        val before = snapshotIds(c.state)
        val moved = c.recycle()
        val after = snapshotIds(c.state)
        // recycle may return false if the recycle plan doesn't apply; either
        // way the id set must be preserved.
        expectStrictlyPreserved(before, after, "recycle")
        if (moved) {
            assertEquals("first_id", after.head[3])
            assertEquals("second_id", after.head[1])
            assertEquals("third_id", after.head[2])
        }
    }

    // ==================== sort completed to bottom ====================

    @Test
    fun `sortCompletedToBottom preserves head ids in lockstep with the text permutation`() {
        // Mix: incomplete a, completed b, incomplete c. After sort:
        // incomplete a, incomplete c, completed b.
        val c = controllerWith(
            "parent" to listOf("p_id"),
            "a" to listOf("a_id"),
            "☑ b" to listOf("b_id"),
            "c" to listOf("c_id"),
        )
        val before = snapshotIds(c.state)
        val moved = c.sortCompletedToBottom()
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "sort completed to bottom")
        // Regardless of return value, every original real id must still appear.
        assertEquals(before.realIds, after.realIds)
        // If the permutation moved anything, b_id should be the last real head.
        if (moved) {
            assertEquals("b_id", after.head.last())
        }
    }
}
