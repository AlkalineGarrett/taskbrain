package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cross-platform mirror: web/src/__tests__/editor/deriveParentBranchIds.test.ts.
 *
 * Pins that the tab-based seed derivation matches `NoteRepository.planSave`'s
 * parent-stack logic exactly. These cases are representation-independent of the
 * Phase 6 refactor's outcome — the seed helper only exists to bootstrap
 * `LineState.parentBranchId` from loaded tab-depth.
 */
class DeriveParentBranchIdsTest {

    private fun lines(vararg entries: Pair<String, String>): List<LineState> =
        entries.map { (text, id) -> LineState(text, branchIds = listOf(id)) }

    @Test
    fun `root-only note has a null parent`() {
        assertEquals(listOf(null), deriveParentBranchIds(lines("Root" to "r")))
    }

    @Test
    fun `flush lines are children of the root`() {
        assertEquals(
            listOf(null, "r", "r"),
            deriveParentBranchIds(lines("Root" to "r", "A" to "a", "B" to "b")),
        )
    }

    @Test
    fun `nested lines point at their immediate parent`() {
        assertEquals(
            listOf(null, "r", "a", "a1"),
            deriveParentBranchIds(
                lines("Root" to "r", "A" to "a", "\tA1" to "a1", "\t\tA1a" to "a1a"),
            ),
        )
    }

    @Test
    fun `dedent attaches to the nearest shallower ancestor`() {
        // Root / A / \tA1 / B(flush) → B is a child of the root again
        assertEquals(
            listOf(null, "r", "a", "r"),
            deriveParentBranchIds(lines("Root" to "r", "A" to "a", "\tA1" to "a1", "B" to "b")),
        )
    }

    @Test
    fun `empty lines never become parents (they reset the stack like planSave)`() {
        // Root / A / (empty, flush) / \tX → the empty line pops A, so X attaches to
        // the root, exactly as NoteRepository.planSave derives it from the same tabs.
        assertEquals(
            listOf(null, "r", "r", "r"),
            deriveParentBranchIds(lines("Root" to "r", "A" to "a", "" to "e", "\tX" to "x")),
        )
    }

    @Test
    fun `uses the parent line head branchId, including sentinels`() {
        assertEquals(
            listOf(null, "r", "@typed_a"),
            deriveParentBranchIds(lines("Root" to "r", "A" to "@typed_a", "\tA1" to "a1")),
        )
    }
}
