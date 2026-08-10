package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirror of web: HopperSelection.test.ts. */
class HopperSelectionTest {

    /** Tasks: A(unchecked), B(checked), C(unchecked) w/ grandchild C1, D(unchecked). */
    private fun lines(): List<NoteLine> = listOf(
        NoteLine("Tasks", "n1", parentBranchId = null),
        NoteLine("☐ A", "a", parentBranchId = "n1"),
        NoteLine("☑ B", "b", parentBranchId = "n1"),
        NoteLine("☐ C", "c", parentBranchId = "n1"),
        NoteLine("\t☐ C1", "c1", parentBranchId = "c"),
        NoteLine("☐ D", "d", parentBranchId = "n1"),
    )

    @Test
    fun `root plus first N unchecked direct children with subtrees, skipping checked`() {
        assertEquals(setOf("n1", "a", "c", "c1"), hopperVisibleBranchIds(lines(), 2))
    }

    @Test
    fun `caps at the available unchecked count when N exceeds it`() {
        assertEquals(setOf("n1", "a", "c", "c1", "d"), hopperVisibleBranchIds(lines(), 10))
    }

    @Test
    fun `label only when nothing is unchecked`() {
        val allChecked = listOf(
            NoteLine("Tasks", "n1", parentBranchId = null),
            NoteLine("☑ A", "a", parentBranchId = "n1"),
        )
        assertEquals(setOf("n1"), hopperVisibleBranchIds(allChecked, 3))
    }

    @Test
    fun `empty lines yields empty set`() {
        assertEquals(emptySet<String>(), hopperVisibleBranchIds(emptyList(), 2))
    }

    @Test
    fun `skips cancelled direct children uniformly with checked`() {
        val withCancelled = listOf(
            NoteLine("Tasks", "n1", parentBranchId = null),
            NoteLine("☐ A", "a", parentBranchId = "n1"),
            NoteLine("☑ B", "b", parentBranchId = "n1"),
            NoteLine("⊘ C", "c", parentBranchId = "n1"),
            NoteLine("☐ D", "d", parentBranchId = "n1"),
        )
        assertEquals(setOf("n1", "a", "d"), hopperVisibleBranchIds(withCancelled, 2))
    }

    @Test
    fun `hopperNFromVisible recovers N as unchecked direct children inside the set`() {
        assertEquals(2, hopperNFromVisible(lines(), hopperVisibleBranchIds(lines(), 2)))
    }

    @Test
    fun `hopperNFromVisible recovers min of N and available`() {
        assertEquals(3, hopperNFromVisible(lines(), hopperVisibleBranchIds(lines(), 10)))
    }

    @Test
    fun `hopperNFromVisible does not count a checked child in the visible set`() {
        assertEquals(1, hopperNFromVisible(lines(), setOf("n1", "a", "b")))
    }
}
