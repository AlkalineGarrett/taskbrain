package org.alkaline.taskbrain.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Content-drop guard failure store: keeps each abort as a distinct, timestamped
 * record (NOT deduped, unlike StructuralMismatchStore), counts them for the
 * status-bar badge, and formats a copyable report. Persistence is a no-op here
 * (no SharedPreferences attached in unit tests), which is exactly how the
 * in-memory behavior should still work.
 *
 * Cross-platform mirror: web/src/__tests__/data/ContentGuardFailureStore.test.ts.
 */
class ContentGuardFailureStoreTest {

    @Before
    fun setUp() = ContentGuardFailureStore.clear()

    @After
    fun tearDown() = ContentGuardFailureStore.clear()

    @Test
    fun `records a failure and exposes it to the counter`() {
        assertEquals(0, ContentGuardFailureStore.count)
        ContentGuardFailureStore.record("note-1", "would delete 4 of 6 child notes", "diag")
        assertEquals(1, ContentGuardFailureStore.count)
    }

    @Test
    fun `keeps each occurrence as a distinct record (no dedup)`() {
        repeat(3) {
            ContentGuardFailureStore.record("note-1", "would delete 4 of 6 child notes", "diag")
        }
        assertEquals(3, ContentGuardFailureStore.count)
    }

    @Test
    fun `returns records newest-first`() {
        ContentGuardFailureStore.record("note-old", "old", "diag-old")
        ContentGuardFailureStore.record("note-new", "new", "diag-new")
        assertEquals("note-new", ContentGuardFailureStore.getAll()[0].noteId)
    }

    @Test
    fun `clear resets the counter`() {
        ContentGuardFailureStore.record("note-1", "summary", "diag")
        ContentGuardFailureStore.clear()
        assertEquals(0, ContentGuardFailureStore.count)
    }

    @Test
    fun `formats a copyable report containing the note, summary, and detail`() {
        ContentGuardFailureStore.record(
            "note-1",
            "would delete 4 of 6 child notes (saving 2 lines)",
            "== full diagnostics ==",
        )
        val report = ContentGuardFailureStore.formatForClipboard()
        assertTrue(report.contains("note-1"))
        assertTrue(report.contains("would delete 4 of 6 child notes"))
        assertTrue(report.contains("== full diagnostics =="))
    }

    @Test
    fun `reports emptiness when nothing has been recorded`() {
        assertEquals(
            "No content guard failures recorded.",
            ContentGuardFailureStore.formatForClipboard(),
        )
    }
}
