package org.alkaline.taskbrain.data

import com.google.firebase.firestore.AggregateQuery
import com.google.firebase.firestore.AggregateQuerySnapshot
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.google.firebase.firestore.WriteBatch
import kotlinx.coroutines.tasks.await
import org.alkaline.taskbrain.data.FirestoreUsage.ReadType
import org.alkaline.taskbrain.data.FirestoreUsage.WriteType

/*
 * The ONLY place that performs Firestore I/O. Each function records the operation in the usage
 * report (docs/firestore-efficiency.md) as part of doing it (writes once they succeed), so a read
 * or write can't be added without being counted. `label` is the report's operation name.
 * FirestoreIoGuardTest fails if any other source file awaits, commits, listens or runs a
 * transaction against Firestore itself. Mirrors web `data/firestoreIo.ts`.
 */

/** A query. Bills at least one read even when empty (Firestore's minimum); cache reads are free. */
suspend fun Query.getRecorded(label: String, source: Source = Source.DEFAULT, type: ReadType? = null): QuerySnapshot {
    val snap = (if (source == Source.DEFAULT) get() else get(source)).await()
    val cache = source == Source.CACHE
    FirestoreUsage.recordRead(label, type ?: if (cache) ReadType.HYDRATE_CACHED else ReadType.GET_DOCS,
        if (cache) snap.size() else maxOf(1, snap.size()))
    return snap
}

suspend fun DocumentReference.getRecorded(label: String, source: Source = Source.DEFAULT): DocumentSnapshot {
    val snap = (if (source == Source.DEFAULT) get() else get(source)).await()
    FirestoreUsage.recordRead(label, ReadType.DOC_GET, 1)
    return snap
}

/** count() aggregation: about one billed read. */
suspend fun AggregateQuery.getRecorded(label: String): AggregateQuerySnapshot {
    val snap = get(AggregateSource.SERVER).await()
    FirestoreUsage.recordRead(label, ReadType.COUNT_AGGREGATION, 1)
    return snap
}

suspend fun DocumentReference.setRecorded(label: String, data: Any, options: SetOptions? = null) {
    (if (options != null) set(data, options) else set(data)).await()
    FirestoreUsage.recordWrite(label, WriteType.SET, 1)
}

suspend fun DocumentReference.updateRecorded(label: String, data: Map<String, Any?>) {
    update(data).await()
    FirestoreUsage.recordWrite(label, WriteType.UPDATE, 1)
}

suspend fun DocumentReference.updateRecorded(label: String, field: String, value: Any?, vararg moreFieldsAndValues: Any?) {
    update(field, value, *moreFieldsAndValues).await()
    FirestoreUsage.recordWrite(label, WriteType.UPDATE, 1)
}

suspend fun DocumentReference.deleteRecorded(label: String) {
    delete().await()
    FirestoreUsage.recordWrite(label, WriteType.DELETE, 1)
}

suspend fun CollectionReference.addRecorded(label: String, data: Any): DocumentReference {
    val ref = add(data).await()
    FirestoreUsage.recordWrite(label, WriteType.SET, 1)
    return ref
}

/** Commit a batch of [opCount] operations. */
suspend fun WriteBatch.commitRecorded(label: String, opCount: Int) {
    commit().await()
    FirestoreUsage.recordWrite(label, WriteType.BATCH_COMMIT, opCount)
}

/**
 * A transaction: each [RecordedTransaction.get] inside it is recorded as a read, and a commit that
 * wrote anything as one transaction write (a read-only transaction writes nothing).
 */
suspend fun <R> FirebaseFirestore.runTransactionRecorded(label: String, body: (RecordedTransaction) -> R): R {
    var wrote = false
    val result = runTransaction { tx ->
        val recorded = RecordedTransaction(tx, label)
        body(recorded).also { wrote = recorded.wrote }
    }.await()
    if (wrote) FirestoreUsage.recordWrite(label, WriteType.TRANSACTION, 1)
    return result
}

class RecordedTransaction internal constructor(private val tx: Transaction, private val label: String) {
    internal var wrote = false
        private set

    fun get(ref: DocumentReference): DocumentSnapshot =
        tx.get(ref).also { FirestoreUsage.recordRead(label, ReadType.DOC_GET, 1) }

    fun set(ref: DocumentReference, data: Any, options: SetOptions? = null): RecordedTransaction {
        wrote = true
        if (options != null) tx.set(ref, data, options) else tx.set(ref, data)
        return this
    }

    fun update(ref: DocumentReference, data: Map<String, Any?>): RecordedTransaction {
        wrote = true
        tx.update(ref, data)
        return this
    }

    fun delete(ref: DocumentReference): RecordedTransaction {
        wrote = true
        tx.delete(ref)
        return this
    }
}

/**
 * How a listener snapshot is billed: the first one is the initial load; a snapshot carrying our
 * own pending writes is a local echo; otherwise cached vs fresh by its metadata. Initial loads
 * count every doc; later snapshots count the changed docs.
 */
private fun classify(pendingWrites: Boolean, fromCache: Boolean, initial: Boolean): ReadType = when {
    pendingWrites && !initial -> ReadType.LISTENER_LOCAL_ECHO
    fromCache -> if (initial) ReadType.LISTENER_INITIAL_CACHED else ReadType.LISTENER_UPDATE_CACHED
    else -> if (initial) ReadType.LISTENER_INITIAL_FRESH else ReadType.LISTENER_UPDATE_FRESH
}

fun Query.addSnapshotListenerRecorded(
    label: String,
    metadataChanges: MetadataChanges = MetadataChanges.EXCLUDE,
    listener: (QuerySnapshot?, FirebaseFirestoreException?) -> Unit,
): ListenerRegistration {
    var initial = true
    val recording = EventListener<QuerySnapshot> { snapshot, error ->
        if (snapshot != null) {
            val type = classify(snapshot.metadata.hasPendingWrites(), snapshot.metadata.isFromCache, initial)
            FirestoreUsage.recordRead(label, type, if (initial) snapshot.size() else snapshot.documentChanges.size)
            initial = false
        }
        listener(snapshot, error)
    }
    return LiveListeners.track(label, if (metadataChanges == MetadataChanges.EXCLUDE) addSnapshotListener(recording) else addSnapshotListener(metadataChanges, recording))
}

fun DocumentReference.addSnapshotListenerRecorded(
    label: String,
    metadataChanges: MetadataChanges = MetadataChanges.EXCLUDE,
    listener: (DocumentSnapshot?, FirebaseFirestoreException?) -> Unit,
): ListenerRegistration {
    var initial = true
    val recording = EventListener<DocumentSnapshot> { snapshot, error ->
        if (snapshot != null) {
            FirestoreUsage.recordRead(label, classify(snapshot.metadata.hasPendingWrites(), snapshot.metadata.isFromCache, initial), 1)
            initial = false
        }
        listener(snapshot, error)
    }
    return LiveListeners.track(label, if (metadataChanges == MetadataChanges.EXCLUDE) addSnapshotListener(recording) else addSnapshotListener(metadataChanges, recording))
}

/**
 * Every listener attached through FirestoreIo, until it is removed. Lets sign-out (and tests)
 * check that nothing is still listening under the previous account's credentials.
 */
object LiveListeners {
    private val live = java.util.concurrent.ConcurrentHashMap<ListenerRegistration, String>()

    /** Labels of listeners attached and not yet removed. */
    fun labels(): List<String> = live.values.sorted()

    internal fun track(label: String, registration: ListenerRegistration): ListenerRegistration {
        val tracked = object : ListenerRegistration {
            override fun remove() {
                live.remove(this)
                registration.remove()
            }
        }
        live[tracked] = label
        return tracked
    }
}
