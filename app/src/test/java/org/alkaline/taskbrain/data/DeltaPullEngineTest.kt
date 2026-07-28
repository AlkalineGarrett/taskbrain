package org.alkaline.taskbrain.data

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pins the fresh-load timing contract on Android: when the persistent cache
 * holds data, [DeltaPullEngine.ensureLoaded] must complete off the cache
 * hydrate — NOT wait for the network pull. That is what lets
 * `NoteDirectiveManager.loadDirectiveResults` (which awaits the full note list
 * via `NoteStore.ensureLoaded`) execute a view directive at hydrate time
 * instead of lagging the core content by a round-trip. When the cache is
 * empty, ensureLoaded waits for the pull as before.
 */
class DeltaPullEngineTest {

    private data class Rec(val id: String)

    private lateinit var db: FirebaseFirestore
    private lateinit var query: Query

    private fun inMemorySink(): DeltaPullEngine.DeltaPullSink<Rec> {
        val buffer = mutableListOf<Rec>()
        return object : DeltaPullEngine.DeltaPullSink<Rec> {
            override fun applyFullPull(items: List<Rec>) { buffer.clear(); buffer.addAll(items) }
            override fun applyDelta(items: List<Rec>) { buffer.addAll(items) }
            override fun localCount(): Long = buffer.size.toLong()
            override fun raiseSyncWarning(message: String) {}
            override fun clearSyncWarning() {}
        }
    }

    private fun engine() = DeltaPullEngine(
        channel = UserDocSignal.Channel.NOTES,
        tag = "Test",
        collectionRef = { _, _ -> query },
        parse = { Rec("x") },
        updatedAt = { null },
        sink = inMemorySink(),
    )

    private fun snapshot(count: Int): QuerySnapshot {
        val docs = (0 until count).map { mockk<DocumentSnapshot>(relaxed = true) }
        return mockk(relaxed = true) {
            every { isEmpty } returns (count == 0)
            every { documents } returns docs
            every { size() } returns count
        }
    }

    @Before
    fun setup() {
        db = mockk(relaxed = true)
        query = mockk(relaxed = true)
        mockkObject(SignalListener)
        every { SignalListener.attach(any(), any()) } returns Unit
        every { SignalListener.subscribe(any(), any()) } returns { }
        mockkObject(LastSyncStorage)
        // Watermark unset → attach pull is a full pull; keeps the test focused
        // on hydrate-vs-pull ordering, not delta-query construction.
        every { LastSyncStorage.read(any(), any()) } returns com.google.firebase.Timestamp(0, 0)
        every { LastSyncStorage.write(any(), any(), any()) } returns Unit
        every { LastSyncStorage.clear(any(), any()) } returns Unit
    }

    @After
    fun teardown() {
        unmockkObject(SignalListener, LastSyncStorage)
    }

    @Test
    fun `ensureLoaded resolves from hydrate without waiting for the network pull`() = runBlocking {
        every { query.get(Source.CACHE) } returns Tasks.forResult(snapshot(2))
        // Full-pull get() never completes — if ensureLoaded waited on it, the
        // withTimeout below would fire. It must resolve off the hydrate.
        every { query.get() } returns TaskCompletionSource<QuerySnapshot>().task

        val e = engine()
        e.start(db, "uid")

        withTimeout(3000) { e.ensureLoaded() }
        assertTrue(e.isLoaded())
    }

    @Test
    fun `empty cache waits for the network pull`() = runBlocking {
        every { query.get(Source.CACHE) } returns Tasks.forResult(snapshot(0)) // empty cache
        every { query.get() } returns Tasks.forResult(snapshot(3))             // pull has data

        val e = engine()
        e.start(db, "uid")

        withTimeout(3000) { e.ensureLoaded() }
        assertTrue(e.isLoaded())
    }
}
