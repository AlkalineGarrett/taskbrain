package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Mirror of web/src/__tests__/data/ExtractSubtree.test.ts. Pins the subtree
 * projection used by the `branch()` builtin: re-root + re-tab for editing, but
 * PRESERVE the branch's real parent/root so a save can graft it back without
 * reparenting the child to a top-level note.
 */
class ExtractSubtreeTest {

    // Work            (w1,   root)
    // ☐ ProjX         (projx child of w1)      → 0 tabs (direct child)
    //   ☐ Task1       (task1 child of projx)   → 1 tab
    //     ☐ Task1a    (task1a child of task1)  → 2 tabs
    //   ☐ Task2       (task2 child of projx)   → 1 tab
    // ☐ Solo          (solo  child of w1)      → 0 tabs
    private val lines = listOf(
        NoteLine("Work", "w1", parentBranchId = null),
        NoteLine("☐ ProjX", "projx", parentBranchId = "w1"),
        NoteLine("\t☐ Task1", "task1", parentBranchId = "projx"),
        NoteLine("\t\t☐ Task1a", "task1a", parentBranchId = "task1"),
        NoteLine("\t☐ Task2", "task2", parentBranchId = "projx"),
        NoteLine("☐ Solo", "solo", parentBranchId = "w1"),
    )

    private val work = Note(
        id = "w1",
        userId = "u",
        parentId = null,
        rootId = "w1",
        path = "work",
        text = lines.joinToString("\n") { it.content },
        lines = lines,
        state = null,
        showCompleted = true,
        tags = emptyList(),
        onceCache = emptyMap(),
        createdAt = null,
        updatedAt = null,
        deletionBatchId = null,
    )

    @Test
    fun `projects a child subtree re-rooted and re-tabbed to depth 0`() {
        val sub = work.extractSubtree("projx")!!
        assertEquals("projx", sub.id)
        // ProjX becomes the title (0 tabs); its children lose one tab each; the
        // grandchild Task1a keeps exactly one tab. Sibling "Solo" is excluded.
        assertEquals("☐ ProjX\n☐ Task1\n\t☐ Task1a\n☐ Task2", sub.text)
        assertEquals(listOf("projx", "task1", "task1a", "task2"), sub.lines!!.map { it.branchId })
    }

    @Test
    fun `preserves the real parent and root for save-back`() {
        val sub = work.extractSubtree("projx")!!
        assertEquals("w1", sub.parentId) // ProjX's true parent in the full tree
        assertEquals("w1", sub.rootId) // the original root, NOT projx
        assertNull(sub.lines!![0].parentBranchId) // top line reads as depth 0
        assertEquals("projx", sub.lines!![1].parentBranchId) // descendants keep pointers
        assertEquals("task1", sub.lines!![2].parentBranchId)
    }

    @Test
    fun `returns the whole note re-rooted when the id is the root itself`() {
        val sub = work.extractSubtree("w1")!!
        assertEquals("w1", sub.id)
        assertEquals(work.text, sub.text) // identical tabs — nothing to re-root
        assertNull(sub.parentId)
    }

    @Test
    fun `returns null when the branch id is not a live line of the note`() {
        assertNull(work.extractSubtree("nonexistent"))
    }

    @Test
    fun `projects a leaf branch as a single-line note`() {
        val sub = work.extractSubtree("task2")!!
        assertEquals("task2", sub.id)
        assertEquals("☐ Task2", sub.text)
        assertEquals("projx", sub.parentId)
        assertEquals("w1", sub.rootId)
    }
}
