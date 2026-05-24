package org.alkaline.taskbrain.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoteStoreTest {

    @Before
    fun resetSingleton() {
        NoteStore.clear()
        NoteStore.clearPendingCutsForTest()
    }

    @Test
    fun `enqueueSave runs operations sequentially in submission order`() = runTest(StandardTestDispatcher()) {
        val order = mutableListOf<String>()
        val firstReleased = CompletableDeferred<Unit>()

        val firstJob = async {
            NoteStore.enqueueSave {
                order.add("first-start")
                firstReleased.await()
                order.add("first-end")
                "A"
            }
        }

        val secondJob = async {
            NoteStore.enqueueSave {
                order.add("second-start")
                order.add("second-end")
                "B"
            }
        }

        // Let both coroutines reach their first suspension point. Only the
        // first should have entered the critical section.
        advanceUntilIdle()
        assertEquals(listOf("first-start"), order)

        firstReleased.complete(Unit)
        assertEquals("A", firstJob.await())
        assertEquals("B", secondJob.await())
        assertEquals(
            listOf("first-start", "first-end", "second-start", "second-end"),
            order,
        )
    }

    @Test
    fun `enqueueSave continues queue after a failed operation`() = runTest {
        var caught: Throwable? = null
        try {
            NoteStore.enqueueSave<Unit> { throw RuntimeException("boom") }
        } catch (e: RuntimeException) {
            caught = e
        }
        assertTrue("expected throw to surface", caught is RuntimeException)
        assertEquals("boom", caught?.message)

        // Queue must still accept and run subsequent operations.
        val result = NoteStore.enqueueSave { "ok" }
        assertEquals("ok", result)
    }

    // ── Phase 5: cut buffer ────────────────────────────────────────────

    @Test
    fun `recordCut and tryReclaim match by content`() {
        NoteStore.recordCut("line-1", "Buy milk")
        assertEquals("line-1", NoteStore.tryReclaim("Buy milk"))
    }

    @Test
    fun `tryReclaim is one-shot — second match falls through`() {
        NoteStore.recordCut("line-1", "Buy milk")
        assertEquals("line-1", NoteStore.tryReclaim("Buy milk"))
        org.junit.Assert.assertNull(NoteStore.tryReclaim("Buy milk"))
    }

    @Test
    fun `tryReclaim returns null on miss without consuming buffered entries`() {
        NoteStore.recordCut("line-1", "apples")
        org.junit.Assert.assertNull(NoteStore.tryReclaim("oranges"))
        assertEquals("line-1", NoteStore.tryReclaim("apples"))
    }

    @Test
    fun `clearPendingCut drops a single entry`() {
        NoteStore.recordCut("a", "alpha")
        NoteStore.clearPendingCut("a")
        org.junit.Assert.assertNull(NoteStore.tryReclaim("alpha"))
    }

    // ── getNoteLinesById: null-on-partial ──────────────────────────────

    @Test
    fun `getNoteLinesById returns lines for a fully-loaded tree`() {
        val root = Note(id = "root", content = "Root", containedNotes = listOf("c1", "c2"))
        val c1 = Note(id = "c1", content = "Child 1", parentNoteId = "root", rootNoteId = "root")
        val c2 = Note(id = "c2", content = "Child 2", parentNoteId = "root", rootNoteId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1, c2))

        val lines = NoteStore.getNoteLinesById("root")
        assertEquals(
            listOf(
                NoteLine("Root", "root"),
                NoteLine("Child 1", "c1"),
                NoteLine("Child 2", "c2"),
            ),
            lines,
        )
        assertTrue("root" !in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `getNoteLinesById returns null when a declared child is missing from rawNotes`() {
        val root = Note(id = "root", content = "Root", containedNotes = listOf("c1", "c2"))
        val c1 = Note(id = "c1", content = "Child 1", parentNoteId = "root", rootNoteId = "root")
        // c2 declared but never delivered — mid-pull race or orphan id.
        NoteStore.applyDeltaForTest(listOf(root, c1))

        org.junit.Assert.assertNull(NoteStore.getNoteLinesById("root"))
        assertTrue("root" in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `getNoteLinesById returns null when a stray child is appended`() {
        val root = Note(id = "root", content = "Root", containedNotes = emptyList())
        val stray = Note(id = "s", content = "Stray", parentNoteId = "root", rootNoteId = "root")
        NoteStore.applyDeltaForTest(listOf(root, stray))

        org.junit.Assert.assertNull(NoteStore.getNoteLinesById("root"))
        assertTrue("root" in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `getNoteLinesById returns null when the note is missing entirely`() {
        org.junit.Assert.assertNull(NoteStore.getNoteLinesById("absent"))
        assertTrue("absent" !in NoteStore.notesNeedingFix.value)
    }
}
