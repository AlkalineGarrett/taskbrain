package org.alkaline.taskbrain.data

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verifyOrder
import kotlinx.coroutines.test.runTest
import org.alkaline.taskbrain.data.FirestoreUsage.ReadType
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Parity: web firestoreIo.test.ts 'firestoreIo billing rules'. */
class FirestoreIoTest {
    @Before fun setUp() {
        mockkObject(FirestoreUsage)
        every { FirestoreUsage.recordRead(any(), any(), any()) } just Runs
    }
    @After fun tearDown() = unmockkObject(FirestoreUsage)

    private fun snapshot(size: Int, pending: Boolean = false, cache: Boolean = false, changes: Int = size) = mockk<QuerySnapshot> {
        every { size() } returns size
        every { metadata.hasPendingWrites() } returns pending
        every { metadata.isFromCache } returns cache
        every { documentChanges } returns List(changes) { mockk() }
    }

    @Test fun `a server query bills at least one read and a cache read bills what it returned`() = runTest {
        val q = mockk<Query>()
        every { q.get() } returns Tasks.forResult(snapshot(0))
        every { q.get(Source.CACHE) } returns Tasks.forResult(snapshot(0))
        q.getRecorded("q")
        q.getRecorded("h", Source.CACHE)
        verifyOrder {
            FirestoreUsage.recordRead("q", ReadType.GET_DOCS, 1)
            FirestoreUsage.recordRead("h", ReadType.HYDRATE_CACHED, 0)
        }
    }

    @Test fun `listener snapshots classify as initial load, local echo, then cached and fresh changes`() {
        val q = mockk<Query>()
        val listener = slot<EventListener<QuerySnapshot>>()
        every { q.addSnapshotListener(capture(listener)) } returns mockk()
        q.addSnapshotListenerRecorded("l") { _, _ -> }
        listener.captured.onEvent(snapshot(3, cache = true), null)
        listener.captured.onEvent(snapshot(3, pending = true, changes = 1), null)
        listener.captured.onEvent(snapshot(3, cache = true, changes = 2), null)
        listener.captured.onEvent(snapshot(3, changes = 1), null)
        verifyOrder {
            FirestoreUsage.recordRead("l", ReadType.LISTENER_INITIAL_CACHED, 3)
            FirestoreUsage.recordRead("l", ReadType.LISTENER_LOCAL_ECHO, 1)
            FirestoreUsage.recordRead("l", ReadType.LISTENER_UPDATE_CACHED, 2)
            FirestoreUsage.recordRead("l", ReadType.LISTENER_UPDATE_FRESH, 1)
        }
    }
}
