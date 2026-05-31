package org.alkaline.taskbrain.saverefactor

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.UserDocSignal
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.writeAsOtherClient

/**
 * Shared helpers for the save-refactor emulator test suite. Built on top
 * of `EmulatorTestSupport`; adds direct-write helpers (to simulate a
 * second client without spinning up a second `FirebaseApp`), raw-doc
 * reads, and a generic `waitFor` predicate poller.
 */
internal object SaveRefactorTestSupport {

    fun firestore(): FirebaseFirestore = FirebaseFirestore.getInstance()
    fun repo(): NoteRepository =
        NoteRepository(FirebaseFirestore.getInstance(), FirebaseAuth.getInstance())

    /**
     * Reset NoteStore for a fresh emulator-backed test: clear the in-memory
     * mirror and pending-cuts, re-attach the listener, then wait for the
     * first pull to mark the store loaded.
     *
     * Saves that run before the listener's first snapshot trip
     * [NoteStore.NoteStoreNotLoadedException]. The race is invisible in
     * isolation (start()'s attach-pull completes before the test reads),
     * but flakes when the test runs in the full suite because the ordering
     * shifts exactly when the new pull lands. Call from each @Before:
     *
     *     @Before fun resetStore() = runBlocking {
     *         SaveRefactorTestSupport.resetNoteStoreAndAwaitLoaded()
     *     }
     */
    suspend fun resetNoteStoreAndAwaitLoaded() {
        NoteStore.clear()
        NoteStore.clearPendingCutsForTest()
        NoteStore.start(
            firestore(),
            FirebaseAuth.getInstance().currentUser!!.uid,
        )
        withTimeout(10_000) { NoteStore.ensureLoaded() }
    }

    /**
     * Read a note doc directly from Firestore, bypassing NoteStore. Used
     * for "what's actually on the wire" assertions where local mirrors
     * may not yet reflect the listener echo.
     */
    suspend fun readRawNote(noteId: String): Map<String, Any?>? {
        val snap = firestore().collection("notes").document(noteId).get().await()
        return if (snap.exists()) snap.data else null
    }

    /**
     * Poll until [predicate] returns true or [timeoutMs] elapses. Used by
     * the data-layer tests where the Compose `waitUntil` rule isn't
     * available.
     */
    suspend fun waitFor(
        // 10s matches the suite-wide ceiling (EmulatorTestSupport.DEFAULT_WAIT_MS).
        // 5s was the outlier and timed out under full-suite emulator contention
        // even when the awaited postcondition was correct. Still a poll — returns
        // the instant the predicate holds — so the larger ceiling never slows the
        // happy path, it only tolerates a loaded device.
        timeoutMs: Long = 10_000,
        intervalMs: Long = 50,
        predicate: suspend () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(intervalMs)
        }
    }

    /** Wait until NoteStore's in-memory mirror has [noteId]. */
    suspend fun waitForListener(noteId: String, timeoutMs: Long = 10_000) {
        waitFor(timeoutMs) { NoteStore.getBranch(noteId) != null }
    }

    /**
     * Bump the NOTES signal for the currently-signed-in user. Tests that do
     * raw Firestore writes (`firestore().collection("notes").document(X).set/update(...)`)
     * must call this afterwards to nudge `DeltaPullEngine` — otherwise the
     * local NoteStore won't see the change until the next once-per-session
     * count() check. Production write paths (NoteRepository.*) handle this
     * automatically; tests that bypass NoteRepository do not.
     */
    suspend fun bumpNotesSignalAsCurrentUser() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
            ?: error("bumpNotesSignalAsCurrentUser: no signed-in user")
        UserDocSignal.bump(firestore(), uid, UserDocSignal.Channel.NOTES).join()
    }

    /**
     * Write a note doc directly via [FirebaseFirestore], bypassing
     * `NoteRepository.planSave`. Use this to simulate concurrent clients
     * in merge tests.
     *
     * Also bumps `UserDocSignal.Channel.NOTES` because production write paths
     * (NoteRepository, etc.) bump the signal after every successful commit so
     * the `DeltaPullEngine` triggers a pull. Without the bump here, NoteStore
     * would only catch this write on the next once-per-session count() check,
     * and `waitForNoteInStore` would time out.
     */
    suspend fun writeAsOtherClient(
        noteId: String,
        userId: String,
        content: String,
        parentId: String? = null,
        rootId: String? = null,
        children: List<String> = emptyList(),
        state: String? = null,
    ) {
        val data = HashMap<String, Any?>().apply {
            put("userId", userId)
            put("content", content)
            put("parentNoteId", parentId)
            put("rootNoteId", rootId)
            put("containedNotes", children)
            if (state != null) put("state", state)
            put("createdAt", FieldValue.serverTimestamp())
            put("updatedAt", FieldValue.serverTimestamp())
        }
        firestore().collection("notes").document(noteId).set(data).await()
        UserDocSignal.bump(firestore(), userId, UserDocSignal.Channel.NOTES).join()
    }

    /**
     * Append [childId] to [parentId]'s `children` directly via
     * Firestore.update. Pairs with [writeAsOtherClient] when the test
     * needs to simulate "second client added a child to an existing
     * parent". Bumps the notes signal for the same reason
     * [writeAsOtherClient] does.
     */
    suspend fun otherClientAppendChild(parentId: String, childId: String) {
        firestore().collection("notes").document(parentId).update(
            mapOf(
                "containedNotes" to FieldValue.arrayUnion(childId),
                "updatedAt" to FieldValue.serverTimestamp(),
            ),
        ).await()
        val uid = FirebaseAuth.getInstance().currentUser?.uid
            ?: error("otherClientAppendChild: no signed-in user to bump signal for")
        UserDocSignal.bump(firestore(), uid, UserDocSignal.Channel.NOTES).join()
    }

    /**
     * Detach the live listener and clear NoteStore so the next
     * `loadNoteAwait` exercises the listener-gap path. Tests that
     * want the listener back must call `NoteStore.start(...)` themselves.
     */
    fun forgetListenerSnapshot() {
        NoteStore.clear()
    }
}
