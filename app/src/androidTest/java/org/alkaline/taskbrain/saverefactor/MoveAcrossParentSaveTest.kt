package org.alkaline.taskbrain.saverefactor

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.readRawNote
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.repo
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitForListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 6 characterization (save layer). Pins the reparent-on-save behavior that
 * `docs/archive/hierarchical-storage-audit.md` flagged (pre-flip) as "works by
 * accident via tab preservation + save re-derivation — no explicit test." Phase 6
 * has since moved depth onto a structural `parentBranchId`; this test guards that
 * the Firestore shape (parentNoteId / containedNotes) is preserved through it.
 *
 * Cross-platform mirror: the move case in
 * web/src/__tests__/data/NoteRepository.test.ts ("moving a line across a parent
 * boundary reparents it on save").
 */
@RunWith(AndroidJUnit4::class)
class MoveAcrossParentSaveTest {

    companion object {
        private const val TAG = "MoveAcrossParent"

        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    @Test
    fun movingChildAcrossParentBoundary_reparentsOnSave() = runBlocking {
        // Tree: Root -> [p1, p2]; p1 -> [ch]; p2 -> [].
        val rootId = repo().createMultiLineNote("Root\n\tp1\n\t\tch\n\tp2").getOrThrow()
        waitForListener(rootId)
        val p1Id = NoteStore.getBranch(rootId)!!.children[0]
        val p2Id = NoteStore.getBranch(rootId)!!.children[1]
        val chId = NoteStore.getBranch(p1Id)!!.children.single()

        // Editor state after moving 'ch' from under p1 to under p2: the line
        // order becomes Root, p1, p2, ch — with ch keeping its two-tab indent,
        // so it now nests under p2.
        repo().saveNote(
            rootId,
            listOf(
                NoteLine("Root", rootId),
                NoteLine("\tp1", p1Id),
                NoteLine("\tp2", p2Id),
                NoteLine("\t\tch", chId),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf(
                rootId to listOf(p1Id, p2Id),
                p1Id to listOf(chId),
                p2Id to emptyList(),
            ),
        ).getOrThrow()

        val chParent = readRawNote(chId)!!["parentNoteId"]
        @Suppress("UNCHECKED_CAST")
        val p1Children = readRawNote(p1Id)!!["containedNotes"] as? List<String> ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val p2Children = readRawNote(p2Id)!!["containedNotes"] as? List<String> ?: emptyList()
        Log.i(TAG, "after move save: ch.parent=$chParent p1.children=$p1Children p2.children=$p2Children " +
            "(root=$rootId p1=$p1Id p2=$p2Id ch=$chId)")

        assertEquals("ch should be reparented to p2", p2Id, chParent)
        assertFalse("p1 should no longer list ch", p1Children.contains(chId))
        assertTrue("p2 should now list ch", p2Children.contains(chId))
    }
}
