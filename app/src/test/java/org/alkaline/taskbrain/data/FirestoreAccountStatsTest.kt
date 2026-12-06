package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.GeoPoint
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test

class FirestoreAccountStatsTest {
    @Test fun `published Firestore size example`() {
        assertEquals(147L, FirestoreDocumentSize.bytes("users/jeff/tasks/my_task_id", mapOf(
            "type" to "Personal", "done" to false, "priority" to 1, "description" to "Learn Cloud Firestore",
        )))
    }
    @Test fun `UTF8 maps and arrays`() {
        assertEquals(115L, FirestoreDocumentSize.bytes("notes/猫", mapOf(
            "é" to mapOf("x" to "😀"), "list" to listOf(null, true, 2),
        )))
    }
    @Test fun `Firestore typed values`() {
        assertEquals(103L, FirestoreDocumentSize.bytes("a/b", mapOf(
            "t" to Timestamp(0, 0), "g" to GeoPoint(1.0, 2.0), "b" to Blob.fromBytes(ByteArray(3)),
            "v" to FieldValue.vector(doubleArrayOf(1.0, 2.0)),
        )))
    }
    @Test fun `unsupported values fail instead of undercounting`() {
        assertThrows(IllegalStateException::class.java) { FirestoreDocumentSize.bytes("a/b", mapOf("x" to Any())) }
    }

    private fun records() = listOf(
        StoredDocument("users/me/noteStats/n", emptyMap()),
        StoredDocument("users/me/displaySettings/default/contexts/n", emptyMap()),
        StoredDocument("users/me/displaySettings/tablet", emptyMap()),
        StoredDocument("users/me/displaySettings/tablet/contexts/n", emptyMap()),
        StoredDocument("notes/n", mapOf("userId" to "me", "state" to "deleted")),
        StoredDocument("notes/n/directiveResults/a", mapOf("userId" to "me")),
        StoredDocument("notes/n/directiveResults/unstamped", emptyMap()),
        StoredDocument("notes/n/directiveResults/foreign", mapOf("userId" to "other")),
        StoredDocument("notes/gone/directiveResults/a", mapOf("userId" to "me")),
        StoredDocument("lineHistory/gone/occurrences/1", mapOf("userId" to "me")),
        StoredDocument("notes/other", mapOf("userId" to "other")),
        StoredDocument("users/other/noteStats/n", emptyMap()),
        StoredDocument("lineHistory/other/occurrences/1", mapOf("userId" to "other")),
    )
    private fun reader(fail: Boolean = false, userExists: Boolean = false) = object : AccountInventoryReader {
        override suspend fun get(path: String) = if (userExists) StoredDocument(path, emptyMap()) else null
        override suspend fun scan(path: String, owner: String?, group: Boolean, consume: suspend (StoredDocument) -> Unit) {
            if (fail && group) error("permission-denied")
            for (record in records()) {
                val parent = record.path.substringBeforeLast('/')
                if ((if (group) parent.substringAfterLast('/') == path else parent == path) &&
                    (owner == null || record.data["userId"] == owner)) consume(record)
            }
        }
    }
    @Test fun `nested soft-deleted and orphan records counted once excluding absent parents and foreign data`() = runTest {
        assertEquals(9, FirestoreAccountStats.measure(reader(), "me").documentCount)
        assertEquals(10, FirestoreAccountStats.measure(reader(userExists = true), "me").documentCount)
    }
    @Test fun `collection failure never returns partial totals`() = runTest {
        try {
            FirestoreAccountStats.measure(reader(fail = true), "me")
            fail("Should propagate permission failure")
        } catch (e: IllegalStateException) {
            assertEquals("permission-denied", e.message)
        }
    }
    @Test fun `missing account fails before any reads`() = runTest {
        try {
            FirestoreAccountStats.measure(reader(), "")
            fail("Should require an account")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Sign in"))
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `branch cache scans use bounded concurrency and preserve totals`() = runTest {
        var active = 0
        var peak = 0
        val reader = object : AccountInventoryReader {
            override suspend fun get(path: String): StoredDocument? = null
            override suspend fun scan(path: String, owner: String?, group: Boolean, consume: suspend (StoredDocument) -> Unit) {
                if (path == "notes") repeat(64) { consume(StoredDocument("notes/$it", mapOf("userId" to "me"))) }
                else if (path.endsWith("/directiveResults")) {
                    active++
                    peak = maxOf(peak, active)
                    delay(10)
                    active--
                }
            }
        }
        val progress = mutableListOf<String>()
        assertEquals(64, FirestoreAccountStats.measure(reader, "me", progress::add).documentCount)
        assertEquals(16, peak)
        assertEquals(40L, testScheduler.currentTime)
        assertEquals("Checking directive caches: 64 / 64 branches", progress.last())
    }

    @Test fun `request failure preserves Firestore code cause and query context`() = runTest {
        val cause = com.google.firebase.firestore.FirebaseFirestoreException(
            "Missing or insufficient permissions.",
            com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED,
        )
        try {
            inventoryRequest("Collection group: occurrences\nFilter: userId == me") { throw cause }
            fail("Should propagate the request failure")
        } catch (e: IllegalStateException) {
            assertSame(cause, e.cause)
            assertTrue(e.message!!.contains("Collection group: occurrences"))
            assertTrue(e.message!!.contains("PERMISSION_DENIED"))
            assertTrue(e.message!!.contains("Missing or insufficient permissions."))
        }
    }

    // Parity: web FirestoreInventoryReader.test.ts "rejects local pending writes instead of reporting them as stored".
    @Test fun `server reads refuse while local writes are still pending`() = runTest {
        val snapshot = io.mockk.mockk<com.google.firebase.firestore.DocumentSnapshot>(relaxed = true)
        io.mockk.every { snapshot.metadata.hasPendingWrites() } returns true
        val task = io.mockk.mockk<com.google.android.gms.tasks.Task<com.google.firebase.firestore.DocumentSnapshot>>(relaxed = true)
        io.mockk.every { task.addOnSuccessListener(any<com.google.android.gms.tasks.OnSuccessListener<com.google.firebase.firestore.DocumentSnapshot>>()) } returns task
        io.mockk.every { task.isComplete } returns true
        io.mockk.every { task.isCanceled } returns false
        io.mockk.every { task.exception } returns null
        io.mockk.every { task.result } returns snapshot
        val db = io.mockk.mockk<com.google.firebase.firestore.FirebaseFirestore>(relaxed = true)
        io.mockk.every { db.document("users/me").get(com.google.firebase.firestore.Source.SERVER) } returns task
        try {
            FirestoreAccountStats.reader(db) {}.get("users/me")
            fail("Pending writes must not be measured")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("pending"))
        }
    }
}
