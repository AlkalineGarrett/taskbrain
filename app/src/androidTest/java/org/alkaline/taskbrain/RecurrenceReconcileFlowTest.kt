package org.alkaline.taskbrain

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.data.LineHistoryEntry
import org.alkaline.taskbrain.data.LineHistoryRepository
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport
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
 * Emulator end-to-end for the Phase-6 recurring-task cycle (`docs/unified-schedule.md`):
 * a completed (`☑`) recurring line whose next occurrence has passed is advanced by the
 * note-open reconcile — the reset line persists AND the finished occurrence lands in the
 * out-of-tree line-history store. This is the payoff milestone, and it exercises the real
 * Firestore path the unit tests can't: the `lineHistory` security rule, the deterministic
 * `occurrenceId` dedup, and the save/reload round-trip.
 *
 * Scope: the DATA path the reconcile drives (`reconcileCompletedOccurrence` → history
 * append → save). The Compose/React load-effect that *triggers* reconcile is out of scope
 * (needs on-device UI verification); it is thin glue over exactly what runs here.
 */
class RecurrenceReconcileFlowTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    private fun lineHistoryRepo() =
        LineHistoryRepository(FirebaseFirestore.getInstance(), FirebaseAuth.getInstance())

    /** A completed after:3d task whose next occurrence (resolved_at + 3d = 2020-01-04 10:00) is long past now. */
    private val seed =
        "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2020-01-01 09:00\")} {.resolved_at: parse_datetime(\"2020-01-01 10:00\")}"

    /** Create the [seed] note, wait for the listener, and return its id + the loaded single line. */
    private suspend fun seedRecurringNote(): Pair<String, NoteLine> {
        val noteId = repo().createMultiLineNote(seed).getOrThrow()
        waitForListener(noteId)
        return noteId to repo().loadNoteAwait(noteId).getOrThrow().lines!!.single()
    }

    @Test
    fun completedRecurringLineAdvancesAndAppendsHistory() = runBlocking {
        val (noteId, loadedLine) = seedRecurringNote()
        val branchId = loadedLine.branchId

        val rollover = requireNotNull(
            RecurrenceBookkeeping.reconcileCompletedOccurrence(loadedLine.content, System.currentTimeMillis(), "UTC"),
        ) { "expected the completed recurring line to advance" }

        // Append the finished occurrence — real Firestore write, gated by the `lineHistory` rule.
        lineHistoryRepo().append(
            LineHistoryEntry(branchId, rollover.anchorMs, rollover.glyph, rollover.dueIso, rollover.resolvedAtIso),
        )
        // Persist the reset line (same branchId — the line rewrites in place).
        repo().saveNote(noteId, listOf(NoteLine(rollover.newLineText, branchId)), extraOpsBuilder = null, childrenBases = null)
            .getOrThrow()

        // The note advanced ON THE WIRE (loadNoteAwait/NoteStore can lag the listener echo,
        // so assert the raw doc's persisted selfLine, polling until the save propagates).
        waitFor { (readRawNote(noteId)?.get("content") as? String)?.startsWith("☐ ") == true }
        val advanced = readRawNote(noteId)!!["content"] as String
        assertTrue("advanced line is unchecked: $advanced", advanced.startsWith("☐ "))
        assertTrue("due advanced: $advanced", advanced.contains("{.due: parse_datetime(\"2020-01-04 10:00:00\")}"))
        assertFalse("resolved_at cleared: $advanced", advanced.contains("resolved_at"))

        // The finished occurrence is queryable in line-history with the recorded fields.
        val history = lineHistoryRepo().readPage(branchId, pageSize = 10)
        assertEquals(1, history.size)
        with(history.single()) {
            assertEquals(branchId, this.branchId)
            assertEquals(rollover.anchorMs, anchorMs)
            assertEquals("☑", glyph)
            assertEquals("2020-01-01T09:00:00", due)
            assertEquals("2020-01-01T10:00:00", resolvedAt)
        }
    }

    @Test
    fun reAppendingTheSameOccurrenceDedups() = runBlocking {
        val branchId = seedRecurringNote().second.branchId

        val entry = LineHistoryEntry(branchId, anchorMs = 1_577_869_200_000L, glyph = "☑", due = "2020-01-01T09:00:00", resolvedAt = "2020-01-01T10:00:00")
        // A re-run of reconcile (e.g. the save echo re-firing the load effect) must not
        // duplicate history — the deterministic occurrenceId targets the same doc.
        lineHistoryRepo().append(entry)
        lineHistoryRepo().append(entry)

        assertEquals(1, lineHistoryRepo().readPage(branchId, pageSize = 10).size)
    }
}
