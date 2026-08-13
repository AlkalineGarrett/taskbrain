package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6: split (Enter) and merge (backspace/delete) change line count. Each
 * must maintain `parentBranchId` positionally — split reattaches a child to the
 * after-half, merge promotes a removed line's children to the nearest surviving
 * shallower line.
 *
 * Cross-platform mirror: web/src/__tests__/editor/splitMergeStructuralParent.test.ts.
 */
class SplitMergeStructuralParentTest {

    @Test
    fun `mid-line split of a parent demotes the after-half to child depth`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "Parent" to listOf("p"),
            "\tC" to listOf("c"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(2)
        c.splitLine(c.state.lines[1].effectiveId)
        // 'Parent' has a child (C), so under the child-inheriting split rule the
        // after-half 'rent' is inserted at C's depth: 'Pa' stays the parent, and
        // 'rent' + 'C' are both its children (rather than C reattaching to 'rent').
        assertEquals(listOf("Root", "Pa", "rent", "C"), c.state.lines.map { it.text })
        val beforeHalfHead = c.state.lines[1].branchIds.first()
        assertEquals("root", c.state.lines[1].parentBranchId)
        assertEquals(beforeHalfHead, c.state.lines[2].parentBranchId)
        assertEquals(beforeHalfHead, c.state.lines[3].parentBranchId)
    }

    @Test
    fun `plain split keeps both halves as siblings of the root`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "AB" to listOf("ab"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(1)
        c.splitLine(c.state.lines[1].effectiveId)
        assertEquals(listOf("Root", "A", "B"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root"), parents(c))
    }

    @Test
    fun `backspace-merge promotes the removed line's child to the survivor`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "P" to listOf("p"),
            "\tC" to listOf("c"),
        )
        c.mergeToPreviousLine(1)
        // P merges into Root; its child C promotes to Root (nearest ancestor).
        assertEquals(listOf("RootP", "C"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root"), parents(c))
    }

    @Test
    fun `delete-merge next line promotes the next line's child to the survivor`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "\tB1" to listOf("b1"),
        )
        c.mergeNextLine(1)
        // B merges into A; B's child B1 promotes to A.
        assertEquals(listOf("Root", "AB", "B1"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "a"), parents(c))
    }
}
