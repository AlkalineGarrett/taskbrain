package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.ui.currentnote.move.MoveTargetFinder
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelection
import org.alkaline.taskbrain.data.LinePrefixes.BULLET
import org.alkaline.taskbrain.data.LinePrefixes.CHECKBOX_CANCELLED
import org.alkaline.taskbrain.data.LinePrefixes.CHECKBOX_CHECKED
import org.alkaline.taskbrain.data.LinePrefixes.CHECKBOX_IMPLIED
import org.alkaline.taskbrain.data.LinePrefixes.CHECKBOX_UNCHECKED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecycleLogicTest {

    private fun u(s: String) = "$CHECKBOX_UNCHECKED$s"
    private fun c(s: String) = "$CHECKBOX_CHECKED$s"
    private fun x(s: String) = "$CHECKBOX_CANCELLED$s"
    private fun i(s: String) = "$CHECKBOX_IMPLIED$s"
    private fun b(s: String) = "$BULLET$s"

    // Post-flip, runtime text is tab-free and outline depth lives in
    // parentBranchId. Fixtures below are still written with tab prefixes for
    // readability; initFromTabbedText seeds a head branchId per line, derives each
    // line's positional parent from its tab depth, then strips the tabs from the
    // runtime text (leaving any checkbox/bullet prefix intact).
    private fun stateOf(vararg texts: String): EditorState {
        val state = EditorState()
        state.initFromTabbedText(texts.joinToString("\n"))
        return state
    }

    // ==================== lineRecycleState ====================

    @Test
    fun `lineRecycleState empty`() {
        assertEquals(MoveTargetFinder.RecycleState.EMPTY, MoveTargetFinder.lineRecycleState(""))
    }

    @Test
    fun `lineRecycleState unchecked`() {
        assertEquals(MoveTargetFinder.RecycleState.UNCHECKED, MoveTargetFinder.lineRecycleState(u("task")))
    }

    @Test
    fun `lineRecycleState checked`() {
        assertEquals(MoveTargetFinder.RecycleState.CHECKED, MoveTargetFinder.lineRecycleState(c("task")))
    }

    @Test
    fun `lineRecycleState cancelled is its own closed state`() {
        assertEquals(MoveTargetFinder.RecycleState.CANCELLED, MoveTargetFinder.lineRecycleState(x("task")))
    }

    @Test
    fun `lineRecycleState implied-complete is its own closed state`() {
        assertEquals(MoveTargetFinder.RecycleState.IMPLIED, MoveTargetFinder.lineRecycleState(i("task")))
    }

    @Test
    fun `lineRecycleState plain text`() {
        assertEquals(MoveTargetFinder.RecycleState.PLAIN, MoveTargetFinder.lineRecycleState("plain text"))
    }

    @Test
    fun `lineRecycleState tabbed unchecked`() {
        assertEquals(MoveTargetFinder.RecycleState.UNCHECKED, MoveTargetFinder.lineRecycleState("\t\t${u("nested")}"))
    }

    @Test
    fun `lineRecycleState bullet without checkbox is plain`() {
        assertEquals(MoveTargetFinder.RecycleState.PLAIN, MoveTargetFinder.lineRecycleState(b("item")))
    }

    @Test
    fun `lineRecycleState whitespace-only is plain not empty`() {
        assertEquals(MoveTargetFinder.RecycleState.PLAIN, MoveTargetFinder.lineRecycleState("   "))
    }

    // ==================== findRecycleTarget ====================

    @Test
    fun `findRecycleTarget returns null when no following sibling`() {
        val state = stateOf(u("only"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when next sibling is checked`() {
        val state = stateOf(u("a"), c("b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when the source line is cancelled`() {
        val state = stateOf(x("done"), u("a"), u("b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when next line is empty`() {
        val state = stateOf(u("a"), "", u("b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when next line is at different indent`() {
        // Post-flip, line 0 is the note root; 'a' is a genuine top-level line and
        // '\tchild' its indent-1 child. Source is line 1 ('a'), rangeLast=1 (child
        // NOT included). The next line (index 2) is the child at deeper indent —
        // different indent, so no leapfrog.
        val state = stateOf("Root", u("a"), "\t${u("child")}", u("b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 1..1))
    }

    @Test
    fun `findRecycleTarget leapfrogs all contiguous unchecked siblings to bottom of run`() {
        val state = stateOf(u("a"), u("b"), u("c"))
        assertEquals(3, MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget stops at first checked sibling`() {
        val state = stateOf(u("a"), u("b"), u("c"), c("d"))
        assertEquals(3, MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget leapfrogs sibling and its subtree as a unit`() {
        val state = stateOf(u("a"), u("b"), "\t${u("b-child")}", u("c"))
        assertEquals(4, MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget moves source plus its subtree`() {
        val state = stateOf(u("a"), "\t${u("a-child")}", u("b"), u("c"))
        // Source range 0..1 (a + child), leapfrog b and c.
        assertEquals(4, MoveTargetFinder.findRecycleTarget(state.lines, 0..1))
    }

    @Test
    fun `findRecycleTarget plain leapfrogs plain siblings to bottom of run`() {
        val state = stateOf("idea 1", "idea 2", "idea 3")
        assertEquals(3, MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget plain stops at unchecked sibling`() {
        val state = stateOf("plain a", u("checkbox b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when source is checked`() {
        val state = stateOf(c("a"), c("b"))
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    @Test
    fun `findRecycleTarget returns null when source is empty`() {
        val state = stateOf("", "")
        assertNull(MoveTargetFinder.findRecycleTarget(state.lines, 0..0))
    }

    // ==================== getRecyclePlan — no selection ====================

    @Test
    fun `getRecyclePlan no selection uses logical block`() {
        val state = stateOf("Root", u("a"), "\t${u("a-child")}", u("b"), u("c"))
        state.focusedLineIndex = 1
        // Focus on 'a' (line 1); block is [1,2] (a + its child). Leapfrog b,c. Target = 5.
        assertEquals(MoveTargetFinder.RecyclePlan(1..2, 5), state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan no selection returns null on checked focused line`() {
        val state = stateOf(c("a"), c("b"))
        state.focusedLineIndex = 0
        assertNull(state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan no selection returns null when nothing to leapfrog`() {
        val state = stateOf(u("a"))
        state.focusedLineIndex = 0
        assertNull(state.getRecyclePlan())
    }

    // ==================== getRecyclePlan — with selection ====================

    private fun selOverLines(state: EditorState, firstLine: Int, lastLine: Int): EditorSelection {
        var start = 0
        for (i in 0 until firstLine) start += state.lines[i].text.length + 1
        var end = start
        for (i in firstLine..lastLine) {
            end += state.lines[i].text.length + (if (i < lastLine) 1 else 0)
        }
        return EditorSelection(start, end)
    }

    @Test
    fun `getRecyclePlan multi-line unchecked selection leapfrogs further unchecked`() {
        val state = stateOf(u("a"), u("b"), u("c"), u("d"))
        val sel = selOverLines(state, 0, 1)
        state.setSelection(sel.start, sel.end)
        assertEquals(MoveTargetFinder.RecyclePlan(0..1, 4), state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan disabled when selection mixes states`() {
        val state = stateOf(u("a"), c("b"), u("c"))
        val sel = selOverLines(state, 0, 1)
        state.setSelection(sel.start, sel.end)
        assertNull(state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan disabled when selection has any checked top-level`() {
        val state = stateOf(c("a"), c("b"), u("c"))
        val sel = selOverLines(state, 0, 1)
        state.setSelection(sel.start, sel.end)
        assertNull(state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan disabled when selection would orphan children`() {
        val state = stateOf("Root", u("parent"), "\t${u("child")}", u("sibling"))
        // Select only 'parent' (line 1) — would orphan its indent-1 child.
        val sel = selOverLines(state, 1, 1)
        state.setSelection(sel.start, sel.end)
        assertNull(state.getRecyclePlan())
    }

    @Test
    fun `getRecyclePlan allows selection that includes complete subtrees`() {
        val state = stateOf(u("parent"), "\t${u("child")}", u("sibling"), u("after"))
        val sel = selOverLines(state, 0, 1)
        state.setSelection(sel.start, sel.end)
        assertEquals(MoveTargetFinder.RecyclePlan(0..1, 4), state.getRecyclePlan())
    }

    // ==================== EditorController.recycle ====================

    private fun controllerWith(vararg texts: String, focused: Int = 0): EditorController {
        val state = stateOf(*texts)
        state.focusedLineIndex = focused.coerceAtMost(state.lines.lastIndex)
        return EditorController(state)
    }

    @Test
    fun `recycle moves focused unchecked line to bottom of unchecked run`() {
        val ctrl = controllerWith(u("a"), u("b"), u("c"), c("d"))
        assertTrue(ctrl.recycle())
        assertEquals(listOf(u("b"), u("c"), u("a"), c("d")), ctrl.state.lines.map { it.text })
    }

    @Test
    fun `recycle returns false when disabled`() {
        val ctrl = controllerWith(u("only"))
        assertFalse(ctrl.recycle())
    }

    @Test
    fun `recycle returns false on checked source`() {
        val ctrl = controllerWith(c("a"), c("b"))
        assertFalse(ctrl.recycle())
    }

    @Test
    fun `recycle moves subtree together`() {
        // Focus 'a' (line 1); its block (a + child) leapfrogs b, c. Runtime text is
        // tab-free post-flip — the child follows via parentBranchId, not a tab.
        val ctrl = controllerWith("Root", u("a"), "\t${u("a-child")}", u("b"), u("c"), focused = 1)
        assertTrue(ctrl.recycle())
        assertEquals(
            listOf("Root", u("b"), u("c"), u("a"), u("a-child")),
            ctrl.state.lines.map { it.text }
        )
    }

    @Test
    fun `getRecycleState reflects enable disable`() {
        val enabled = controllerWith(u("a"), u("b"))
        assertTrue(enabled.getRecycleState().isEnabled)

        val checkedSource = controllerWith(c("a"), c("b"))
        assertFalse(checkedSource.getRecycleState().isEnabled)

        val lastSibling = controllerWith(u("a"), c("b"))
        assertFalse(lastSibling.getRecycleState().isEnabled)

        val solo = controllerWith(u("only"))
        assertFalse(solo.getRecycleState().isEnabled)
    }

    @Test
    fun `focus stays at the original line index, bringing up the next sibling`() {
        val ctrl = controllerWith(u("a"), u("b"), u("c"), u("d"))
        assertTrue(ctrl.recycle())
        // 'a' moved to bottom; cursor stays at index 0, now occupied by 'b'.
        assertEquals(listOf(u("b"), u("c"), u("d"), u("a")), ctrl.state.lines.map { it.text })
        assertEquals(0, ctrl.state.focusedLineIndex)
        // Still recyclable from this position — repeated taps defer in order.
        assertTrue(ctrl.getRecycleState().isEnabled)
    }

    @Test
    fun `each recycle is its own undo entry`() {
        val ctrl = controllerWith(u("a"), u("b"), u("c"), u("d"))
        // Recycle 'a' → [b, c, d, a]; focus stays at 0 (now 'b').
        assertTrue(ctrl.recycle())
        assertEquals(listOf(u("b"), u("c"), u("d"), u("a")), ctrl.state.lines.map { it.text })

        // Tap recycle again — 'b' leapfrogs → [c, d, a, b]; focus stays at 0 (now 'c').
        assertTrue(ctrl.recycle())
        assertEquals(listOf(u("c"), u("d"), u("a"), u("b")), ctrl.state.lines.map { it.text })

        assertNotNull(ctrl.undo())
        assertEquals(listOf(u("b"), u("c"), u("d"), u("a")), ctrl.state.lines.map { it.text })

        assertNotNull(ctrl.undo())
        assertEquals(listOf(u("a"), u("b"), u("c"), u("d")), ctrl.state.lines.map { it.text })
    }

    @Test
    fun `redo round-trip`() {
        val ctrl = controllerWith(u("a"), u("b"), u("c"))
        ctrl.recycle()
        ctrl.undo()
        assertEquals(listOf(u("a"), u("b"), u("c")), ctrl.state.lines.map { it.text })
        assertNotNull(ctrl.redo())
        assertEquals(listOf(u("b"), u("c"), u("a")), ctrl.state.lines.map { it.text })
    }
}
