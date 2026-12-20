package org.alkaline.taskbrain.data

import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.firebase.firestore.*
import io.mockk.*
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

class DisplaySettingsSyncTest {
    private lateinit var db: FirebaseFirestore
    private lateinit var context: DocumentReference
    private lateinit var transaction: Transaction
    private lateinit var snapshot: DocumentSnapshot
    @Before fun setup() {
        DisplaySettingsStore.clear()
        db = mockk(relaxed = true)
        context = mockk(relaxed = true)
        val users = mockk<CollectionReference>()
        val user = mockk<DocumentReference>()
        val devices = mockk<CollectionReference>()
        val device = mockk<DocumentReference>()
        val contexts = mockk<CollectionReference>()
        every { db.collection("users") } returns users
        every { users.document("user") } returns user
        every { user.collection("displaySettings") } returns devices
        every { devices.document(DEFAULT_DEVICE) } returns device
        every { device.collection("contexts") } returns contexts
        every { contexts.document("N") } returns context
        transaction = mockk(relaxed = true)
        snapshot = mockk(relaxed = true)
        every { snapshot.data } returns emptyMap()
        every { transaction.get(context) } returns snapshot
        every { db.runTransaction<String>(any()) } answers { Tasks.forResult(firstArg<Transaction.Function<String>>().apply(transaction)) }
        every { context.set(any(), any<SetOptions>()) } returns Tasks.forResult(null)
        DisplaySettingsStore.start(db, "user")
    }
    @After fun cleanup() { DisplaySettingsStore.clear() }
    // Parity: web DisplaySettingsStore.test.ts "observes sign-out…" / "rejects stale listener…".
    @Test fun switchingAccountsDropsThePreviousAccountsSettings() = runTest {
        DisplaySettingsStore.set("N", "parent", CollapsibleBand.Future, BandState.Collapsed)
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
        DisplaySettingsStore.start(db, "other")
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
    }
    // Parity: web DisplaySettingsStore.test.ts "records every display-settings write and seed read".
    @Test fun recordsEveryDisplaySettingsWriteAndSeedReadInTheUsageReport() = runTest {
        mockkObject(FirestoreUsage)
        try {
            DisplaySettingsStore.set("N", "parent", CollapsibleBand.Future, BandState.Collapsed)
            verify { FirestoreUsage.recordWrite("displaySettings.set", FirestoreUsage.WriteType.SET) }
            DisplaySettingsStore.seed("N", false)
            verify { FirestoreUsage.recordRead("displaySettings.seed", FirestoreUsage.ReadType.DOC_GET) }
            verify { FirestoreUsage.recordWrite("displaySettings.seed", FirestoreUsage.WriteType.TRANSACTION) }
        } finally { unmockkObject(FirestoreUsage) }
    }
    @Test fun seedsFalseOnceAndDoesNotOverwriteAnExplicitValue() = runTest {
        DisplaySettingsStore.seed("N", false)
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", emptyList(), CollapsibleBand.Completed))
        verify(exactly = 1) { transaction.set(context, mapOf(DISPLAY_DEFAULT to mapOf("completed" to "collapsed")), any<SetOptions>()) }
        DisplaySettingsStore.seed("N", true)
        verify(exactly = 1) { transaction.get(context) }
        DisplaySettingsStore.clear(); DisplaySettingsStore.start(db, "user")
        every { snapshot.data } returns mapOf(DISPLAY_DEFAULT to mapOf("completed" to "expanded"))
        DisplaySettingsStore.seed("N", false)
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", emptyList(), CollapsibleBand.Completed))
        verify(exactly = 1) { transaction.set(any(), any(), any<SetOptions>()) }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun optimisticLeafWriteRetainsPeerBandWhenItFails() = runTest {
        val pending = TaskCompletionSource<Void>()
        every { context.set(mapOf("parent" to mapOf("hidden" to "expanded")), any<SetOptions>()) } returns pending.task
        val first = async { runCatching { DisplaySettingsStore.set("N", "parent", CollapsibleBand.Hidden, BandState.Expanded) } }
        runCurrent()
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Hidden))
        DisplaySettingsStore.set("N", "parent", CollapsibleBand.Future, BandState.Collapsed)
        pending.setException(IllegalStateException("offline"))
        assertTrue(first.await().isFailure)
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Hidden))
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("A", listOf("parent"), CollapsibleBand.Future))
    }
    @Test fun peersShareAContextListenerAndDormantSettingsSurviveUnsubscribe() = runTest {
        val registration = mockk<ListenerRegistration>(relaxed = true)
        every { context.addSnapshotListener(MetadataChanges.INCLUDE, any<EventListener<DocumentSnapshot>>()) } returns registration
        val stop = DisplaySettingsStore.subscribe("N")
        val stopPeer = DisplaySettingsStore.subscribe("N")
        DisplaySettingsStore.set("N", "dormant", CollapsibleBand.Completed, BandState.Collapsed)
        stop()
        verify(exactly = 0) { registration.remove() }
        stopPeer()
        verify(exactly = 1) { registration.remove() }
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("unrelated"), CollapsibleBand.Completed))
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("dormant"), CollapsibleBand.Completed))
        verify(exactly = 1) { context.addSnapshotListener(MetadataChanges.INCLUDE, any<EventListener<DocumentSnapshot>>()) }
    }

    private fun listenerSnapshot(data: Map<String, Any>?, fromCache: Boolean): DocumentSnapshot = mockk(relaxed = true) {
        every { this@mockk.data } returns data
        every { exists() } returns (data != null)
        every { metadata } returns mockk { every { hasPendingWrites() } returns false; every { isFromCache } returns fromCache }
    }

    // Cold start: a snapshot-primed collapse state paints before the listener (which waits behind the hydrate).
    @Test fun snapshotPrimedSettingsServeUntilTheServerAnswersAndOnlyServerDataIsSnapshotted() {
        val listener = slot<EventListener<DocumentSnapshot>>()
        every { context.addSnapshotListener(MetadataChanges.INCLUDE, capture(listener)) } returns mockk(relaxed = true)
        DisplaySettingsStore.clear()
        DisplaySettingsStore.prime("user", "N", mapOf(DEFAULT_DEVICE to mapOf("parent" to mapOf("future" to "collapsed"))))
        DisplaySettingsStore.start(db, "user")
        DisplaySettingsStore.subscribe("N")
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
        assertNull("primed data is never written back as authoritative", DisplaySettingsStore.authoritativeSlices("N"))
        // A cache miss says nothing: the primed state stays.
        listener.captured.onEvent(listenerSnapshot(null, fromCache = true), null)
        assertEquals(BandState.Collapsed, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
        // The server answer replaces it and becomes snapshot-worthy.
        listener.captured.onEvent(listenerSnapshot(mapOf("parent" to mapOf("future" to "expanded")), fromCache = false), null)
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
        assertEquals(mapOf(DEFAULT_DEVICE to mapOf("parent" to mapOf("future" to "expanded"))), DisplaySettingsStore.authoritativeSlices("N"))
        // Once the server has answered, a later prime can't override it.
        DisplaySettingsStore.prime("user", "N", mapOf(DEFAULT_DEVICE to mapOf("parent" to mapOf("future" to "collapsed"))))
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
    }

    @Test fun anotherAccountsPrimedSettingsAreDroppedOnStart() {
        DisplaySettingsStore.clear()
        DisplaySettingsStore.prime("someone-else", "N", mapOf(DEFAULT_DEVICE to mapOf("parent" to mapOf("future" to "collapsed"))))
        DisplaySettingsStore.start(db, "user")
        assertEquals(BandState.Expanded, DisplaySettingsStore.resolve("N", listOf("parent"), CollapsibleBand.Future))
    }
}
