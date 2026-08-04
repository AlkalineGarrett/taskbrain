package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 flip (F1) plumbing: `structuralParentIndices` maps each line's
 * `parentBranchId` (head-id) chain to a positional parent index using planSave's
 * `parentOfLine` convention (0 = note root), and `resolveBranchIds` carries that
 * index through unchanged (it preserves array order/length).
 *
 * Mirror of web src/__tests__/editor/structuralParentIndices.test.ts.
 */
class StructuralParentIndicesTest {

    private fun line(head: String, parentBranchId: String?): LineState =
        LineState(head, branchIds = listOf(head)).apply { this.parentBranchId = parentBranchId }

    @Test
    fun `maps a nested chain to preceding indices - root and top-level to 0`() {
        val lines = listOf(
            line("note_1", null),
            line("a", "note_1"),
            line("b", "a"),
            line("c", "a"),
        )
        assertEquals(listOf(0, 0, 1, 1), structuralParentIndices(lines))
    }

    @Test
    fun `clamps an unresolvable parent to 0`() {
        val lines = listOf(line("note_1", null), line("a", "ghost"))
        assertEquals(listOf(0, 0), structuralParentIndices(lines))
    }

    @Test
    fun `clamps a forward reference to 0 (cycle guard)`() {
        val lines = listOf(line("note_1", null), line("a", "b"), line("b", "note_1"))
        assertEquals(listOf(0, 0, 0), structuralParentIndices(lines))
    }

    @Test
    fun `resolveBranchIds threads parentIndex through onto each NoteLine`() {
        val out = resolveBranchIds(
            listOf("Root", "A", "\tB"),
            listOf(listOf("note_1"), listOf("a"), listOf("b")),
            listOf(0, 0, 1),
        )
        assertEquals(listOf(0, 0, 1), out.map { it.parentIndex })
    }

    @Test
    fun `resolveBranchIds leaves parentIndex null when no indices are supplied`() {
        val out = resolveBranchIds(listOf("Root", "A"), listOf(listOf("note_1"), listOf("a")))
        assertTrue(out.all { it.parentIndex == null })
    }

    @Test
    fun `keeps parentIndex aligned even when a collision reassigns an id`() {
        val out = resolveBranchIds(
            listOf("Root", "dup-long-content", "dup"),
            listOf(listOf("note_1"), listOf("dup"), listOf("dup")),
            listOf(0, 0, 1),
        )
        assertEquals(1, out[2].parentIndex)
        // The loser (shorter content, index 2) got a fresh split sentinel...
        assertTrue(out[2].branchId != "dup")
        // ...but the winner kept it.
        assertEquals("dup", out[1].branchId)
    }
}
