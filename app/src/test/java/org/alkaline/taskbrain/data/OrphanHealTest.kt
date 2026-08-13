package org.alkaline.taskbrain.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirror of web src/__tests__/data/OrphanHeal.test.ts. */
class OrphanHealTest {

    private fun store(vararg branches: NoteBranch): (String) -> NoteBranch? {
        val byId = branches.associateBy { it.id }
        return { byId[it] }
    }

    @Test
    fun `true when an editor line is a stray`() {
        val getBranch = store(
            NoteBranch(id = "note_1", children = listOf("a1", "b1", "y1")),
            NoteBranch(id = "a1", parentId = "note_1"),
            NoteBranch(id = "b1", parentId = "note_1"),
            NoteBranch(id = "x1", parentId = "note_1"), // stray
        )
        assertTrue(editorOwnsOrphan(listOf("note_1", "a1", "x1", "b1"), getBranch))
    }

    @Test
    fun `false for the peer that never had the stray line`() {
        val getBranch = store(
            NoteBranch(id = "note_1", children = listOf("a1", "b1", "y1")),
            NoteBranch(id = "a1", parentId = "note_1"),
            NoteBranch(id = "b1", parentId = "note_1"),
            NoteBranch(id = "y1", parentId = "note_1"),
        )
        assertFalse(editorOwnsOrphan(listOf("note_1", "a1", "b1", "y1"), getBranch))
    }

    @Test
    fun `false for a clean tree`() {
        val getBranch = store(
            NoteBranch(id = "note_1", children = listOf("a1")),
            NoteBranch(id = "a1", parentId = "note_1", children = listOf("g1")),
            NoteBranch(id = "g1", parentId = "a1"),
        )
        assertFalse(editorOwnsOrphan(listOf("note_1", "a1", "g1"), getBranch))
    }

    @Test
    fun `ignores root line and unsaved sentinels`() {
        val getBranch = store(NoteBranch(id = "note_1"))
        assertFalse(editorOwnsOrphan(listOf("note_1", "unsavedLineId0000000"), getBranch))
    }

    @Test
    fun `detects a deep stray`() {
        val getBranch = store(
            NoteBranch(id = "note_1", children = listOf("a1")),
            NoteBranch(id = "a1", parentId = "note_1", children = listOf("g2")), // g1 clobbered out
            NoteBranch(id = "g1", parentId = "a1"), // stray under a1
            NoteBranch(id = "g2", parentId = "a1"),
        )
        assertTrue(editorOwnsOrphan(listOf("note_1", "a1", "g1", "g2"), getBranch))
    }
}
