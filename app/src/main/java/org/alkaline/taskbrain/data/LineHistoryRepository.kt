package org.alkaline.taskbrain.data

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.tasks.await

/**
 * One occurrence's history record — the minimal, out-of-tree snapshot a task
 * line writes when it rolls to its next occurrence (of
 * `docs/unified-schedule.md`). Only the queryable essentials are stored.
 */
data class LineHistoryEntry(
    val branchId: String = "",
    /** The occurrence anchor (its due instant) in epoch ms — encodes the doc id and orders paging. */
    val anchorMs: Long = 0L,
    /** The resolution glyph at roll time (`☐`/`☑`/`▣`/`⊘`), or null. */
    val glyph: String? = null,
    /** The occurrence's `.due` value (zone-less ISO wall-clock), or null. */
    val due: String? = null,
    /** The `.resolved_at` timestamp (ISO), or null if the occurrence was never resolved. */
    val resolvedAt: String? = null,
)

/**
 * Out-of-tree, per-[branchId], line-occurrence history. **Never
 * hydrated with the note** — fetched only branch-by-branch, paged. Stored at the
 * TOP LEVEL, keyed by branchId (`lineHistory/{branchId}/occurrences/{occurrenceId}`),
 * parallel to `notes` — history belongs to the line it is a history of, not to a
 * user path. Each occurrence carries a `userId` field so the security rule enforces
 * ownership against the doc (no billed `get()` of the parent note) — see the
 * `lineHistory` rule in `firestore.rules`.
 *
 * Only save batches write history (with the branch advance, through [toDoc]); reversing completion deletes the newest record in the same branch save. This class only reads.
 * Mirrors web `LineHistoryRepository`.
 */
class LineHistoryRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
) {
    private fun occurrencesCollection(branchId: String) =
        db.collection("lineHistory").document(branchId).collection("occurrences")

    /**
     * One page of a branch's history, ordered by anchor ascending. Pass the last
     * page's final [anchorMs][LineHistoryEntry.anchorMs] as [afterAnchorMs] to fetch the next page.
     */
    suspend fun readPage(branchId: String, pageSize: Int, afterAnchorMs: Long? = null, newestFirst: Boolean = false): List<LineHistoryEntry> {
        var q: Query = occurrencesCollection(branchId).orderBy("anchorMs", if (newestFirst) Query.Direction.DESCENDING else Query.Direction.ASCENDING).limit(pageSize.toLong())
        if (afterAnchorMs != null) q = q.startAfter(afterAnchorMs)
        val snap = q.get().await()
        FirestoreUsage.recordRead("LineHistoryRepo.readPage", FirestoreUsage.ReadType.GET_DOCS, snap.size())
        return snap.documents.map { fromDoc(it.data.orEmpty(), branchId) }
    }

    companion object {
        private const val ANCHOR_PAD = 16

        /**
         * The occurrence doc id: the anchor epoch-ms, zero-padded so it is deterministic —
         * same `(branchId, anchor)` → same id → an idempotent append that dedups a re-run.
         * Pages order by the stored `anchorMs` field (automatic single-field index), not by
         * `__name__`: the Firestore emulator rejects descending key scans, which the
         * newest-first ghost read needs.
         */
        fun occurrenceId(anchorMs: Long): String {
            require(anchorMs >= 0) { "anchorMs must be non-negative, got $anchorMs" }
            return anchorMs.toString().padStart(ANCHOR_PAD, '0')
        }

        /*
         * The occurrence codec — the ONE definition of where an occurrence doc lives and what it
         * holds. The save batch writes through it and readPage reads through it. `userId` is a
         * security field (the ownership rule), not part of the domain entry; null fields are
         * omitted. Mirrors web occurrenceRef / occurrenceToDoc / occurrenceFromDoc.
         */
        fun occurrenceRef(db: FirebaseFirestore, branchId: String, anchorMs: Long): DocumentReference =
            db.collection("lineHistory").document(branchId).collection("occurrences").document(occurrenceId(anchorMs))

        fun toDoc(entry: LineHistoryEntry, userId: String): Map<String, Any> = buildMap {
            put("userId", userId)
            put("branchId", entry.branchId)
            put("anchorMs", entry.anchorMs)
            entry.glyph?.let { put("glyph", it) }
            entry.due?.let { put("due", it) }
            entry.resolvedAt?.let { put("resolvedAt", it) }
        }

        fun fromDoc(data: Map<String, Any?>, branchId: String) = LineHistoryEntry(
            branchId = data["branchId"] as? String ?: branchId,
            anchorMs = (data["anchorMs"] as? Number)?.toLong() ?: 0L,
            glyph = data["glyph"] as? String,
            due = data["due"] as? String,
            resolvedAt = data["resolvedAt"] as? String,
        )
    }
}
