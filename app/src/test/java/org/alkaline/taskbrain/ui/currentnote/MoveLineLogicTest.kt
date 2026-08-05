package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.ui.currentnote.move.MoveTargetFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveLineLogicTest {

    // ==================== getIndentLevel ====================

    @Test
    fun `getIndentLevel returns 0 for plain text`() {
        val state = EditorState()
        state.initFromText("hello")
        assertEquals(0, state.getIndentLevel(0))
    }

    @Test
    fun `getIndentLevel returns 0 for empty line`() {
        val state = EditorState()
        state.initFromText("line1\n\nline3")
        assertEquals(0, state.getIndentLevel(1))
    }

    @Test
    fun `getIndentLevel returns count of leading tabs`() {
        // Post-flip a single line is always depth 0; outline depth comes from the
        // parentBranchId chain, and line 0 is the note root. Use a contiguous
        // fixture: root(0) -> one is top-level(0) -> hello is one level deeper(1).
        val state = EditorState()
        state.initFromTabbedText("root\n\tone\n\t\thello")
        assertEquals(1, state.getIndentLevel(2))
    }

    @Test
    fun `getIndentLevel returns 1 for single tab`() {
        // Structural depth: root(0) -> item is a top-level child of root(0) ->
        // deeper is one level below item(1).
        val state = EditorState()
        state.initFromTabbedText("root\n\titem\n\t\tdeeper")
        assertEquals(1, state.getIndentLevel(2))
    }

    @Test
    fun `getIndentLevel handles tabs with bullet`() {
        // Nesting depth is structural, independent of the bullet prefix in the
        // text. 'hello' is one level below the top-level bullet line -> level 1.
        val state = EditorState()
        state.initFromTabbedText("root\n\t• bullet\n\t\t• hello")
        assertEquals(1, state.getIndentLevel(2))
    }

    @Test
    fun `getIndentLevel returns 0 for invalid index`() {
        val state = EditorState()
        state.initFromText("line")
        assertEquals(0, state.getIndentLevel(5))
    }

    // ==================== getLogicalBlock ====================

    @Test
    fun `getLogicalBlock returns single line when no children`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        assertEquals(0..0, state.getLogicalBlock(0))
        assertEquals(1..1, state.getLogicalBlock(1))
        assertEquals(2..2, state.getLogicalBlock(2))
    }

    // Post-flip, line 0 is the note root and its tab-1 lines are top-level
    // (depth 0). To express a "parent whose block includes deeper children" the
    // parent itself must be top-level (a tab-1 child of the root) and the children
    // one tab deeper. Each fixture below therefore carries an explicit Root.

    @Test
    fun `getLogicalBlock includes deeper indented children`() {
        val state = EditorState()
        state.initFromTabbedText("Root\n\tparent\n\t\tchild1\n\t\tchild2\n\tsibling")
        assertEquals(1..3, state.getLogicalBlock(1))
    }

    @Test
    fun `getLogicalBlock includes nested children`() {
        val state = EditorState()
        state.initFromTabbedText("Root\n\ta\n\t\tb\n\t\t\tc\n\t\td\n\te")
        assertEquals(1..4, state.getLogicalBlock(1))
    }

    @Test
    fun `getLogicalBlock stops at same indent`() {
        val state = EditorState()
        state.initFromTabbedText("Root\n\ta\n\t\tb\n\tc\n\t\td")
        assertEquals(1..2, state.getLogicalBlock(1))
    }

    @Test
    fun `getLogicalBlock handles empty lines as indent 0`() {
        // Empty lines are indent 0 (they never become parents), so they break the block.
        val state = EditorState()
        state.initFromTabbedText("Root\n\ta\n\t\tb\n\n\t\td")
        assertEquals(1..2, state.getLogicalBlock(1))
    }

    // ==================== getSelectedLineRange ====================

    @Test
    fun `getSelectedLineRange returns focused line when no selection`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.focusedLineIndex = 1
        assertEquals(1..1, state.getSelectedLineRange())
    }

    @Test
    fun `getSelectedLineRange returns selected lines`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3\nline4")
        state.setSelection(6, 17) // line2 and line3
        assertEquals(1..2, state.getSelectedLineRange())
    }

    @Test
    fun `getSelectedLineRange handles single line selection`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.setSelection(6, 11) // just line2
        assertEquals(1..1, state.getSelectedLineRange())
    }

    // ==================== findMoveUpTarget ====================

    @Test
    fun `findMoveUpTarget returns null at first line`() {
        val state = EditorState()
        state.initFromText("line1\nline2")
        assertNull(state.findMoveUpTarget(0..0))
    }

    @Test
    fun `findMoveUpTarget returns previous line for simple case`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        assertEquals(1, state.findMoveUpTarget(2..2))
    }

    @Test
    fun `findMoveUpTarget hops over sibling block`() {
        // Root, sibling1 (top-level) + child1, then item (top-level) + child.
        // Moving "item" + child (lines 3-4) up should hop sibling1's block [1,2]
        // and land at index 1.
        val state = EditorState()
        state.initFromTabbedText("Root\nsibling1\n\tchild1\nitem\n\tchild")
        assertEquals(1, state.findMoveUpTarget(3..4))
    }

    @Test
    fun `findMoveUpTarget hops over single deeper line`() {
        // Root, parent (top-level) + child, then item (top-level). Moving "item"
        // (line 3) up should hop over parent's block [1,2] and land at index 1.
        val state = EditorState()
        state.initFromTabbedText("Root\nparent\n\tchild\nitem")
        assertEquals(1, state.findMoveUpTarget(3..3))
    }

    @Test
    fun `findMoveUpTarget hops over entire previous group with children`() {
        // Root, then three top-level groups, each with three children.
        val state = EditorState()
        state.initFromTabbedText(
            "Root\ngroup1\n\tchild1\n\tchild2\n\tchild3\n" +
                "group2\n\tchild4\n\tchild5\n\tchild6\n" +
                "group3\n\tchild7\n\tchild8\n\tchild9",
        )
        // Moving group3 (lines 9-12) up should land at position 5 (before group2).
        assertEquals(5, state.findMoveUpTarget(9..12))
    }

    // ==================== findMoveDownTarget ====================

    @Test
    fun `findMoveDownTarget returns null at last line`() {
        val state = EditorState()
        state.initFromText("line1\nline2")
        assertNull(state.findMoveDownTarget(1..1))
    }

    @Test
    fun `findMoveDownTarget returns position after next line for simple case`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        // Moving line1 down should go to position 2 (after line2)
        assertEquals(2, state.findMoveDownTarget(0..0))
    }

    @Test
    fun `findMoveDownTarget hops over sibling block`() {
        // Root, item (top-level), sibling (top-level) + child, after (top-level).
        // Moving "item" (line 1) down should hop sibling's block [2,3] and land
        // at index 4 (right after the block).
        val state = EditorState()
        state.initFromTabbedText("Root\nitem\nsibling\n\tchild\nafter")
        assertEquals(4, state.findMoveDownTarget(1..1))
    }

    @Test
    fun `findMoveDownTarget hops over single deeper line`() {
        // Root, item (top-level) + child, sibling (top-level). "item" (line 1)
        // down expands its own block [1,2]; target lands after the block.
        val state = EditorState()
        state.initFromTabbedText("Root\nitem\n\tchild\nsibling")
        assertEquals(3, state.findMoveDownTarget(1..1))
    }

    // ==================== getMoveTarget ====================

    @Test
    fun `getMoveTarget with selection uses selection range`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3\nline4")
        state.setSelection(6, 17) // lines 1-2
        // Move up should go to position 0
        assertEquals(0, state.getMoveTarget(moveUp = true))
    }

    @Test
    fun `getMoveTarget without selection uses logical block`() {
        val state = EditorState()
        state.initFromTabbedText("Root\na\n\tb\nc")
        state.focusedLineIndex = 1
        // Block of 'a' is [1,2] (a + child b); move-down target should be after 'c'.
        assertEquals(4, state.getMoveTarget(moveUp = false))
    }

    @Test
    fun `getMoveTarget moves one line when first selected is not shallowest`() {
        val state = EditorState()
        state.initFromText("parent\n\tchild1\n\tchild2\nsibling")
        // Select "\tchild1\n\tchild2" (lines 1-2) - both at same indent
        state.setSelection(7, 22) // approximate selection
        // First line IS the shallowest (both at indent 1), so normal hopping
        val target = state.getMoveTarget(moveUp = false)
        assertEquals(4, target) // After sibling
    }

    @Test
    fun `getMoveTarget with different indent selection moves one line at a time`() {
        val state = EditorState()
        state.initFromText("line1\n\tchild\nline2\nline3")
        // Select child + line2 (lines 1-2 with indent 1 and 0)
        // Line 1 has indent 1, line 2 has indent 0 - first is deeper than shallowest
        state.setSelection(6, 18)
        // First line (indent 1) is NOT the shallowest (0), so move one at a time
        assertEquals(0, state.getMoveTarget(moveUp = true)) // Just one line up
    }

    // ==================== wouldOrphanChildren ====================

    @Test
    fun `wouldOrphanChildren returns false without selection`() {
        val state = EditorState()
        state.initFromText("parent\n\tchild")
        state.focusedLineIndex = 0
        assertFalse(state.wouldOrphanChildren())
    }

    @Test
    fun `wouldOrphanChildren returns false when selection includes all children`() {
        val state = EditorState()
        state.initFromText("parent\n\tchild1\n\tchild2\nsibling")
        // Select entire logical block
        state.setSelection(0, 22) // parent + children
        assertFalse(state.wouldOrphanChildren())
    }

    @Test
    fun `wouldOrphanChildren returns true when selection excludes children`() {
        val state = EditorState()
        state.initFromTabbedText("Root\nparent\n\tchild1\n\tchild2")
        // Runtime text: "Root\nparent\nchild1\nchild2". Select only 'parent'
        // (line 1, offsets 5..11), leaving its children — they would be orphaned.
        state.setSelection(5, 11)
        assertTrue(state.wouldOrphanChildren())
    }

    @Test
    fun `wouldOrphanChildren returns true when first line is not shallowest`() {
        val state = EditorState()
        state.initFromText("parent\n\tchild1\n\tchild2\nsibling")
        // Select child1 and child2 (lines 1-2) - first line (indent 1) is not shallowest
        state.setSelection(7, 22)
        // Both at indent 1, so first IS shallowest within selection - should be false
        assertFalse(state.wouldOrphanChildren())
    }

    @Test
    fun `wouldOrphanChildren returns true when selection spans different indent levels with deeper first`() {
        val state = EditorState()
        state.initFromTabbedText("Root\nline0\n\tchild\nline2")
        // Runtime text: "Root\nline0\nchild\nline2". Select child (line 2, indent 1)
        // + line2 (line 3, indent 0): offsets 11..22. First selected (indent 1) is
        // deeper than the shallowest (indent 0) - should warn.
        state.setSelection(11, 22)
        assertTrue(state.wouldOrphanChildren())
    }

    // ==================== moveLinesInternal ====================

    @Test
    fun `moveLinesInternal moves single line up`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.focusedLineIndex = 2
        val newRange = state.moveLinesInternal(2..2, 1)
        assertEquals(1..1, newRange)
        assertEquals("line1\nline3\nline2", state.text)
    }

    @Test
    fun `moveLinesInternal moves single line down`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.focusedLineIndex = 0
        val newRange = state.moveLinesInternal(0..0, 2)
        assertEquals(1..1, newRange)
        assertEquals("line2\nline1\nline3", state.text)
    }

    @Test
    fun `moveLinesInternal moves block up`() {
        val state = EditorState()
        state.initFromText("first\nparent\n\tchild\nlast")
        state.focusedLineIndex = 1
        val newRange = state.moveLinesInternal(1..2, 0)
        assertEquals(0..1, newRange)
        assertEquals("parent\n\tchild\nfirst\nlast", state.text)
    }

    @Test
    fun `moveLinesInternal moves block down`() {
        val state = EditorState()
        state.initFromText("parent\n\tchild\nmiddle\nlast")
        state.focusedLineIndex = 0
        val newRange = state.moveLinesInternal(0..1, 3)
        assertEquals(1..2, newRange)
        assertEquals("middle\nparent\n\tchild\nlast", state.text)
    }

    @Test
    fun `moveLinesInternal returns null for invalid source range`() {
        val state = EditorState()
        state.initFromText("line1\nline2")
        assertNull(state.moveLinesInternal(-1..0, 1))
        assertNull(state.moveLinesInternal(0..5, 1))
    }

    @Test
    fun `moveLinesInternal returns null for target within source`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        assertNull(state.moveLinesInternal(0..1, 1))
    }

    @Test
    fun `moveLinesInternal adjusts focused line index`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.focusedLineIndex = 2
        state.moveLinesInternal(2..2, 0)
        assertEquals(0, state.focusedLineIndex)
    }

    @Test
    fun `moveLinesInternal updates selection when moving selected lines`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.setSelection(6, 11) // line2
        state.moveLinesInternal(1..1, 0)
        // Selection should follow the moved line
        assertTrue(state.hasSelection)
    }

    // ==================== Empty line handling ====================

    @Test
    fun `empty lines are treated as indent 0`() {
        // Root, indented (top-level child of root, level 0) + a deeper line, then
        // an empty line and a plain line — both top-level (level 0). The empty
        // line never becomes a parent, so its depth is 0.
        val state = EditorState()
        state.initFromTabbedText("Root\n\tindented\n\t\tdeeper\n\nplain")
        assertEquals(0, state.getIndentLevel(1)) // indented: top-level
        assertEquals(1, state.getIndentLevel(2)) // deeper: one level below
        assertEquals(0, state.getIndentLevel(3)) // empty line
        assertEquals(0, state.getIndentLevel(4)) // plain line
    }

    @Test
    fun `move over empty line hops one at a time`() {
        val state = EditorState()
        state.initFromText("line1\n\nline3")
        state.focusedLineIndex = 2
        val target = state.findMoveUpTarget(2..2)
        assertEquals(1, target) // Empty line is its own group
    }

    // ==================== Hidden indices (showCompleted=false) ====================

    // Post-flip, runtime text is tab-free and outline depth lives in
    // parentBranchId. Fixtures here are still written with tab prefixes for
    // readability; seedStructure translates those tabs into structural pointers
    // (seeding a head branchId per line, deriving each line's positional parent
    // from its tab depth) and then strips the leading tabs from the runtime text.
    private fun lines(vararg texts: String): List<LineState> {
        val seeded = texts.mapIndexed { i, t -> LineState(t, t.length, listOf("seed$i")) }
        val parents = deriveParentsFromDepths(seeded, seeded.map { tabDepth(it.text) })
        seeded.forEachIndexed { i, l ->
            l.parentBranchId = parents[i]
            l.updateFull(l.text.trimStart('\t'), 0)
        }
        return seeded
    }

    @Test
    fun `findMoveUpTarget skips hidden lines`() {
        val l = lines("a", "☑ done", "b")
        val hidden = setOf(1)
        assertEquals(0, MoveTargetFinder.findMoveUpTarget(l, 2..2, hidden))
    }

    @Test
    fun `findMoveUpTarget returns null when target is hidden`() {
        val l = lines("☑ done", "active")
        val hidden = setOf(0)
        assertNull(MoveTargetFinder.findMoveUpTarget(l, 1..1, hidden))
    }

    @Test
    fun `findMoveUpTarget skips hidden block including children`() {
        val l = lines("a", "☑ parent", "\tchild", "b")
        val hidden = setOf(1, 2)
        assertEquals(0, MoveTargetFinder.findMoveUpTarget(l, 3..3, hidden))
    }

    @Test
    fun `findMoveDownTarget skips hidden lines`() {
        val l = lines("a", "☑ done", "b")
        val hidden = setOf(1)
        assertEquals(3, MoveTargetFinder.findMoveDownTarget(l, 0..0, hidden))
    }

    @Test
    fun `findMoveDownTarget returns null when all below are hidden`() {
        val l = lines("active", "☑ done1", "☑ done2")
        val hidden = setOf(1, 2)
        assertNull(MoveTargetFinder.findMoveDownTarget(l, 0..0, hidden))
    }

    @Test
    fun `findMoveDownTarget skips hidden block and finds target`() {
        val l = lines("a", "☑ parent", "\tchild", "b")
        val hidden = setOf(1, 2)
        assertEquals(4, MoveTargetFinder.findMoveDownTarget(l, 0..0, hidden))
    }

    @Test
    fun `findMoveUpTarget skips hidden block above visible target`() {
        // Lines: unchecked, ☑ done1, ☑ done2, empty, unchecked2
        // Moving unchecked2 up should land above the hidden block
        val l = lines("unchecked1", "☑ done1", "☑ done2", "", "unchecked2")
        val hidden = setOf(1, 2)
        assertEquals(1, MoveTargetFinder.findMoveUpTarget(l, 4..4, hidden))
    }

    @Test
    fun `findMoveUpTarget skips hidden block at same indent as mover`() {
        // Lines: \t☐ parent, \t☑ child (hidden), Root, \t☐ mover
        // Moving mover (indent 1) up past Root should also skip hidden \t☑ child (indent 1)
        // so unchecked items end up above completed items (matching sort-on-save order)
        val l = lines("\t☐ parent", "\t☑ child", "Root", "\t☐ mover")
        val hidden = setOf(1)
        assertEquals(1, MoveTargetFinder.findMoveUpTarget(l, 3..3, hidden))
    }

    @Test
    fun `findMoveUpTarget skips hidden block with children above visible target`() {
        val l = lines("unchecked1", "☑ parent", "\tchild", "", "unchecked2")
        val hidden = setOf(1, 2)
        assertEquals(1, MoveTargetFinder.findMoveUpTarget(l, 4..4, hidden))
    }

    @Test
    fun `findMoveDownTarget stops block expansion at hidden sibling`() {
        // Lines: unchecked1, unchecked2, ☑ done1, ☑ done2, empty
        // Moving unchecked1 down should swap with unchecked2, not jump past hidden lines
        val l = lines("unchecked1", "unchecked2", "☑ done1", "☑ done2", "")
        val hidden = setOf(2, 3)
        assertEquals(2, MoveTargetFinder.findMoveDownTarget(l, 0..0, hidden))
    }

    @Test
    fun `findMoveDownTarget still includes visible children in block expansion`() {
        // Lines: unchecked1, unchecked2, \tchild, ☑ done (hidden), empty
        val l = lines("unchecked1", "unchecked2", "\tchild", "☑ done", "")
        val hidden = setOf(3)
        assertEquals(3, MoveTargetFinder.findMoveDownTarget(l, 0..0, hidden))
    }

    @Test
    fun `findMoveDownTarget does not expand shallower target block`() {
        // Post-flip the mover must be a genuine indent-1 line, so it needs a
        // top-level parent (A) above it; line 0 is the note root.
        // Root, A (top-level), \tL1 (indent 1, moving), B (top-level target),
        // \tL3 (B's child). Moving L1 down past B should land right after B
        // (index 4), not jump past L3.
        val l = lines("Root", "A", "\tL1", "B", "\tL3")
        assertEquals(4, MoveTargetFinder.findMoveDownTarget(l, 2..2))
    }

    @Test
    fun `findMoveDownTarget does not expand shallower target block with multiple children`() {
        val l = lines("Root", "A", "\tL1", "B", "\tL3", "\tL4", "\tL5")
        assertEquals(4, MoveTargetFinder.findMoveDownTarget(l, 2..2))
    }

    @Test
    fun `findMoveDownTarget does not jump past hidden block at same indent as mover`() {
        // Root, A (top-level), \tL1 (indent 1, moving), B (top-level), then two
        // hidden ☑ children of B at indent 1. Moving L1 down should land right
        // after B (index 4), not past the hidden block.
        val l = lines("Root", "A", "\tL1", "B", "\t☑ done1", "\t☑ done2")
        val hidden = setOf(4, 5)
        assertEquals(4, MoveTargetFinder.findMoveDownTarget(l, 2..2, hidden))
    }

    @Test
    fun `findMoveDownTarget includes hidden children deeper than mover in block`() {
        // Root, A (top-level, moving), B (top-level), \t☑ hidden (B's indent-1
        // child). The hidden child is deeper than mover A — it belongs to B's
        // block and A must hop the whole block, landing at the end (index 4).
        val l = lines("Root", "A", "B", "\t☑ hidden")
        val hidden = setOf(3)
        assertEquals(4, MoveTargetFinder.findMoveDownTarget(l, 1..1, hidden))
    }

    @Test
    fun `findMoveUpTarget skips hidden block at same indent as mover with no visible anchor`() {
        // Lines: \t☑ done1 (hidden), \t☑ done2 (hidden), B (indent 0), \tC (indent 1, moving)
        // Moving C up past B should also skip the hidden block (same indent as mover)
        val l = lines("\t☑ done1", "\t☑ done2", "B", "\tC")
        val hidden = setOf(0, 1)
        assertEquals(0, MoveTargetFinder.findMoveUpTarget(l, 3..3, hidden))
    }

    @Test
    fun `findMoveUpTarget does not skip hidden block deeper than mover`() {
        // Root, A (top-level), \t☑ hidden (A's indent-1 child, hidden), B
        // (top-level), C (top-level, moving). The hidden block is DEEPER than the
        // mover, so moving C up past B must stop after B (index 3) and NOT skip
        // the deeper hidden block above it.
        val l = lines("Root", "A", "\t☑ hidden", "B", "C")
        val hidden = setOf(2)
        assertEquals(3, MoveTargetFinder.findMoveUpTarget(l, 4..4, hidden))
    }

    @Test
    fun `getMoveTarget with hiddenIndices move up`() {
        val l = lines("a", "☑ done", "b")
        val hidden = setOf(1)
        assertEquals(0, MoveTargetFinder.getMoveTarget(l, false, EditorState().selection, 2, true, hidden))
    }

    @Test
    fun `getMoveTarget with hiddenIndices move down`() {
        val l = lines("a", "☑ done", "b")
        val hidden = setOf(1)
        assertEquals(3, MoveTargetFinder.getMoveTarget(l, false, EditorState().selection, 0, false, hidden))
    }

    // ==================== Edge cases ====================

    @Test
    fun `single line document disables both move directions`() {
        val state = EditorState()
        state.initFromText("only line")
        assertNull(state.getMoveTarget(moveUp = true))
        assertNull(state.getMoveTarget(moveUp = false))
    }

    @Test
    fun `move updates cursor to follow moved line`() {
        val state = EditorState()
        state.initFromText("line1\nline2\nline3")
        state.focusedLineIndex = 0
        state.moveLinesInternal(0..0, 3) // Move to end
        assertEquals(2, state.focusedLineIndex)
    }
}
