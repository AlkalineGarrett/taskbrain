package org.alkaline.taskbrain

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.data.HistoryChange
import org.alkaline.taskbrain.data.LineHistoryRepository
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.readRawNote
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.repo
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitFor
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitForListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Emulator end-to-end for save-time recurrence (`docs/unified-schedule.md`): saving a checked
 * recurring line through the real editor path (`EditorController.prepareForSave` →
 * `EditorState.toNoteLines` → `NoteRepository.saveNote`) advances the line AND writes the finished
 * occurrence to `lineHistory` in the same batch. Exercises what unit tests can't: the
 * `lineHistory` rule, the deterministic `occurrenceId`, and retry idempotence on the wire.
 */
class RecurrenceSaveFlowTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()

        /** 2020-01-01 10:00:00 UTC, the save time used throughout. */
        private const val SAVE_MS = 1_577_872_800_000L
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    private fun lineHistoryRepo() =
        LineHistoryRepository(FirebaseFirestore.getInstance(), FirebaseAuth.getInstance())

    private val seed = "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2020-01-01 09:00\")}"

    /** Seed [seed], load it into a real editor, and run the save transform. */
    private suspend fun seedAndPrepare(): Triple<String, String, List<NoteLine>> {
        val noteId = repo().createMultiLineNote(seed).getOrThrow()
        waitForListener(noteId)
        val loaded = repo().loadNoteAwait(noteId).getOrThrow().lines!!
        val state = EditorState()
        state.initFromNoteLines(loaded, preserveCursor = false)
        EditorController(state).prepareForSave(SAVE_MS, "UTC")
        return Triple(noteId, loaded.single().branchId, state.toNoteLines())
    }

    @Test
    fun savingACheckedRecurringLineAdvancesItAndWritesHistoryInOneSave() = runBlocking {
        val (noteId, branchId, lines) = seedAndPrepare()
        assertTrue("history change rides on the line", lines.single().historyChange != null)
        repo().saveNote(noteId, lines, extraOpsBuilder = null, childrenBases = null).getOrThrow()

        waitFor { (readRawNote(noteId)?.get("content") as? String)?.startsWith("☐ ") == true }
        val advanced = readRawNote(noteId)!!["content"] as String
        assertTrue("due advanced: $advanced", advanced.contains("{.due: parse_datetime(\"2020-01-04 10:00:00\")}"))
        assertFalse("resolved_at cleared: $advanced", advanced.contains("resolved_at"))

        val history = lineHistoryRepo().readPage(branchId, pageSize = 10)
        assertEquals(1, history.size)
        with(history.single()) {
            assertEquals("☑", glyph)
            assertEquals("2020-01-01T09:00", due?.take(16))
            assertEquals("2020-01-01T10:00:00", resolvedAt)
        }
    }

    @Test
    fun retryingTheSameSaveDoesNotDuplicateHistoryOrAdvanceTwice() = runBlocking {
        val (noteId, branchId, lines) = seedAndPrepare()
        // A retry after a rejected save resends the identical payload.
        repo().saveNote(noteId, lines, extraOpsBuilder = null, childrenBases = null).getOrThrow()
        repo().saveNote(noteId, lines, extraOpsBuilder = null, childrenBases = null).getOrThrow()

        waitFor { (readRawNote(noteId)?.get("content") as? String)?.startsWith("☐ ") == true }
        val advanced = readRawNote(noteId)!!["content"] as String
        assertTrue("advanced exactly once: $advanced", advanced.contains("2020-01-04 10:00:00"))
        assertEquals(1, lineHistoryRepo().readPage(branchId, pageSize = 10).size)
    }

    @Test
    fun removingTheOccurrenceDeletesItsHistoryInTheSameSave() = runBlocking {
        val (noteId, branchId, lines) = seedAndPrepare()
        repo().saveNote(noteId, lines, extraOpsBuilder = null, childrenBases = null).getOrThrow()
        val entry = lineHistoryRepo().readPage(branchId, pageSize = 10).single()

        // What the editor's reversal writes: the restored occurrence plus its reactivation stamp.
        val restored = seed + " {.reactivated_at: parse_datetime(\"2020-01-01 10:00:00\")}"
        val reversal = lines.single().copy(content = restored, historyChange = HistoryChange(entry, remove = true))
        repo().saveNote(noteId, listOf(reversal), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        waitFor { (readRawNote(noteId)?.get("content") as? String) == restored }
        assertTrue(lineHistoryRepo().readPage(branchId, pageSize = 10).isEmpty())
    }
}
