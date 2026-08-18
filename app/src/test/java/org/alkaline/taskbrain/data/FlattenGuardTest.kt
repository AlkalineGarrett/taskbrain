package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins the flatten predicate. A "parent" is any line with >= 1 child (the root line
 * counts). Fire iff before had >= 2 such parents AND after has <= 1 (flat).
 */
class FlattenGuardTest {

    // Reconstruction-style line (parentBranchId set). Line 0 is the root.
    private fun line(content: String, id: String, parent: String? = null) =
        NoteLine(content = content, branchId = id, parentBranchId = parent)

    // Exercises the NoteLine normalization (parentBranchId vs parentIndex) through the
    // live predicate entry point.
    private fun detect(before: List<NoteLine>?, after: List<NoteLine>) =
        if (before == null) null
        else FlattenGuard.detectFromParents(
            before.normalizedParents(), after.normalizedParents(), "n1", FlattenContext.SAVE,
        )

    @Test
    fun `parent-child-grandchild chain flattening fires (the reported case)`() {
        // Only 3 lines. "parent" IS the root (line 0). Two parents in the chain:
        // parent (parents child) and child (parents grandchild).
        val before = listOf(
            line("parent", "P"),
            line("child", "C", parent = "P"),
            line("grandchild", "G", parent = "C"),
        )
        // Flattened: grandchild reparented to the root, so only the root has children.
        val after = listOf(
            line("parent", "P"),
            line("child", "C", parent = "P"),
            line("grandchild", "G", parent = "P"),
        )
        assertEquals("before has 2 parents", 2, FlattenGuard.distinctParentCount(before.normalizedParents()))
        assertEquals("after has 1 parent (flat)", 1, FlattenGuard.distinctParentCount(after.normalizedParents()))
        assertNotNull("chain flatten must fire", detect(before, after))
    }

    @Test
    fun `minimal parent-child (no grandchild) does not fire`() {
        // One parent (the root). Already flat — nothing to flatten.
        val before = listOf(line("parent", "P"), line("child", "C", parent = "P"))
        val after = listOf(line("parent", "P"), line("child", "C", parent = "P"))
        assertNull(detect(before, after))
    }

    @Test
    fun `two sibling subtrees flattening fires`() {
        // root -> {A, B}; A -> A1, B -> B1. Parents: root, A, B = 3.
        val before = listOf(
            line("root", "R"),
            line("A", "A", parent = "R"),
            line("A1", "A1", parent = "A"),
            line("B", "B", parent = "R"),
            line("B1", "B1", parent = "B"),
        )
        val after = listOf(
            line("root", "R"),
            line("A", "A", parent = "R"),
            line("A1", "A1", parent = "R"),
            line("B", "B", parent = "R"),
            line("B1", "B1", parent = "R"),
        )
        assertNotNull(detect(before, after))
    }

    @Test
    fun `already-flat note does not fire (before was not nested)`() {
        val before = listOf(
            line("root", "R"),
            line("a", "A", parent = "R"),
            line("b", "B", parent = "R"),
        )
        val after = before
        assertNull(detect(before, after))
    }

    @Test
    fun `nested-to-still-nested does not fire (after not flat)`() {
        val before = listOf(
            line("root", "R"),
            line("A", "A", parent = "R"),
            line("A1", "A1", parent = "A"),
            line("B", "B", parent = "R"),
            line("B1", "B1", parent = "B"),
        )
        // Only one subtree unindented; B -> B1 nesting survives → after still has 2 parents.
        val after = listOf(
            line("root", "R"),
            line("A", "A", parent = "R"),
            line("A1", "A1", parent = "R"),
            line("B", "B", parent = "R"),
            line("B1", "B1", parent = "B"),
        )
        assertNull(detect(before, after))
    }

    @Test
    fun `missing before never fires`() {
        val after = listOf(line("parent", "P"), line("child", "C", parent = "P"))
        assertNull(detect(null, after))
    }

    // --- save path: childrenBases (before) vs postSaveChildren (after) ---

    @Test
    fun `save collapsing a nested note to flat fires`() {
        // before: root -> A -> B (2 parents: root, A). after: everything under root.
        val before = mapOf("R" to listOf("A"), "A" to listOf("B"))
        val after = mapOf("R" to listOf("A", "B"), "A" to emptyList<String>())
        assertNotNull(FlattenGuard.detectSaveByChildren(before, after, "n1"))
    }

    @Test
    fun `save that preserves nesting via stray re-link does not fire`() {
        // The concurrent-merge case: partial save, but postSaveChildren keeps the
        // descendant nesting (B stays under A). after still has 2 parents.
        val before = mapOf("R" to listOf("A"), "A" to listOf("B"))
        val after = mapOf("R" to listOf("A"), "A" to listOf("B"))
        assertNull(FlattenGuard.detectSaveByChildren(before, after, "n1"))
    }

    @Test
    fun `save of an already-flat note does not fire`() {
        val before = mapOf("R" to listOf("A", "B"))
        val after = mapOf("R" to listOf("A", "B"))
        assertNull(FlattenGuard.detectSaveByChildren(before, after, "n1"))
    }

    @Test
    fun `after payload using parentIndex normalizes the same as parentBranchId`() {
        // before: reconstruction form (parentBranchId). after: save-payload form
        // (parentIndex, 0 = root). Both must normalize identically so the guard
        // compares on equal footing.
        val before = listOf(
            line("parent", "P"),
            line("child", "C", parent = "P"),
            line("grandchild", "G", parent = "C"),
        )
        val after = listOf(
            NoteLine("parent", "P"),
            NoteLine("child", "C", parentIndex = 0),
            NoteLine("grandchild", "G", parentIndex = 0),
        )
        assertEquals(1, FlattenGuard.distinctParentCount(after.normalizedParents()))
        assertNotNull("parentIndex-flattened save must fire", detect(before, after))
    }

    // --- live-op path: before/after normalized parent lists ---

    @Test
    fun `live op collapsing a chain to flat fires`() {
        val before = listOf<String?>(null, "P", "C")
        val after = listOf<String?>(null, "P", "P")
        assertNotNull(FlattenGuard.detectFromParents(before, after, "n1", FlattenContext.EDIT_OP))
    }

    @Test
    fun `live op that keeps nesting does not fire`() {
        val before = listOf<String?>(null, "P", "C")
        val after = listOf<String?>(null, "P", "C")
        assertNull(FlattenGuard.detectFromParents(before, after, "n1", FlattenContext.EDIT_OP))
    }
}
