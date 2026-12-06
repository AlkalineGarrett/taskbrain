package org.alkaline.taskbrain.data

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LineHistoryRepositoryTest {

    private val userId = "u1"
    private lateinit var db: FirebaseFirestore
    private lateinit var occurrences: CollectionReference
    private lateinit var repo: LineHistoryRepository

    @Before
    fun setUp() {
        db = mockk(relaxed = true)
        occurrences = mockk(relaxed = true)

        // Top-level: lineHistory/{branchId}/occurrences
        val historyCol = mockk<CollectionReference>(relaxed = true)
        val branchDoc = mockk<DocumentReference>(relaxed = true)
        every { db.collection("lineHistory") } returns historyCol
        every { historyCol.document(any()) } returns branchDoc
        every { branchDoc.collection("occurrences") } returns occurrences

        repo = LineHistoryRepository(db)
    }

    @Test
    fun `occurrenceId is deterministic, zero-padded, and anchor-sortable`() {
        assertEquals(LineHistoryRepository.occurrenceId(1000), LineHistoryRepository.occurrenceId(1000)) // deterministic → dedup
        assertEquals(16, LineHistoryRepository.occurrenceId(1000).length) // zero-padded fixed width
        assertTrue(LineHistoryRepository.occurrenceId(2) < LineHistoryRepository.occurrenceId(10)) // sorts by anchor
        assertEquals("0000000000000000", LineHistoryRepository.occurrenceId(0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `occurrenceId rejects a negative anchor`() {
        LineHistoryRepository.occurrenceId(-1)
    }

    // Parity: web LineHistoryRepository.test 'occurrence codec'.
    @Test
    fun `codec stamps userId and omits null fields, and decoding restores the entry`() {
        val entry = LineHistoryEntry("b1", 1_700_000_000_000L, glyph = "☐", due = "2026-04-15T17:00:00", resolvedAt = null)
        val data = LineHistoryRepository.toDoc(entry, userId)
        assertEquals(
            mapOf("userId" to userId, "branchId" to "b1", "anchorMs" to 1_700_000_000_000L, "glyph" to "☐", "due" to "2026-04-15T17:00:00"),
            data,
        )
        assertEquals(entry, LineHistoryRepository.fromDoc(data, "b1"))
    }

    @Test
    fun `readPage maps entries and adds a startAfter cursor only past the first page`() = runTest {
        val q = mockk<Query>(relaxed = true)
        val snap = mockk<QuerySnapshot>(relaxed = true)
        every { occurrences.orderBy("anchorMs", any<Query.Direction>()) } returns q
        every { q.limit(any()) } returns q
        every { q.startAfter(*anyVararg()) } returns q
        every { q.get() } returns Tasks.forResult(snap)
        val d1 = mockk<DocumentSnapshot> { every { data } returns LineHistoryRepository.toDoc(LineHistoryEntry("b1", 1000L, "☑", "D1", "R1"), userId) }
        val d2 = mockk<DocumentSnapshot> { every { data } returns LineHistoryRepository.toDoc(LineHistoryEntry("b1", 2000L, "☐", "D2", null), userId) }
        every { snap.documents } returns listOf(d1, d2)
        every { snap.size() } returns 2

        val page = repo.readPage("b1", 50)
        assertEquals(
            listOf(LineHistoryEntry("b1", 1000L, "☑", "D1", "R1"), LineHistoryEntry("b1", 2000L, "☐", "D2", null)),
            page,
        )
        verify(exactly = 0) { q.startAfter(*anyVararg()) }

        repo.readPage("b1", 50, 2000L)
        verify { q.startAfter(2000L) }
    }
    @Test fun `implicit view requests the newest occurrence only`() = runTest {
        val query = mockk<Query>(relaxed = true)
        val snapshot = mockk<QuerySnapshot> { every { documents } returns emptyList(); every { size() } returns 0 }
        every { occurrences.orderBy("anchorMs", Query.Direction.DESCENDING) } returns query
        every { query.limit(1) } returns query
        every { query.get() } returns Tasks.forResult(snapshot)
        assertTrue(repo.readPage("b1", 1, newestFirst = true).isEmpty())
        verify { occurrences.orderBy("anchorMs", Query.Direction.DESCENDING); query.limit(1) }
    }

}
