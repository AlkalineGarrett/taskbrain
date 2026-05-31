package org.alkaline.taskbrain.saverefactor

import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.readRawNote
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.repo
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitForListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * IT-5d — view directive that returns multiple notes; cut the last line
 * of one embedded note and paste at the top of another, then saveAll.
 *
 * Exercises the intersection of:
 *  - Phase 5 cross-note cut/paste identity (cut-delete reclaim).
 *  - Phase 2 atomic multi-note save (saveNotes packs the source,
 *    destination, and host all in one batch).
 *  - Async-only fix's `ensureSessionsForNotes` populating sessions for
 *    each viewed note (we simulate the post-population state directly
 *    rather than driving the Composable).
 *
 * The test bypasses the InlineEditState / Composable layer and drives
 * `saveNotes` directly with the SaveItems the editor would
 * produce after the user's cut+paste+saveAll.
 */
class ViewDirectiveCutPasteTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    @Test
    fun cutFromBottomOfOneEmbeddedNote_pasteAtTopOfAnother_saveAll() = runBlocking {
        // Three viewed notes A, B, C. Each has two child lines.
        val aId = repo().createMultiLineNote("A\n\ta1\n\ta2").getOrThrow()
        val bId = repo().createMultiLineNote("B\n\tb1\n\tb2").getOrThrow()
        val cId = repo().createMultiLineNote("C\n\tc1\n\tc2").getOrThrow()
        waitForListener(aId); waitForListener(bId); waitForListener(cId)

        val aLines = repo().loadNoteAwait(aId).getOrThrow().lines!!
        val cLines = repo().loadNoteAwait(cId).getOrThrow().lines!!
        // a2 is the bottom of A; c1 is the top child of C.
        val a2Id = aLines[2].branchId
        val c1Id = cLines[1].branchId
        val c2Id = cLines[2].branchId
        val a1Id = aLines[1].branchId

        // User cuts a2 from A's session. The editor records the cut and
        // a2 vanishes from A's tracked lines.
        NoteStore.recordCut(a2Id, "a2")

        // User pastes a2 at the top of C's session, above c1. The cut
        // buffer's tryReclaim returns a2Id, so C's tracked lines get a2
        // as the first child (its real id, NOT a sentinel).
        val cLinesAfterPaste = listOf(
            NoteLine("C", cId),
            NoteLine("\ta2", a2Id),
            NoteLine("\tc1", c1Id),
            NoteLine("\tc2", c2Id),
        )
        val aLinesAfterCut = listOf(
            NoteLine("A", aId),
            NoteLine("\ta1", a1Id),
        )

        // saveAll: source A + destination C in one batch. B is unedited
        // and stays out of the batch (matches CurrentNoteViewModel.saveAll
        // which only includes dirty sessions).
        repo().saveNotes(listOf(
            NoteRepository.SaveItem(
                noteId = aId,
                trackedLines = aLinesAfterCut,
                childrenBases = mapOf(aId to listOf(a1Id, a2Id)),
            ),
            NoteRepository.SaveItem(
                noteId = cId,
                trackedLines = cLinesAfterPaste,
                childrenBases = mapOf(cId to listOf(c1Id, c2Id)),
            ),
        )).getOrThrow()

        // — Wire-state assertions —
        // a2 is reparented under C with state=null (revive).
        val rawA2 = readRawNote(a2Id)!!
        assertEquals(cId, rawA2["parentNoteId"])
        assertEquals(cId, rawA2["rootNoteId"])
        assertNull(
            "a2 must NOT be soft-deleted post-paste (got state=${rawA2["state"]})",
            rawA2["state"],
        )

        // A's children loses a2; C's gains it at the top.
        @Suppress("UNCHECKED_CAST")
        val aContained = readRawNote(aId)!!["containedNotes"] as List<String>
        assertEquals(listOf(a1Id), aContained)
        @Suppress("UNCHECKED_CAST")
        val cContained = readRawNote(cId)!!["containedNotes"] as List<String>
        assertEquals(listOf(a2Id, c1Id, c2Id), cContained)

        // The reconstructed view (`loadNoteAwait`) reads NoteStore, which only
        // reflects the reparent once the snapshot listener delivers a2's new
        // parent and A's/C's updated children. The raw-doc reads above are
        // direct Firestore gets (already current); this barrier waits for the
        // echo so reconstruction doesn't still pull a2 under A — the flake
        // `expected:<[A, a1]> but was:<[A, a1, a2]>`.
        SaveRefactorTestSupport.waitFor {
            NoteStore.getBranch(a2Id)?.parentId == cId &&
                NoteStore.getBranch(aId)?.children == listOf(a1Id) &&
                NoteStore.getBranch(cId)?.children == listOf(a2Id, c1Id, c2Id)
        }

        // Reload via the same path the editor uses. Reconstruction returns
        // line content without indent tabs (the editor adds them at render
        // time based on tree depth) — assert on the stripped form.
        val aReloaded = repo().loadNoteAwait(aId).getOrThrow().lines!!
        assertEquals(listOf("A", "a1"), aReloaded.map { it.content })
        val cReloaded = repo().loadNoteAwait(cId).getOrThrow().lines!!
        assertEquals(listOf("C", "a2", "c1", "c2"), cReloaded.map { it.content })
        assertEquals(a2Id, cReloaded[1].branchId)

        // B is unedited — confirm we didn't touch it.
        val bReloaded = repo().loadNoteAwait(bId).getOrThrow().lines!!
        assertEquals(listOf("B", "b1", "b2"), bReloaded.map { it.content })

        // pendingCuts is drained on commit (CutDeleteOps.committedCutIds).
        assertTrue(
            "pending cuts must be drained after commit, got ${NoteStore.getPendingCuts()}",
            NoteStore.getPendingCuts().isEmpty(),
        )
    }
}
