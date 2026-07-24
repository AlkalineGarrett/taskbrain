package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6: split (Enter) and merge (backspace/delete) change line count. Each
 * must maintain `parentBranchId` positionally — split reattaches a child to the
 * after-half, merge promotes a removed line's children to the nearest surviving
 * shallower line. The oracle is enabled, so `notifyChange` throws on any drift.
 *
 * Cross-platform mirror: web/src/__tests__/editor/splitMergeStructuralParent.test.ts.
 */
class SplitMergeStructuralParentTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    private fun parents(c: EditorController): List<String?> =
        c.state.lines.map { it.parentBranchId }

    @Test
    fun `split reattaches a child to the after-half (positional)`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "Parent" to listOf("p"),
            "\tC" to listOf("c"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(2)
        c.splitLine(1)
        // 'Parent' splits into 'Pa' / 'rent'; the child C's nearest preceding
        // shallower line is now the after-half.
        assertEquals(listOf("Root", "Pa", "rent", "\tC"), c.state.lines.map { it.text })
        val afterHalfHead = c.state.lines[2].branchIds.first()
        assertEquals(afterHalfHead, c.state.lines[3].parentBranchId)
        assertEquals("root", c.state.lines[1].parentBranchId)
        assertEquals("root", c.state.lines[2].parentBranchId)
    }

    @Test
    fun `plain split keeps both halves as siblings of the root`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "AB" to listOf("ab"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(1)
        c.splitLine(1)
        assertEquals(listOf("Root", "A", "B"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root"), parents(c))
    }

    @Test
    fun `backspace-merge promotes the removed line's child to the survivor`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "P" to listOf("p"),
            "\tC" to listOf("c"),
        )
        setStructuralParentOracle(true)
        c.mergeToPreviousLine(1)
        // P merges into Root; its child C promotes to Root (nearest ancestor).
        assertEquals(listOf("RootP", "\tC"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root"), parents(c))
    }

    @Test
    fun `delete-merge next line promotes the next line's child to the survivor`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "\tB1" to listOf("b1"),
        )
        setStructuralParentOracle(true)
        c.mergeNextLine(1)
        // B merges into A; B's child B1 promotes to A.
        assertEquals(listOf("Root", "AB", "\tB1"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "a"), parents(c))
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
    }
}
