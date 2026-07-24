package org.alkaline.taskbrain.data

import org.alkaline.taskbrain.ui.currentnote.LineState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6: does the hierarchy stored in Firestore agree with the hierarchy the
 * tab layout implies? This is the ONLY independent check available for the six
 * sites where `parentBranchId` is derived from tabs (where the oracle compares
 * the tab derivation against itself and can never fail).
 *
 * The empty-line case below is the load-bearing one: tab derivation deliberately
 * refuses to make an empty line a parent, so if the stored tree parents a child
 * directly onto an empty branch, the two representations disagree *by design* --
 * and flipping readers onto the pointer would move that child in Firestore.
 *
 * Cross-platform mirror: web/src/__tests__/data/StoredHierarchyCheck.test.ts.
 */
class StoredHierarchyCheckTest {

    private fun line(text: String, id: String) = LineState(text, branchIds = listOf(id))

    /** Stored tree as a plain map: branchId -> parentId. */
    private fun storedFrom(m: Map<String, String?>): (String) -> StoredParent = { id ->
        if (m.containsKey(id)) StoredParent.Known(m[id]) else StoredParent.NotLoaded
    }

    @Test
    fun `agrees for a well-formed nested note`() {
        val lines = listOf(line("Root", "root"), line("A", "a"), line("\tA1", "a1"), line("B", "b"))
        val stored = storedFrom(mapOf("root" to null, "a" to "root", "a1" to "a", "b" to "root"))
        assertEquals(emptyList<StoredHierarchyMismatch>(), compareStoredHierarchyToTabs(lines, stored))
    }

    @Test
    fun `reports a child the stored tree hangs somewhere the tabs do not`() {
        val lines = listOf(line("Root", "root"), line("A", "a"), line("\tA1", "a1"), line("B", "b"))
        val stored = storedFrom(mapOf("root" to null, "a" to "root", "a1" to "b", "b" to "root"))
        assertEquals(
            listOf(StoredHierarchyMismatch(2, "a1", "b", "a")),
            compareStoredHierarchyToTabs(lines, stored),
        )
    }

    @Test
    fun `EMPTY-LINE PARENT - stored tree parents onto an empty branch, tabs cannot`() {
        // Root / A / "" (empty, indented) / \t\tchild
        // Tab derivation: empty lines never push the stack, so `child` attaches to A.
        val lines = listOf(
            line("Root", "root"),
            line("A", "a"),
            line("\t", "empty"),
            line("\t\tchild", "child"),
        )
        val stored = storedFrom(
            mapOf("root" to null, "a" to "root", "empty" to "a", "child" to "empty"),
        )
        assertEquals(
            listOf(StoredHierarchyMismatch(3, "child", "empty", "a")),
            compareStoredHierarchyToTabs(lines, stored),
        )
    }

    @Test
    fun `skips branches that are not loaded rather than reporting them`() {
        val lines = listOf(line("Root", "root"), line("A", "a"))
        assertEquals(
            emptyList<StoredHierarchyMismatch>(),
            compareStoredHierarchyToTabs(lines) { StoredParent.NotLoaded },
        )
    }

    @Test
    fun `does not compare line 0 (the note root has no in-note parent)`() {
        val lines = listOf(line("Root", "root"), line("A", "a"))
        val stored = storedFrom(mapOf("root" to "some-outside-parent", "a" to "root"))
        assertEquals(emptyList<StoredHierarchyMismatch>(), compareStoredHierarchyToTabs(lines, stored))
    }
}
