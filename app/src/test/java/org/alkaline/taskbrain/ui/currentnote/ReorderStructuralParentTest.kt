package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6: reorder ops (move up/down, recycle, sort-completed) move content+ids
 * between positions without changing any surviving line's own depth. Each must
 * re-derive `parentBranchId` positionally on the new order (decision F: recompute
 * parent from destination). The oracle is enabled, so `notifyChange` throws if a
 * reorder leaves a stale pointer — the test failing loud is the point.
 *
 * Cross-platform mirror: web/src/__tests__/editor/reorderStructuralParent.test.ts.
 */
class ReorderStructuralParentTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    private fun parents(c: EditorController): List<String?> =
        c.state.lines.map { it.parentBranchId }

    @Test
    fun `move down reparents a moved child to its destination parent`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "\tA1" to listOf("a1"),
            "B" to listOf("b"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        assertTrue(c.moveDown())
        // A1 (depth 1) moves below B; its nearest preceding shallower line is now B.
        assertEquals(listOf("Root", "A", "B", "\tA1"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root", "b"), parents(c))
    }

    @Test
    fun `move up keeps parentBranchId consistent with the tab derivation`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "first" to listOf("first"),
            "second" to listOf("second"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        assertTrue(c.moveUp())
        assertEquals(listOf("Root", "second", "first"), c.state.lines.map { it.text })
        // Flat top-level siblings: all stay under the root regardless of order.
        assertEquals(listOf(null, "root", "root"), parents(c))
    }

    @Test
    fun `recycle re-derives parents for the leapfrogged run`() {
        val c = controllerWith(
            "parent" to listOf("p"),
            "first" to listOf("first"),
            "second" to listOf("second"),
            "third" to listOf("third"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        assertTrue(c.recycle())
        // Flat sibling run under 'parent' — order changes, parentage does not.
        assertEquals(listOf(null, "p", "p", "p"), parents(c))
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
    }

    @Test
    fun `sort completed to bottom re-derives parents on the sorted order`() {
        val c = controllerWith(
            "parent" to listOf("p"),
            "a" to listOf("a"),
            "☑ b" to listOf("b"),
            "c" to listOf("c"),
        )
        setStructuralParentOracle(true)
        assertTrue(c.sortCompletedToBottom())
        // completed 'b' sinks below 'c'; all remain children of 'parent'.
        assertEquals(listOf("parent", "a", "c", "☑ b"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "p", "p", "p"), parents(c))
    }
}
