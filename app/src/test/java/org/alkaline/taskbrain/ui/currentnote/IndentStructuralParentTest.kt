package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6: indent/unindent maintain `parentBranchId` structurally, reproducing
 * today's POSITIONAL behavior (a parent's direct children detach on indent),
 * with the first-child indent now a no-op (decision #1). The oracle is enabled
 * so every mutation is cross-checked against the tab derivation.
 *
 * `parentBranchId` of each line is asserted directly; the value is the head
 * branchId of that line's parent (or null for the root / top-level lines).
 *
 * Cross-platform mirror: web/src/__tests__/editor/indentStructuralParent.test.ts.
 */
class IndentStructuralParentTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    private fun parents(c: EditorController): List<String?> =
        c.state.lines.map { it.parentBranchId }

    private fun texts(c: EditorController): List<String> =
        c.state.lines.map { it.text }

    @Test
    fun `indent under a previous sibling sets the parent to that sibling`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.indentInternal()
        assertEquals("\tB", c.state.lines[2].text)
        assertEquals(listOf(null, "root", "a"), parents(c))
    }

    @Test
    fun `indenting a parent detaches its direct child to the parent's new parent (positional)`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "\tB1" to listOf("b1"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.indentInternal()
        // B indents under A; B1 detaches from B and also becomes a child of A.
        assertEquals(listOf("Root", "A", "\tB", "\tB1"), texts(c))
        assertEquals(listOf(null, "root", "a", "a"), parents(c))
    }

    @Test
    fun `first-child indent is a no-op (decision 1) — no tab, parent unchanged`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        c.state.indentInternal()
        assertEquals("A", c.state.lines[1].text) // unchanged, no meaningless tab
        assertEquals(listOf(null, "root"), parents(c))
    }

    @Test
    fun `unindent promotes the line one level, children ride along by pointer`() {
        // Root / A / \tB / \t\tB1  -> unindent B -> Root / A / B / \t\tB1
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "\tB" to listOf("b"),
            "\t\tB1" to listOf("b1"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.unindentInternal()
        assertEquals(listOf("Root", "A", "B", "\t\tB1"), texts(c))
        // B promotes to root; B1 stays under B (positional nearest-shallower).
        assertEquals(listOf(null, "root", "root", "b"), parents(c))
    }

    @Test
    fun `indent then unindent round-trips parents and text`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.indentInternal()
        c.state.unindentInternal()
        assertEquals("B", c.state.lines[2].text)
        assertEquals(listOf(null, "root", "root"), parents(c))
    }
}
