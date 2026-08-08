package org.alkaline.taskbrain.saverefactor

import android.util.Log
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.readRawNote
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.repo
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitForListener
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * Ground-truth probe for the "delete-doesn't-slurp-children" question. It's the
 * evidence behind `docs/archive/hopper-roadmap.md`'s "out of scope" statement: deleting a
 * parent line *promotes* its children (they reparent up to root on save) rather
 * than *orphaning* them in Firestore — a semantic gap, not data corruption.
 * (Background: `docs/archive/hierarchical-storage-audit.md`.)
 *
 * Scenario: a note R with descendant P (depth 1) and grandchild C (depth 2).
 * Simulate the editor state AFTER the user selection-deletes ONLY the parent
 * line P: the surviving tracked lines are [R, C] and C keeps its original
 * two-tab prefix (the editor does not auto-dedent it). Save and inspect what
 * happened to C on the wire.
 *
 * The three competing hypotheses and how this test distinguishes them:
 *   - CASCADE  : C.state == "deleted"            (children deleted with parent)
 *   - ORPHAN   : C.state == null, C.parent == P  (children left pointing at a deleted parent)
 *   - PROMOTION: C.state == null, C.parent == R  (children reparented up; survive)
 */
@RunWith(AndroidJUnit4::class)
class NonLeafDeleteBehaviorTest {

    companion object {
        private const val TAG = "NonLeafDelete"

        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    @Test
    fun deletingNonLeafParent_promotesChildren_doesNotOrphanOrCascade() = runBlocking {
        val rootId = repo().createMultiLineNote("R\n\tP\n\t\tC").getOrThrow()
        waitForListener(rootId)
        val pId = NoteStore.getBranch(rootId)!!.children.single()
        val cId = NoteStore.getBranch(pId)!!.children.single()

        // Editor state after selection-deleting only line P:
        // surviving tracked lines are [R, C]; C keeps its two-tab prefix.
        repo().saveNote(
            rootId,
            listOf(
                NoteLine("R", rootId),
                NoteLine("\t\tC", cId),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf(
                rootId to listOf(pId),
                pId to listOf(cId),
            ),
        ).getOrThrow()

        val pState = readRawNote(pId)?.get("state")
        val cRaw = readRawNote(cId)!!
        val cState = cRaw["state"]
        val cParent = cRaw["parentNoteId"]
        Log.i(TAG, "after delete-P save: P.state=$pState  C.state=$cState  C.parent=$cParent (root=$rootId, P=$pId)")

        // The parent itself is soft-deleted regardless of hypothesis.
        org.junit.Assert.assertEquals(
            "parent P should be soft-deleted", "deleted", pState,
        )

        // C must survive (rules out CASCADE) ...
        org.junit.Assert.assertNull(
            "child C was soft-deleted (CASCADE) — it should survive a parent delete", cState,
        )
        // ... and be reparented to the root (rules out ORPHAN; confirms PROMOTION).
        org.junit.Assert.assertEquals(
            "child C still points at the deleted parent (ORPHAN). Expected promotion to root.",
            rootId, cParent,
        )
    }
}
