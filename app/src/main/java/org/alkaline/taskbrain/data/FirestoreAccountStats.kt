package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.GeoPoint
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.VectorValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.Date

/** Firestore document sizing, excluding indexes and backups. */
object FirestoreDocumentSize {
    private fun stringBytes(value: String) = value.toByteArray(Charsets.UTF_8).size.toLong() + 1
    private fun nameBytes(path: String) = 16 + path.split('/').sumOf(::stringBytes)
    private fun mapBytes(data: Map<*, *>): Long = 32 + data.entries.sumOf { (key, value) ->
        require(key is String) { "Firestore field names must be strings" }
        stringBytes(key) + valueBytes(value)
    }
    private fun valueBytes(value: Any?): Long = when (value) {
        null, is Boolean -> 1L
        is Number, is Timestamp, is Date -> 8L
        is String -> stringBytes(value)
        is Blob -> value.toBytes().size.toLong()
        is GeoPoint -> 16L
        is DocumentReference -> nameBytes(value.path)
        is VectorValue -> value.toArray().size * 8L
        is List<*> -> value.sumOf(::valueBytes)
        is Map<*, *> -> mapBytes(value)
        else -> error("Unsupported Firestore value: $value")
    }
    fun bytes(path: String, data: Map<String, Any?>): Long = nameBytes(path) + mapBytes(data)
}

data class StoredDocument(val path: String, val data: Map<String, Any?>)
data class AccountStats(val documentCount: Int, val documentBytes: Long, val measuredAt: Long)

interface AccountInventoryReader {
    suspend fun get(path: String): StoredDocument?
    suspend fun scan(path: String, owner: String? = null, group: Boolean = false, consume: suspend (StoredDocument) -> Unit)
}

object FirestoreAccountStats {
    // Keep in sync with the web registry and docs/firestore-account-stats.md.
    val userCollections = listOf(
        "alarms", "recurringAlarms", "schedules", "scheduleExecutions",
        "openTabs", "searchHistory", "noteStats", "displaySettings",
    )

    suspend fun measure(reader: AccountInventoryReader, uid: String, onProgress: (String) -> Unit = {}): AccountStats {
        require(uid.isNotEmpty()) { "Sign in to calculate account storage." }
        val seen = mutableSetOf<String>()
        var bytes = 0L
        fun add(record: StoredDocument) {
            synchronized(seen) {
                if (seen.add(record.path)) bytes += FirestoreDocumentSize.bytes(record.path, record.data)
            }
        }
        val userPath = "users/$uid"
        onProgress("Reading account data…")
        reader.get(userPath)?.let(::add)
        // Contexts exist even when their default device parent document does not.
        val devices = mutableSetOf("default")
        for (name in userCollections) {
            reader.scan("$userPath/$name") {
                add(it)
                if (name == "displaySettings") devices.add(it.path.substringAfterLast('/'))
            }
        }
        for (device in devices) reader.scan("$userPath/displaySettings/$device/contexts", consume = ::add)
        // Validate group permissions/indexes before the expensive per-branch sweep.
        for (group in listOf("occurrences", "directiveResults")) {
            onProgress("Reading $group…")
            reader.scan(group, uid, true, ::add)
        }
        val notes = mutableListOf<String>()
        onProgress("Reading notes…")
        reader.scan("notes", uid) {
            add(it)
            notes.add(it.path)
            if (notes.size % 500 == 0) onProgress("Reading notes: ${notes.size} branches…")
        }
        val next = AtomicInteger()
        val completed = AtomicInteger()
        onProgress("Checking directive caches: 0 / ${notes.size} branches")
        // A bounded worker pool preserves unstamped caches without serial network latency.
        coroutineScope {
            repeat(minOf(16, notes.size)) {
                launch {
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= notes.size) break
                        reader.scan("${notes[index]}/directiveResults") {
                            if (it.data["userId"] == null || it.data["userId"] == uid) add(it)
                        }
                        onProgress("Checking directive caches: ${completed.incrementAndGet()} / ${notes.size} branches")
                    }
                }
            }
        }
        return AccountStats(seen.size, bytes, System.currentTimeMillis())
    }

    fun reader(db: FirebaseFirestore, checkAccount: () -> Unit) = object : AccountInventoryReader {
        override suspend fun get(path: String): StoredDocument? {
            checkAccount()
            val snapshot = inventoryRequest("Document get: $path") {
                db.document(path).get(Source.SERVER).addOnSuccessListener {
                    FirestoreUsage.recordRead("accountStats.document", FirestoreUsage.ReadType.DOC_GET)
                }.await()
            }
            checkAccount()
            check(!snapshot.metadata.hasPendingWrites()) { "Save synchronization is still pending. Try again after it finishes." }
            return snapshot.data?.let { StoredDocument(path, it) }
        }
        override suspend fun scan(path: String, owner: String?, group: Boolean, consume: suspend (StoredDocument) -> Unit) {
            var base: Query = if (group) db.collectionGroup(path) else db.collection(path)
            if (owner != null) base = base.whereEqualTo("userId", owner)
            base = base.orderBy(FieldPath.documentId()).limit(500)
            var pageQuery = base
            var cursorPath = "(first page)"
            while (true) {
                checkAccount()
                val details = listOf(
                    "${if (group) "Collection group" else "Collection"}: $path",
                    "Filter: ${if (owner != null) "userId == $owner" else "(none)"}",
                    "Order: document ID ascending; limit: 500",
                    "Start after: $cursorPath",
                ).joinToString("\n")
                val page = inventoryRequest(details) {
                    pageQuery.get(Source.SERVER).addOnSuccessListener {
                        FirestoreUsage.recordRead("accountStats.scan", FirestoreUsage.ReadType.GET_DOCS, maxOf(1, it.size()))
                    }.await()
                }
                checkAccount()
                check(!page.metadata.hasPendingWrites()) { "Save synchronization is still pending. Try again after it finishes." }
                for (snapshot in page.documents) consume(StoredDocument(snapshot.reference.path, requireNotNull(snapshot.data)))
                if (page.size() < 500) return
                cursorPath = page.documents.last().reference.path
                pageQuery = base.startAfter(page.documents.last())
            }
        }
    }
}

internal suspend fun <T : Any> inventoryRequest(details: String, request: suspend () -> T): T {
    try {
        return withTimeoutOrNull(30_000) { request() }
            ?: error("Firestore did not respond within 30 seconds. Check your connection and try again.")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val code = (e as? FirebaseFirestoreException)?.code?.name ?: "(none)"
        throw IllegalStateException("$details\nFirestore code: $code\n${e.javaClass.simpleName}: ${e.message}", e)
    }
}
