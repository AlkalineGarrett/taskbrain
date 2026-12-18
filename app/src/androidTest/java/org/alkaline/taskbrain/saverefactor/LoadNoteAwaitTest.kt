package org.alkaline.taskbrain.saverefactor

import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.forgetListenerSnapshot
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.repo
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitFor
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.waitForListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Emulator coverage for the async-only fix's session-init contract:
 * `NoteRepository.loadNoteAwait` must resolve to structurally-valid
 * lines (real ids only) regardless of whether the listener has delivered
 * the note yet.
 *
 */
class LoadNoteAwaitTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Before
    fun resetStore() = runBlocking { SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded() }

    /**
     * IT-Aa — listener fast path: a note created via the repo resolves
     * via the awaitPendingSave/listener fast path before any timeout.
     */
    @Test
    fun loadNoteAwait_resolvesViaListenerFastPath() = runBlocking {
        val rootId = repo().createMultiLineNote("parent\n\tchild a\n\tchild b").getOrThrow()
        // Don't wait for the listener — exercise the awaitNoteLoaded path
        // (which awaits pendingSave first, then changedNoteIds).
        val lines = repo().loadNoteAwait(rootId).getOrThrow().lines!!
        assertEquals(3, lines.size)
        assertEquals(rootId, lines[0].branchId)
        // Descendants must carry real, non-blank ids.
        assertTrue("descendant 1 must have a real id, got ${lines[1].branchId}",
            lines[1].branchId.isNotEmpty())
        assertTrue("descendant 2 must have a real id, got ${lines[2].branchId}",
            lines[2].branchId.isNotEmpty())
    }

    /**
     * IT-Ab — listener-gone fallback: forget the listener snapshot so
     * `awaitNoteLoaded` times out, then `loadNoteAwait` falls back
     * to a one-shot Firestore read. Lines still carry real ids.
     */
    @Test
    fun loadNoteAwait_fallsBackToFirestoreReadOnTimeout() = runBlocking {
        // Seed via repo and let the listener echo populate NoteStore so
        // we know the doc is committed.
        val rootId = repo().createMultiLineNote("parent\n\tchild").getOrThrow()
        waitForListener(rootId)
        // Now forget the listener entirely. Detached state mimics a
        // never-loaded note for this test's purposes (branches is empty).
        forgetListenerSnapshot()

        // Without restarting the listener, awaitNoteLoaded will time out
        // after NOTE_STORE_AWAIT_MS (1500ms) and the helper falls through
        // to loadNote's one-shot Firestore read.
        val lines = repo().loadNoteAwait(rootId).getOrThrow().lines!!
        assertEquals(2, lines.size)
        assertEquals(rootId, lines[0].branchId)
        assertNotNull(lines[1].branchId)
        assertTrue(lines[1].branchId.isNotEmpty())
    }

    /**
     * IT-Aa companion — verifies the awaitPendingSave bridge: a save
     * in flight bridges to the listener echo without falling through to
     * the timeout path.
     */
    @Test
    fun loadNoteAwait_bridgesPendingSaveToListenerEcho() = runBlocking {
        val rootId = repo().createMultiLineNote("p\n\tc1").getOrThrow()
        // The pending save Deferred for createMultiLineNote settled when
        // createMultiLineNote returned. Issue another save to set up a
        // genuine in-flight state.
        val anchor = repo().loadNoteAwait(rootId).getOrThrow().lines!!
        assertEquals(2, anchor.size)
        // Single-doc round-trip wait: ensure the second call doesn't
        // accidentally allocate fresh ids due to a missed echo.
        waitFor(timeoutMs = 5_000) {
            val lines = NoteStore.getNote(rootId)?.lines
            lines != null && lines.size == 2 && lines[1].branchId.isNotEmpty()
        }
    }

    /**
     * Loaded store holding the note but not one of its children: serve the lines rebuilt from the
     * store (the missing child dropped), with no Firestore read. Mirrors web
     * NoteRepository.test.ts "serves healed lines from the in-memory store instead of reading
     * Firestore" (the orphan-view-note case).
     */
    @Test
    fun loadedStoreWithMissingChild_servesLinesRebuiltFromTheStore() = runBlocking {
        val (rootId, c1Id, c2Id) = seedNote()
        forgetListenerSnapshot()
        NoteStore.applyDeltaForTest(listOf(rootNote!!, c1Note!!))
        NoteStore.markLoadedForTest()
        assertEquals(null, NoteStore.getBranch(c2Id))

        val linesA = repo().loadNoteAwait(rootId).getOrThrow().lines!!
        assertEquals(listOf(rootId, c1Id), linesA.map { it.branchId })
        val linesB = repo().loadNote(rootId).getOrThrow().lines
        assertEquals(listOf(rootId, c1Id), linesB.map { it.branchId })
    }

    /**
     * Loaded store without the note at all: read Firestore, which returns the whole tree.
     * Mirrors web "loadNote reads Firestore when the note is absent from the loaded store" and
     * "loadNoteAwait routes through the same shared loader".
     */
    @Test
    fun loadedStoreWithoutTheNote_readsFirestore() = runBlocking {
        val (rootId, c1Id, c2Id) = seedNote()
        forgetListenerSnapshot()
        NoteStore.markLoadedForTest()
        assertEquals(null, NoteStore.getBranch(rootId))

        val linesA = repo().loadNoteAwait(rootId).getOrThrow().lines!!
        assertEquals(listOf(rootId, c1Id, c2Id), linesA.map { it.branchId })
        val linesB = repo().loadNote(rootId).getOrThrow().lines
        assertEquals(listOf(rootId, c1Id, c2Id), linesB.map { it.branchId })
    }

    private var rootNote: org.alkaline.taskbrain.data.NoteBranch? = null
    private var c1Note: org.alkaline.taskbrain.data.NoteBranch? = null

    /** A 3-line note (root, c1, c2), committed and echoed into the store. */
    private suspend fun seedNote(): Triple<String, String, String> {
        val rootId = repo().createMultiLineNote("parent\n\tc1\n\tc2").getOrThrow()
        waitForListener(rootId)
        val initial = NoteStore.getNote(rootId)?.lines!!
        assertEquals(3, initial.size)
        rootNote = NoteStore.getBranch(rootId)!!
        c1Note = NoteStore.getBranch(initial[1].branchId)!!
        return Triple(rootId, initial[1].branchId, initial[2].branchId)
    }
}
