package org.alkaline.taskbrain.data

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.alkaline.taskbrain.data.RecentTabsRepository.Companion.MAX_STORED

/**
 * Repository for managing recent tabs in Firestore.
 * Tabs are stored under `/users/{userId}/openTabs/{noteId}`.
 *
 * Reads are served from a listener-backed StateFlow: the first call lazily
 * attaches a snapshot listener to the user's `openTabs` subcollection, and
 * subsequent calls return cached data without a Firestore round-trip.
 * Per-note-open reads (formerly `enforceTabLimit`'s `.get()`) now consult
 * the cached state instead of hitting the server.
 *
 * Writes go directly to Firestore — the listener echoes the change back
 * into the cache so optimistic UI and persisted state stay in sync.
 *
 * Call [clear] on logout to detach the listener and drop cached tabs.
 */
class RecentTabsRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private val cacheLock = Any()
    private val _cachedTabs = MutableStateFlow<List<RecentTab>>(emptyList())

    // Persist the local tab-cache mirror off the main thread — the Firestore
    // snapshot listener fires on the main thread, and file IO shouldn't ride it.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The full shared history (capped at [MAX_STORED]). Observe to react to
     * both this device's writes (echoed locally — see [ensureListenerAttached])
     * and other devices' writes once the server confirms them.
     */
    val cachedTabs: StateFlow<List<RecentTab>> = _cachedTabs.asStateFlow()

    private var listener: ListenerRegistration? = null
    private var loadDeferred: CompletableDeferred<Unit>? = null

    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User not signed in")

    private fun openTabsCollection(userId: String) =
        db.collection("users").document(userId).collection("openTabs")

    private fun tabRef(userId: String, noteId: String): DocumentReference =
        openTabsCollection(userId).document(noteId)

    /**
     * Lazily attach the snapshot listener for the current user's openTabs
     * subcollection. Idempotent — subsequent calls are no-ops once attached.
     */
    private fun ensureListenerAttached(): CompletableDeferred<Unit> {
        synchronized(cacheLock) {
            loadDeferred?.let { if (listener != null) return it }
            val userId = auth.currentUser?.uid
                ?: throw IllegalStateException("User not signed in")

            val deferred = loadDeferred ?: CompletableDeferred<Unit>().also { loadDeferred = it }
            if (listener != null) return deferred

            // Seed the bar from the on-disk cache so it paints immediately on
            // cold start instead of waiting for the Firestore listener (which is
            // queued behind NoteStore's hydrate on the SDK worker). We do NOT
            // complete `deferred` here — mutation paths (enforceTabLimit,
            // removeTabsNotIn) await it and must act on real Firestore data, not
            // this provisional seed. Only the reactive `cachedTabs` observers
            // (the bar) see it; the listener overwrites it on first delivery.
            if (_cachedTabs.value.isEmpty()) {
                val seeded = RecentTabsLocalCache.load(userId)
                if (seeded.isNotEmpty()) _cachedTabs.value = seeded
            }

            // No `.limit(MAX_STORED)` here: the cache holds the full openTabs
            // list so [enforceTabLimit] can compute trim deletes from memory
            // instead of hitting Firestore on every tab open.
            listener = openTabsCollection(userId)
                .orderBy("lastAccessedAt", Query.Direction.DESCENDING)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        val stack = error.stackTraceToString()
                        Log.e(
                            TAG,
                            "[openTabs listener failed] userId=$userId — recent tabs " +
                                "won't refresh until next sign-in. The cached list will " +
                                "remain at the last successful snapshot.\n$stack",
                            error,
                        )
                        NoteStore.raiseWarning(
                            "Recent-tabs sync failed. Tab list may be stale until you " +
                            "restart the app. Check logcat tag '$TAG' for full diagnostic."
                        )
                        if (!deferred.isCompleted) deferred.complete(Unit)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val firstAlreadyDelivered = deferred.isCompleted
                    val isLocalEcho = firstAlreadyDelivered && snapshot.metadata.hasPendingWrites()
                    val fromCache = snapshot.metadata.isFromCache
                    val type = when {
                        !firstAlreadyDelivered && fromCache -> FirestoreUsage.ReadType.LISTENER_INITIAL_CACHED
                        !firstAlreadyDelivered -> FirestoreUsage.ReadType.LISTENER_INITIAL_FRESH
                        isLocalEcho -> FirestoreUsage.ReadType.LISTENER_LOCAL_ECHO
                        fromCache -> FirestoreUsage.ReadType.LISTENER_UPDATE_CACHED
                        else -> FirestoreUsage.ReadType.LISTENER_UPDATE_FRESH
                    }
                    val docCount = if (firstAlreadyDelivered) snapshot.documentChanges.size else snapshot.size()
                    FirestoreUsage.recordRead("RecentTabsRepo.listener", type, docCount)
                    // Process local-echo snapshots too: subscribers (the bar's
                    // ViewModel) need the cache to reflect this device's own
                    // writes immediately, not just other devices' confirmed
                    // writes — otherwise dedup checks and cross-device removal
                    // both lag a server roundtrip.
                    val tabs = snapshot.documents.mapNotNull { doc ->
                        try {
                            doc.toObject(RecentTab::class.java)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error parsing tab", e)
                            null
                        }
                    }
                    _cachedTabs.value = tabs
                    // Mirror Firestore truth to disk (off the main thread — the
                    // listener runs on it) so the next cold start can seed the bar
                    // instantly. See the seed in ensureListenerAttached.
                    val toPersist = tabs.take(MAX_STORED)
                    ioScope.launch { RecentTabsLocalCache.save(userId, toPersist) }
                    if (!deferred.isCompleted) deferred.complete(Unit)
                }
            return deferred
        }
    }

    /**
     * Detach the listener and drop cached tabs. Intended for logout cleanup;
     * not currently wired to any signOut flow (a future improvement).
     */
    fun clear() {
        synchronized(cacheLock) {
            listener?.remove()
            listener = null
            loadDeferred = null
            _cachedTabs.value = emptyList()
            ioScope.coroutineContext.cancelChildren()
        }
    }

    /**
     * Adds or updates a tab. If more than [MAX_STORED] exist after adding,
     * removes the oldest. Uses the noteId as document ID for easy upsert.
     */
    suspend fun addOrUpdateTab(noteId: String, displayText: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            val data = mapOf(
                "noteId" to noteId,
                "displayText" to displayText,
                "lastAccessedAt" to FieldValue.serverTimestamp()
            )
            tabRef(userId, noteId).set(data).await()
            FirestoreUsage.recordWrite("addOrUpdateTab", FirestoreUsage.WriteType.SET)
            enforceTabLimit(userId)
            Log.d(TAG, "Tab added/updated: $noteId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error adding/updating tab", it) }

    /**
     * Gets all open tabs ordered by lastAccessedAt descending (most recent first).
     * Served from the listener cache; lazily attaches on first call.
     */
    suspend fun getOpenTabs(): Result<List<RecentTab>> = runCatching {
        ensureListenerAttached().await()
        _cachedTabs.value.take(MAX_STORED)
    }.onFailure { Log.e(TAG, "Error getting open tabs", it) }

    /**
     * Removes a tab (user closes it with X button).
     */
    suspend fun removeTab(noteId: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            tabRef(userId, noteId).delete().await()
            FirestoreUsage.recordWrite("removeTab", FirestoreUsage.WriteType.DELETE)
            Log.d(TAG, "Tab removed: $noteId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error removing tab", it) }

    /**
     * Updates just the display text for a tab (e.g., after note content changes).
     */
    suspend fun updateTabDisplayText(noteId: String, displayText: String): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            tabRef(userId, noteId).update("displayText", displayText).await()
            FirestoreUsage.recordWrite("updateTabDisplayText", FirestoreUsage.WriteType.UPDATE)
            Log.d(TAG, "Tab display text updated: $noteId")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error updating tab display text", it) }

    /**
     * Removes tabs for notes that no longer exist (cleanup stale tabs).
     * Reads from the listener cache; if the cache hasn't loaded yet, awaits
     * the first snapshot before computing the delete set.
     */
    suspend fun removeTabsNotIn(validNoteIds: Set<String>): Result<Unit> = runCatching {
        withContext(Dispatchers.IO) {
            val userId = requireUserId()
            ensureListenerAttached().await()
            val staleTabs = _cachedTabs.value.filter { it.noteId !in validNoteIds }
            if (staleTabs.isEmpty()) return@withContext
            val batch = db.batch()
            for (tab in staleTabs) {
                batch.delete(tabRef(userId, tab.noteId))
            }
            batch.commit().await()
            FirestoreUsage.recordWrite("removeTabsNotIn", FirestoreUsage.WriteType.BATCH_COMMIT, staleTabs.size)
            Log.d(TAG, "Removed ${staleTabs.size} stale tabs")
            Unit
        }
    }.onFailure { Log.e(TAG, "Error removing stale tabs", it) }

    /**
     * Enforces the maximum tab limit by removing the oldest tabs. Reads from
     * the listener cache (no Firestore read per tab open). Awaits the first
     * snapshot so the count reflects writes from other devices that the local
     * client has seen at least once.
     */
    private suspend fun enforceTabLimit(userId: String) {
        ensureListenerAttached().await()
        val all = _cachedTabs.value
        if (all.size <= MAX_STORED) return
        val toRemove = all.drop(MAX_STORED)
        val batch = db.batch()
        for (tab in toRemove) {
            batch.delete(tabRef(userId, tab.noteId))
        }
        batch.commit().await()
        FirestoreUsage.recordWrite("enforceTabLimit", FirestoreUsage.WriteType.BATCH_COMMIT, toRemove.size)
        Log.d(TAG, "Enforced tab limit, removed ${toRemove.size} old tabs")
    }

    companion object {
        private const val TAG = "RecentTabsRepository"

        /**
         * The shared list holds twice the displayed count so a deletion still
         * leaves a full row of 5 to fall back on. The display cap (5) lives in
         * [TabState].
         */
        const val MAX_STORED = 10
    }
}
