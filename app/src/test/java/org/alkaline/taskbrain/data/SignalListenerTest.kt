package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.*
import io.mockk.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.assertEquals

class SignalListenerTest {
    private val db = mockk<FirebaseFirestore>()
    private val users = mockk<CollectionReference>()
    private val document = mockk<DocumentReference>()
    private val registration = mockk<ListenerRegistration>(relaxed = true)
    private val listener = slot<EventListener<DocumentSnapshot>>()
    private val notes = UserDocSignal.Channel.NOTES
    private val alarms = UserDocSignal.Channel.ALARMS

    @Before fun setUp() {
        SignalListener.clear()
        every { db.collection("users") } returns users
        every { users.document(any()) } returns document
        every { document.addSnapshotListener(capture(listener)) } returns registration
        SignalListener.attach(db, "user")
    }
    @After fun tearDown() = SignalListener.clear()

    private fun emit(note: Timestamp? = null, alarm: Timestamp? = null, pending: Boolean = false, cached: Boolean = false) {
        val snapshot = mockk<DocumentSnapshot>()
        every { snapshot.metadata } returns mockk {
            every { hasPendingWrites() } returns pending
            every { isFromCache } returns cached
        }
        every { snapshot.getTimestamp(notes.fieldName) } returns note
        every { snapshot.getTimestamp(alarms.fieldName) } returns alarm
        listener.captured.onEvent(snapshot, null)
    }

    @Test fun `attach is idempotent and clear permits another user`() {
        SignalListener.attach(db, "user")
        verify(exactly = 1) { document.addSnapshotListener(any<EventListener<DocumentSnapshot>>()) }
        SignalListener.clear()
        SignalListener.clear()
        verify(exactly = 1) { registration.remove() }
        SignalListener.attach(db, "other")
        verify { users.document("other") }
    }

    @Test fun `channels deduplicate by timestamp value including nanoseconds`() {
        var n = 0; var a = 0
        SignalListener.subscribe(notes) { n++ }
        SignalListener.subscribe(alarms) { a++ }
        emit(Timestamp(1, 0), Timestamp(2, 0))
        emit(Timestamp(1, 0), Timestamp(2, 0))
        assertEquals(1, n); assertEquals(1, a)
        emit(Timestamp(1, 1), Timestamp(2, 0))
        assertEquals(2, n); assertEquals(1, a)
        emit(Timestamp(1, 1), Timestamp(3, 0))
        assertEquals(2, n); assertEquals(2, a)
    }

    @Test fun `pending echo does not swallow server confirmation`() {
        var calls = 0
        SignalListener.subscribe(notes) { calls++ }
        emit(Timestamp(1, 0), pending = true)
        assertEquals(0, calls)
        emit(Timestamp(1, 0))
        assertEquals(1, calls)
    }

    @Test fun `cached signal fires once across server confirmation`() {
        var calls = 0
        SignalListener.subscribe(notes) { calls++ }
        emit(Timestamp(1, 0), cached = true)
        emit(Timestamp(1, 0))
        assertEquals(1, calls)
    }

    @Test fun `initial absence is ignored but signal removal fires once`() {
        var calls = 0
        SignalListener.subscribe(notes) { calls++ }
        emit()
        assertEquals(0, calls)
        emit(Timestamp(1, 0))
        emit()
        emit()
        assertEquals(2, calls)
    }

    @Test fun `subscribe is not retroactive and unsubscribe stops delivery`() {
        emit(Timestamp(1, 0))
        var calls = 0
        val unsubscribe = SignalListener.subscribe(notes) { calls++ }
        emit(Timestamp(1, 0))
        assertEquals(0, calls)
        emit(Timestamp(2, 0))
        unsubscribe()
        emit(Timestamp(3, 0))
        assertEquals(1, calls)
    }

    @Test fun `sign out clears subscribers and remembered signal values`() {
        var old = 0; var current = 0
        SignalListener.subscribe(notes) { old++ }
        emit(Timestamp(1, 0))
        SignalListener.clear()
        SignalListener.attach(db, "other")
        SignalListener.subscribe(notes) { current++ }
        emit(Timestamp(1, 0))
        assertEquals(1, old); assertEquals(1, current)
    }

    @Test fun `subscriber failure does not block others and new subscriptions wait for next signal`() {
        var healthy = 0; var late = 0
        SignalListener.subscribe(notes) {
            SignalListener.subscribe(notes) { late++ }
            error("subscriber failed")
        }
        SignalListener.subscribe(notes) { healthy++ }
        emit(Timestamp(1, 0))
        assertEquals(1, healthy); assertEquals(0, late)
        emit(Timestamp(2, 0))
        assertEquals(2, healthy); assertEquals(1, late)
    }

    @Test fun `null snapshots and listener errors do not fire callbacks`() {
        var calls = 0
        SignalListener.subscribe(notes) { calls++ }
        listener.captured.onEvent(null, null)
        listener.captured.onEvent(null, FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED))
        assertEquals(0, calls)
        emit(Timestamp(1, 0))
        assertEquals(1, calls)
    }
}
