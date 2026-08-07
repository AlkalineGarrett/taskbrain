package org.alkaline.taskbrain.dsl.directives

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.QuerySnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Pins the local-first fix: a directive result the acting client just saved is
 * visible to [DirectiveResultRepository.getResult] IMMEDIATELY — the cache honors
 * its own write, with NO server-confirmed listener echo (the listener even skips
 * the local pending-writes echo, so without the optimistic update the read would
 * be stale until Firestore round-trips). See the local-first principle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DirectiveResultRepositoryTest {

    private lateinit var resultsCol: CollectionReference
    private lateinit var repo: DirectiveResultRepository
    private lateinit var listenerSlot: CapturingListener

    /** Holds the captured snapshot listener so tests control when (if ever) an echo fires. */
    private class CapturingListener {
        var listener: EventListener<QuerySnapshot>? = null
    }

    @Before
    fun setUp() {
        val db = mockk<FirebaseFirestore>(relaxed = true)
        val auth = mockk<FirebaseAuth> {
            every { currentUser } returns mockk { every { uid } returns "u1" }
        }
        val notesCol = mockk<CollectionReference>()
        val noteDoc = mockk<DocumentReference>()
        resultsCol = mockk()
        val resultDoc = mockk<DocumentReference>()
        every { db.collection("notes") } returns notesCol
        every { notesCol.document(any()) } returns noteDoc
        every { noteDoc.collection("directiveResults") } returns resultsCol
        every { resultsCol.document(any()) } returns resultDoc
        every { resultDoc.set(any()) } returns Tasks.forResult(null)
        every { resultDoc.update("collapsed", any()) } returns Tasks.forResult(null)

        // The first getResult attaches a listener; deliver ONE empty snapshot so the
        // ready-deferred completes, then never fire again (no server echo in these tests).
        val emptySnap = mockk<QuerySnapshot> {
            every { documents } returns emptyList()
            every { metadata } returns mockk {
                every { hasPendingWrites() } returns false
                every { isFromCache } returns false
            }
            every { size() } returns 0
            every { documentChanges } returns emptyList()
        }
        listenerSlot = CapturingListener()
        val slot = slot<EventListener<QuerySnapshot>>()
        every { resultsCol.addSnapshotListener(capture(slot)) } answers {
            listenerSlot.listener = slot.captured
            slot.captured.onEvent(emptySnap, null)
            mockk<ListenerRegistration>(relaxed = true)
        }

        repo = DirectiveResultRepository(db, auth)
    }

    @Test
    fun `saveResult is visible to getResult with no server echo`() = runTest {
        // Cache starts empty (only the empty snapshot delivered).
        assertNull(repo.getResult("note1", "h1").getOrThrow())

        val result = DirectiveResult(result = mapOf("type" to "number", "value" to 42.0), collapsed = false)
        repo.saveResult("note1", "h1", result).getOrThrow()

        // No further snapshot fired — the acting client still sees its own write.
        assertEquals(result, repo.getResult("note1", "h1").getOrThrow())
        assertEquals(mapOf("h1" to result), repo.getResults("note1").getOrThrow())
    }

    @Test
    fun `updateCollapsed is visible immediately`() = runTest {
        // Attach the listener first, as note-load does (getResults), so the
        // optimistic writes below aren't wiped by the initial snapshot.
        repo.getResults("note1").getOrThrow()
        val result = DirectiveResult(result = mapOf("type" to "number", "value" to 1.0), collapsed = true)
        repo.saveResult("note1", "h1", result).getOrThrow()

        repo.updateCollapsed("note1", "h1", collapsed = false).getOrThrow()

        assertEquals(false, repo.getResult("note1", "h1").getOrThrow()?.collapsed)
    }
}
