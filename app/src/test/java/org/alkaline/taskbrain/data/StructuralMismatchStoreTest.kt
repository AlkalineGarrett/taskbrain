package org.alkaline.taskbrain.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6 real-data diagnostic store: dedupes distinct `parentBranchId` drift
 * events, counts them for the status-bar badge, and formats a copyable report.
 * Persistence is a no-op here (no SharedPreferences attached in unit tests),
 * which is exactly how the in-memory behavior should still work.
 *
 * Cross-platform mirror: web/src/__tests__/editor/structuralParentOracleLogging.test.ts.
 */
class StructuralMismatchStoreTest {

    private val drift = listOf(
        StructuralViolation(index = 2, text = "\tChild", expected = "a", actual = "root"),
    )

    @Before
    fun setUp() = StructuralMismatchStore.clear()

    @After
    fun tearDown() = StructuralMismatchStore.clear()

    @Test
    fun `records a distinct mismatch and exposes it to the counter`() {
        assertEquals(0, StructuralMismatchStore.distinctCount)
        StructuralMismatchStore.record("note-1", drift, MismatchSource.POINTER)
        assertEquals(1, StructuralMismatchStore.distinctCount)
    }

    @Test
    fun `dedupes the same drift on the same note into one record with an occurrence count`() {
        repeat(3) { StructuralMismatchStore.record("note-1", drift, MismatchSource.POINTER) }
        assertEquals(1, StructuralMismatchStore.distinctCount)
        assertEquals(3, StructuralMismatchStore.getAll()[0].occurrences)
    }

    @Test
    fun `treats the same drift on a different note as distinct`() {
        StructuralMismatchStore.record("note-1", drift, MismatchSource.POINTER)
        StructuralMismatchStore.record("note-2", drift, MismatchSource.POINTER)
        assertEquals(2, StructuralMismatchStore.distinctCount)
    }

    @Test
    fun `ignores an empty violation list`() {
        StructuralMismatchStore.record("note-1", emptyList(), MismatchSource.POINTER)
        assertEquals(0, StructuralMismatchStore.distinctCount)
    }

    @Test
    fun `clear resets the counter`() {
        StructuralMismatchStore.record("note-1", drift, MismatchSource.POINTER)
        StructuralMismatchStore.clear()
        assertEquals(0, StructuralMismatchStore.distinctCount)
    }

    @Test
    fun `formats a copyable report containing the note and the drifted line`() {
        StructuralMismatchStore.record("note-1", drift, MismatchSource.POINTER)
        val report = StructuralMismatchStore.formatForClipboard()
        assertTrue(report.contains("note-1"))
        assertTrue(report.contains("tab layout implies a"))
        assertTrue(report.contains("parentBranchId=root"))
    }

    @Test
    fun `reports emptiness when nothing has been recorded`() {
        assertEquals(
            "No structural parent mismatches recorded.",
            StructuralMismatchStore.formatForClipboard(),
        )
    }
}
