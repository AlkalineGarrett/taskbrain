package org.alkaline.taskbrain.dsl.runtime

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteRepository.SaveResult
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.toNote
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression guards for the 2026-05-26 schema split (commit 4c7ce3f) and the
 * follow-on planSave `[collision]`.
 *
 * A note's lines are separate `NoteBranch` Firestore docs; the root branch's
 * `content`/`selfLine` field holds ONLY the first line. The pre-fix DSL content
 * mutations wrote the whole joined text into that single field via a raw
 * `document(id).update("content", ...)`, collapsing multi-line notes.
 *
 * - `append` is STRUCTURAL: it preserves every existing line's real branchId and
 *   gives each appended line a fresh sentinel, then calls `saveNote` directly.
 *   It must NOT re-derive ids through content matching (`saveNoteFromText`),
 *   which can resolve two lines onto the same id → planSave `[collision]`.
 * - `setContent` is a full replace, so it routes through the branch-aware
 *   `saveNoteFromText`.
 */
class NoteRepositoryOperationsTest {

    private val db = mockk<com.google.firebase.firestore.FirebaseFirestore>(relaxed = true)
    private lateinit var repo: NoteRepository
    private lateinit var ops: NoteRepositoryOperations

    // A reconstructed two-line note: line 0 is the root branch (id == noteId),
    // line 1 is a child branch with its own id.
    private val existingLines = listOf(
        NoteLine("Line 1", NOTE_ID),
        NoteLine("Line 2", "child-1"),
    )
    private val twoLineNote: Note =
        NoteBranch(id = NOTE_ID, userId = USER_ID, selfLine = "Line 1").toNote()
            .copy(text = "Line 1\nLine 2", lines = existingLines)

    @Before
    fun setUp() {
        mockkObject(NoteStore)
        every { NoteStore.getNote(NOTE_ID) } returns twoLineNote
        repo = mockk(relaxed = true)
        coEvery { repo.saveNote(any(), any(), any(), any(), any()) } returns
            Result.success(mockk<SaveResult>(relaxed = true))
        coEvery { repo.saveNoteFromText(any(), any()) } returns Result.success(Unit)
        ops = NoteRepositoryOperations(db, USER_ID, repo)
    }

    @After
    fun tearDown() = unmockkObject(NoteStore)

    @Test
    fun `append preserves existing branchIds and adds a fresh sentinel line, via saveNote`() = runTest {
        val slot = slot<List<NoteLine>>()
        coEvery { repo.saveNote(eq(NOTE_ID), capture(slot), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))

        ops.appendToNote(NOTE_ID, "Appended")

        val saved = slot.captured
        assertEquals("existing lines + one appended line", 3, saved.size)
        // Existing identities are untouched (no content re-matching).
        assertEquals(NoteLine("Line 1", NOTE_ID), saved[0])
        assertEquals(NoteLine("Line 2", "child-1"), saved[1])
        // Appended line: new content, fresh sentinel id (allocates a new doc).
        assertEquals("Appended", saved[2].content)
        assertTrue(
            "appended line must carry a sentinel id, not a real/duplicate one",
            BranchIdSentinel.isSentinel(saved[2].branchId),
        )
    }

    @Test
    fun `append does NOT route through the content-matching saveNoteFromText`() = runTest {
        ops.appendToNote(NOTE_ID, "Appended")
        coVerify(exactly = 0) { repo.saveNoteFromText(any(), any()) }
    }

    @Test
    fun `setContent persists through the branch-aware save path`() = runTest {
        ops.updateContent(NOTE_ID, "New A\nNew B")
        coVerify(exactly = 1) { repo.saveNoteFromText(NOTE_ID, "New A\nNew B") }
    }

    companion object {
        private const val NOTE_ID = "note-1"
        private const val USER_ID = "user-1"
    }
}
