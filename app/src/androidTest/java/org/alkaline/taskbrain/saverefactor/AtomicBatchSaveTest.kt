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
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Phase 2 atomic batched multi-note save.
 *
 * IT-2a — saveNotes commits all docs in one batch.
 */
class AtomicBatchSaveTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    /**
     * IT-2a — two notes saved together commit through one batch and all
     * docs reach the wire. Atomicity is a property of Firestore's
     * `WriteBatch.commit()`; observing it from doc contents is no longer
     * possible since we don't stamp a per-batch opId, so the test instead
     * verifies every planned write landed.
     */
    @Test
    fun saveNotes_commitsAllDocsInOneBatch() = runBlocking {
        val rId1 = repo().createMultiLineNote("r1\n\tchild1").getOrThrow()
        val rId2 = repo().createMultiLineNote("r2\n\tchild2").getOrThrow()
        waitForListener(rId1); waitForListener(rId2)
        val c1 = NoteStore.getBranch(rId1)!!.children.single()
        val c2 = NoteStore.getBranch(rId2)!!.children.single()

        // Edit both root content AND child content so every doc is written
        // (skip-detection skips unchanged docs).
        repo().saveNotes(listOf(
            NoteRepository.SaveItem(
                noteId = rId1,
                trackedLines = listOf(NoteLine("r1-edited", rId1), NoteLine("\tchild1-edited", c1)),
                childrenBases = mapOf(rId1 to listOf(c1)),
            ),
            NoteRepository.SaveItem(
                noteId = rId2,
                trackedLines = listOf(NoteLine("r2-edited", rId2), NoteLine("\tchild2-edited", c2)),
                childrenBases = mapOf(rId2 to listOf(c2)),
            ),
        )).getOrThrow()

        assertEquals("r1-edited", readRawNote(rId1)!!["content"])
        assertEquals("r2-edited", readRawNote(rId2)!!["content"])
        assertEquals("child1-edited", readRawNote(c1)!!["content"])
        assertEquals("child2-edited", readRawNote(c2)!!["content"])
    }
}
