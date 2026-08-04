package org.alkaline.taskbrain.data

import android.util.Log
import org.alkaline.taskbrain.BuildConfig
import org.alkaline.taskbrain.ui.currentnote.isStructuralParentOracleEnabled
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Repository for managing composable notes in Firestore.
 *
 * Notes form a tree: parentId points to immediate parent, rootId enables
 * single-query loading of all descendants. Indentation is derived from tree depth
 * (no tabs stored in Firestore content).
 */
class NoteRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private val notesCollection get() = db.collection("notes")

    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User not signed in")

    /**
     * Wraps an IO-bound operation in `runCatching` + `withContext(IO)` and logs
     * any failure with the given operation name. Mirrors the web NoteRepository's
     * `logged()` helper.
     */
    private suspend fun <T> ioLogged(
        op: String,
        block: suspend CoroutineScope.() -> T,
    ): Result<T> = runCatching {
        withContext(Dispatchers.IO, block)
    }.onFailure { Log.e(TAG, "$op failed", it) }

    private fun noteRef(noteId: String): DocumentReference = notesCollection.document(noteId)

    private fun newNoteRef(): DocumentReference = notesCollection.document()

    /**
     * Mints a fresh note doc id client-side, no Firestore write. Used by the
     * copy-line-reference UI to resolve a sentinel head id to a real id at
     * copy time, so the clipboard never contains a sentinel that would
     * dangle if the user pastes before the originating line saves.
     */
    fun allocateNewBranchId(): String = newNoteRef().id

    /**
     * Hard guard for ops that read descendants from NoteStore. Throws a
     * [NoteStore.NoteStoreNotLoadedException] (Throwable auto-captures the
     * stack) when violated; [ioLogged] then logs the failure with `Log.e` and
     * the message propagates to the caller via [Result.failure] — the
     * ViewModel's [UnifiedSaveStatus.PartialError] / [LoadStatus.Error] paths
     * surface it to the user.
     */
    private fun assertNoteStoreLoaded(operation: String, noteId: String) {
        if (NoteStore.isLoaded()) return
        throw NoteStore.NoteStoreNotLoadedException(operation, noteId)
    }

    /**
     * Soft guard: detect the brief race window where a note's [children]
     * declares children whose docs haven't arrived in the listener's snapshot
     * yet. Save would proceed with an incomplete descendant set, so we warn the
     * user (banner via [NoteStore.raiseWarning]) and log a full diagnostic with
     * stack to logcat for debugging.
     */
    private fun warnIfDescendantsLikelyStale(operation: String, noteId: String) {
        val rawNote = NoteStore.getBranch(noteId) ?: return
        val declared = rawNote.children
        if (declared.isEmpty()) return

        val missing = declared.filter { NoteStore.getBranch(it) == null }
        if (missing.isEmpty()) return

        val sample = missing.take(5).joinToString(", ")
        val ellipsis = if (missing.size > 5) ", ... (+${missing.size - 5} more)" else ""
        val stack = Throwable("warnIfDescendantsLikelyStale callsite").stackTraceToString()
        Log.w(
            TAG,
            "[NoteStore stale] $operation(noteId=$noteId): note declares " +
                "${declared.size} child note(s) but ${missing.size} are not in " +
                "the local store yet: [$sample$ellipsis]. The descendant set used " +
                "for soft-delete tracking may be incomplete; if any of these were " +
                "removed in this save, their old docs will remain active until " +
                "the next save after the listener catches up.\n$stack"
        )
        NoteStore.raiseWarning(
            "Note has ${missing.size} child note(s) not yet visible in the local " +
                "store; recent edits may not be fully synced. " +
                "Check logcat tag '$TAG' for full diagnostic."
        )
    }

    private fun baseNoteData(userId: String, content: String) = hashMapOf(
        "userId" to userId,
        "content" to content,
        "updatedAt" to FieldValue.serverTimestamp()
    )

    private fun newNoteData(userId: String, content: String, parentId: String? = null): HashMap<String, Any?> =
        hashMapOf(
            "userId" to userId,
            "content" to content,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
            "parentNoteId" to parentId
        )

    // ── Load operations ─────────────────────────────────────────────────

    data class NoteLoadResult(
        val lines: List<NoteLine>,
        val isDeleted: Boolean,
        val showCompleted: Boolean,
    )

    /**
     * Shared load path for [loadNoteAwait] and [loadNote].
     * Awaits [NoteStore.awaitNoteLoaded] (which walks the full
     * `children` tree); on miss or timeout, falls through to a
     * one-shot Firestore read that bypasses NoteStore so an in-flight
     * partial tree can't poison the load.
     *
     * Orphan-bearing notes pay one extra `DOC_GET` per session-init
     * until the next save heals `children`. Tag:
     * `FirestoreUsage.recordRead("loadNoteFullyAwait.firestoreOneShot")`.
     */
    private suspend fun loadNoteFullyAwait(noteId: String): Note {
        // NB: requireUserId() is deferred to the Firestore fallback below, not
        // called here — the in-memory store-serve path needs no auth token, so a
        // note can be served during the optimistic pre-auth cache hydrate.

        if (!NoteStore.isLoaded()) {
            withTimeoutOrNull(NOTE_STORE_AWAIT_MS) { NoteStore.ensureLoaded() }
        }

        // Serve from the in-memory store whenever it holds the note. Only wait
        // (briefly) when the branch isn't present yet — a just-referenced id may
        // be arriving via a concurrent delta; a complete tree is served
        // immediately.
        if (NoteStore.isLoaded()) {
            if (NoteStore.getBranch(noteId) == null) {
                NoteStore.awaitNoteLoaded(noteId, LOADED_TREE_AWAIT_MS)
            }
            val rawNote = NoteStore.getBranch(noteId)
            if (rawNote != null) {
                val storeNote = NoteStore.getNote(noteId)
                if (storeNote?.lines != null) return storeNote
                // Reconstruction healed (lines null) or noteId isn't a top-level
                // root, so getNote() can't hand us per-line data. Reconstruct the
                // healed lines from the in-memory branch tree rather than
                // re-reading Firestore: once isLoaded(), branches is the
                // authoritative full-pull data, so this yields the same result
                // the one-shot below would — without the network round-trip. This
                // was the recurring per-load cost paid by every orphan-bearing
                // note referenced by a view directive.
                val healed = NoteStore.reconstructLinesFromCache(noteId)
                if (!healed.isNullOrEmpty()) {
                    return branchToNote(rawNote, healed)
                }
            }
        }

        // The note isn't in the local cache — the only path that needs the
        // network, and thus a real authenticated uid.
        val userId = requireUserId()
        val document = noteRef(noteId).get().await()
        FirestoreUsage.recordRead("loadNoteFullyAwait.firestoreOneShot", FirestoreUsage.ReadType.DOC_GET)
        val branch = if (document.exists()) document.toObject(NoteBranch::class.java)?.copy(id = noteId) else null
        return if (branch == null) {
            Note(
                id = noteId,
                userId = userId,
                parentId = null,
                rootId = null,
                path = "",
                text = "",
                lines = listOf(NoteLine("", noteId)),
                state = null,
                showCompleted = true,
                tags = emptyList(),
                onceCache = emptyMap(),
                createdAt = null,
                updatedAt = null,
                deletionBatchId = null,
            )
        } else {
            branchToNote(branch, loadNoteLines(branch))
        }
    }

    /**
     * Editor session-init entry point. Returns the full [Note] — see
     * [loadNoteFullyAwait] for the wait + Firestore-bypass semantics.
     * Callers that only need lines pull `.lines` from the result.
     */
    suspend fun loadNoteAwait(noteId: String): Result<Note> = ioLogged("loadNoteAwait") {
        loadNoteFullyAwait(noteId)
    }

    /**
     * Main editor load entry point. Returns the slim [NoteLoadResult]
     * (lines + isDeleted + showCompleted) — see [loadNoteFullyAwait] for
     * the wait + Firestore-bypass semantics.
     */
    suspend fun loadNote(noteId: String): Result<NoteLoadResult> = ioLogged("loadNote") {
        val note = loadNoteFullyAwait(noteId)
        NoteLoadResult(
            lines = note.lines ?: listOf(NoteLine("", noteId)),
            isDeleted = note.state == NoteState.DELETED,
            showCompleted = note.showCompleted,
        )
    }

    /**
     * Loads note lines via the same parentId walk used by [reconstructNoteLines].
     * Shares heal semantics with [NoteStore.getNoteLinesById]: orphans are dropped,
     * strays linked by parentId are appended, so the Firestore-fallback load
     * stays consistent with the reconstructed snapshot.
     */
    private suspend fun loadNoteLines(note: NoteBranch): List<NoteLine> {
        val userId = requireUserId()
        val descendantDocs = notesCollection
            .whereEqualTo("rootNoteId", note.id)
            .whereEqualTo("userId", userId)
            .get().await()

        val parsed = descendantDocs.mapNotNull { doc ->
            try {
                doc.toObject(NoteBranch::class.java).copy(id = doc.id)
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing descendant", e)
                null
            }
        }
        // Include same-batch deleted descendants when the note itself is
        // deleted, mirroring NoteStore.getNoteLinesById. Live notes only
        // see live descendants.
        val noteDeleted = !isLive(note.state)
        val noteBatchId = note.deletionBatchId
        val descendants = parsed.filter {
            isLive(it.state) || (
                noteDeleted &&
                    it.state == NoteState.DELETED &&
                    noteBatchId != null &&
                    it.deletionBatchId == noteBatchId
            )
        }
        FirestoreUsage.recordRead("loadNoteLines", FirestoreUsage.ReadType.GET_DOCS, descendants.size)

        if (descendants.isEmpty()) {
            return listOf(NoteLine(note.selfLine, note.id))
        }

        val rawById = HashMap<String, NoteBranch>(descendants.size + 1).apply {
            put(note.id, note)
            for (d in descendants) put(d.id, d)
        }
        val childrenByParent = descendants
            .filter { it.parentId != null }
            .groupBy { it.parentId!! }
        val (lines, _) = reconstructNoteLines(note, rawById, childrenByParent)
        return lines
    }

    /**
     * Loads all top-level notes with full content reconstructed.
     * Uses the already-loaded notes collection to avoid extra queries.
     */
    suspend fun loadNotesWithFullContent(): Result<List<Note>> = ioLogged("loadNotesWithFullContent") {
        val userId = requireUserId()
        val result = notesCollection.whereEqualTo("userId", userId).get().await()

        val parsed = result.mapNotNull { doc ->
            try {
                doc.toObject(NoteBranch::class.java).copy(id = doc.id)
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing note", e)
                null
            }
        }
        FirestoreUsage.recordRead("loadNotesWithFullContent", FirestoreUsage.ReadType.GET_DOCS, parsed.size)
        val allBranches = parsed.filter { isLive(it.state) }

        val topLevelBranches = allBranches.filter { it.parentId == null }

        // Re-index by parentId to match NoteStore's reconstruction algorithm.
        val childrenByParent = allBranches
            .filter { it.parentId != null }
            .groupBy { it.parentId!! }
        val rawById = allBranches.associateBy { it.id }
        topLevelBranches.map { branch ->
            val (note, _) = reconstructNote(branch, rawById, childrenByParent)
            note
        }
    }

    suspend fun loadUserNotes(): Result<List<NoteBranch>> = ioLogged("loadUserNotes") {
        val userId = requireUserId()
        val result = notesCollection.whereEqualTo("userId", userId).get().await()

        val parsed = result.mapNotNull { doc ->
            try {
                doc.toObject(NoteBranch::class.java).copy(id = doc.id)
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing note", e)
                null
            }
        }
        FirestoreUsage.recordRead("loadUserNotes", FirestoreUsage.ReadType.GET_DOCS, parsed.size)
        parsed.filter { it.parentId == null && isLive(it.state) }
    }

    suspend fun loadAllUserNotes(): Result<List<NoteBranch>> = ioLogged("loadAllUserNotes") {
        val userId = requireUserId()
        val result = notesCollection.whereEqualTo("userId", userId).get().await()

        val parsed = result.mapNotNull { doc ->
            try {
                doc.toObject(NoteBranch::class.java).copy(id = doc.id)
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing note", e)
                null
            }
        }
        FirestoreUsage.recordRead("loadAllUserNotes", FirestoreUsage.ReadType.GET_DOCS, parsed.size)
        parsed.filter { it.parentId == null }
    }

    suspend fun loadNoteById(noteId: String): Result<NoteBranch?> = ioLogged("loadNoteById") {
        requireUserId()
        val document = noteRef(noteId).get().await()
        FirestoreUsage.recordRead("loadNoteById", FirestoreUsage.ReadType.DOC_GET)
        if (document.exists()) document.toObject(NoteBranch::class.java)?.copy(id = document.id) else null
    }

    suspend fun isNoteDeleted(noteId: String): Result<Boolean> = ioLogged("isNoteDeleted") {
        requireUserId()
        val document = noteRef(noteId).get().await()
        FirestoreUsage.recordRead("isNoteDeleted", FirestoreUsage.ReadType.DOC_GET)
        document.exists() && document.toObject(NoteBranch::class.java)?.state == NoteState.DELETED
    }

    // ── Save operations ─────────────────────────────────────────────────

    /**
     * Extra batch op the caller can splice into the same WriteBatch as the note save.
     * Used to atomically combine note writes with related cross-collection writes
     * (e.g. an alarm doc) so a single commit lands both. The [data] map is written
     * via `batch.set(ref, data)` (or merged when [merge] is true).
     *
     * [signalChannel] is the `UserDocSignal` channel that subscribes to the
     * collection this op writes to. Set when the extra writes to a collection
     * other than `/notes` so [commitInBatches] bumps that channel after a
     * successful commit (e.g., alarms → `Channel.ALARMS`). Leave `null` for
     * extras that target collections still using a snapshot listener (which
     * sees the change directly, no signal needed).
     */
    data class BatchExtraOp(
        val ref: DocumentReference,
        val data: Map<String, Any?>,
        val merge: Boolean,
        val signalChannel: UserDocSignal.Channel? = null,
    )

    /**
     * Invoked after line IDs are resolved (sentinels swapped for real refs), so the
     * builder can ask [resolveLineId] for the resolved noteId of any line — including
     * newly allocated ones — when constructing cross-collection writes that point at it.
     */
    fun interface ExtraOpsBuilder {
        fun build(resolveBranchId: (Int) -> String, userId: String): List<BatchExtraOp>
    }

    /**
     * Save plan: ops ready to commit as a Firestore WriteBatch (chunked at
     * 500 if needed) plus a map of newly-allocated ids by line index.
     */
    private data class SavePlan(
        val noteId: String,
        val ops: List<BatchOp>,
        val createdBranchIds: Map<Int, String>,
        /** Doc ids the plan keeps alive: local survivors + concurrent-subtree
         *  preservation. Used by [buildCutDeleteOps] to decide whether a
         *  pendingCut is being revived in this batch. */
        val survivingBranchIds: Set<String>,
        /** Post-write `children` for every saved id (root + each
         *  descendant in the plan), keyed by the post-allocate effective
         *  id. The editor refreshes its `childrenBases` from this so the next
         *  save's 3-way merge has an accurate base — independent of the
         *  Firestore listener echo, which races with applyResult and can
         *  leave `branches[noteId].children` empty for a brief
         *  window after a newly-created note's first save. */
        val postSaveChildren: Map<String, List<String>>,
    )

    /**
     * Outcome of a successful save: the line-index → newly-allocated-id
     * map [createdBranchIds], plus [postSaveChildren] (see [SavePlan])
     * which the editor uses to refresh its childrenBases without going
     * through the listener cache.
     */
    data class SaveResult(
        val createdBranchIds: Map<Int, String>,
        val postSaveChildren: Map<String, List<String>>,
    )

    /**
     * One unit of work for [saveNotes]: the note id, the editor's
     * tracked lines, and the `children` snapshots captured at edit-
     * session start (root + every live descendant, keyed by id). The
     * snapshots anchor a 3-way merge in [planSave] at every
     * depth so concurrent edits from other clients aren't silently
     * overwritten. Null on legacy paths (e.g. RecoverScreen) — the planner
     * then writes through without merging.
     */
    data class SaveItem(
        val noteId: String,
        val trackedLines: List<NoteLine>,
        val childrenBases: Map<String, List<String>>?,
        /** Per-line deletion source recorded by the editor (branchId → source).
         *  Used by the save planner to stamp source-tagged deletionBatchIds
         *  on this item's `toDelete` set. Empty when no source-recording
         *  removals happened in this session. */
        val deletionSources: Map<String, DeletionSource> = emptyMap(),
    )

    /**
     * Per-batch context shared by every [planSave] in a
     * single `saveNote` or `saveNotes` invocation.
     * Bundling these together keeps the planner signatures from sprawling
     * and ensures every plan in the batch sees the same userId / cut-buffer
     * snapshot.
     */
    private data class SaveContext(
        val userId: String,
        val pendingCuts: Map<String, String>,
        /** Real branchIds claimed by ANY session in the same `saveNotes`
         *  batch. A line moved cross-note via paste-with-tryReclaim consumes
         *  its pendingCut entry at paste time, so by save time the cut buffer
         *  is empty — the source's planSave would otherwise add the line to
         *  its toDelete (because it's no longer in source's trackedLines and
         *  the buffer can't tell us it's being kept by another session).
         *  Excluding this set from toDelete prevents the soft-delete from
         *  racing against the destination's reparent write in the same batch.
         *  Empty for single-note saves where cross-session coordination
         *  doesn't apply. */
        val globalSurvivingBranchIds: Set<String>,
        /** Per-line deletion source contributed by the editor (branchId →
         *  source). Lines in this save's toDelete look up their source here;
         *  unmatched ids fall back to UNKNOWN. Empty when the caller didn't
         *  instrument the editor's removal sites. */
        val deletionSources: Map<String, DeletionSource> = emptyMap(),
    )

    /**
     * Save a single note. Computes parentId and children from
     * indentation, sets rootId on all descendants, and strips tabs from
     * stored content. Returns a map of line indices to newly created note IDs.
     * Uses batch writes (not transactions) so saves queue offline; batches
     * chunk at 500 ops (Firestore limit).
     *
     * [childrenBases] is the `children` snapshot the editor captured at
     * edit-session start (root + every live descendant, keyed by id), used
     * by [planSave] for a 3-way merge at every depth so
     * concurrent edits from other clients aren't silently overwritten.
     */
    suspend fun saveNote(
        noteId: String,
        trackedLines: List<NoteLine>,
        extraOpsBuilder: ExtraOpsBuilder?,
        childrenBases: Map<String, List<String>>?,
        deletionSources: Map<String, DeletionSource> = emptyMap(),
    ): Result<SaveResult> = ioLogged("saveNote") body@{
        Log.d(TAG, "saveNote($noteId): start (${trackedLines.size} lines)")
        if (trackedLines.isEmpty()) return@body SaveResult(emptyMap(), emptyMap())
        val userId = requireUserId()
        // Single-note save: no cross-session reparent coordination needed.
        val ctx = SaveContext(userId, NoteStore.getPendingCuts(), emptySet(), deletionSources)
        val plan = planSave(
            noteId, trackedLines, extraOpsBuilder, childrenBases, ctx,
        )
        val cutDelete = buildCutDeleteOps(listOf(plan.survivingBranchIds), ctx)
        commitInBatches("saveNote", plan.ops + cutDelete.ops)
        for (id in cutDelete.committedCutIds) NoteStore.clearPendingCut(id)
        SaveResult(plan.createdBranchIds, plan.postSaveChildren)
    }

    /**
     * Saves multiple notes atomically as a single Firestore batch (chunked at
     * 500 ops). Use when more than one note has unsaved edits — e.g. the main
     * editor + dirty inline view-directive sessions — so partial commits can't
     * leave stale content in some notes and saved content in others. Returns
     * per-noteId line-index→new-id maps.
     */
    suspend fun saveNotes(
        items: List<SaveItem>,
    ): Result<Map<String, SaveResult>> = ioLogged("saveNotes") body@{
        Log.d(TAG, "saveNotes: start (${items.size} items: ${items.joinToString(",") { it.noteId }})")
        if (items.isEmpty()) return@body emptyMap()
        val userId = requireUserId()
        // Pre-compute the union of real branchIds claimed across every session's
        // trackedLines so each session's planSave can exclude them from
        // toDelete — see SaveContext.globalSurvivingBranchIds for the race this
        // prevents.
        val globalSurvivingBranchIds = items.asSequence()
            .flatMap { it.trackedLines.asSequence() }
            .map { it.branchId }
            .filter { BranchIdSentinel.isRealBranchId(it) }
            .toSet()
        val baseCtx = SaveContext(
            userId,
            NoteStore.getPendingCuts(),
            globalSurvivingBranchIds,
        )
        val plans = items
            .filter { it.trackedLines.isNotEmpty() }
            .map { item ->
                planSave(
                    item.noteId, item.trackedLines, extraOpsBuilder = null,
                    childrenBases = item.childrenBases,
                    ctx = baseCtx.copy(deletionSources = item.deletionSources),
                )
            }
        val cutDelete = buildCutDeleteOps(plans.map { it.survivingBranchIds }, baseCtx)
        val allOps = plans.flatMap { it.ops } + cutDelete.ops
        commitInBatches("saveNotes", allOps)
        for (id in cutDelete.committedCutIds) NoteStore.clearPendingCut(id)
        plans.associate {
            it.noteId to SaveResult(it.createdBranchIds, it.postSaveChildren)
        }
    }

    private data class CutDeleteOps(val ops: List<BatchOp>, val committedCutIds: List<String>)

    /**
     * For each pendingCut whose lineId isn't a survivor in any of [survivingIdSets]
     * (i.e., not being revived as a child of some destination note in this batch),
     * append a `state='cut-delete'` write so the line is parked rather than
     * left orphaned in its old parent's tree. Returns every input id in
     * [CutDeleteOps.committedCutIds] — including ids whose underlying doc
     * has vanished from NoteStore (where [buildStateChangeOps] silently
     * skipped the write) — so the cut buffer is fully drained on commit and
     * doesn't leak phantoms.
     */
    private fun buildCutDeleteOps(
        survivingIdSets: List<Set<String>>,
        ctx: SaveContext,
    ): CutDeleteOps {
        // Partition pendingCuts: ids being revived in this batch (skip the
        // cut-delete write but still clear from buffer) vs ids needing parking.
        val idsToPark = mutableListOf<String>()
        val committedCutIds = mutableListOf<String>()
        for ((lineId, _) in ctx.pendingCuts) {
            committedCutIds.add(lineId)
            val reviving = survivingIdSets.any { lineId in it }
            // The destination's planSave writes state=null for revived ids;
            // we only need to schedule the cut-delete write for the rest.
            if (!reviving) idsToPark.add(lineId)
        }
        return CutDeleteOps(buildStateChangeOps(idsToPark, NoteState.CUT_DELETE), committedCutIds)
    }

    /**
     * Phase 6 flip (F1): read the structural parent (positional index) threaded
     * onto each NoteLine. Returns null unless EVERY line carries one -- a single
     * missing parentIndex means a non-editor caller (recovery / legacy) produced
     * the lines, so the pointer path is skipped and the save writes from tabs.
     */
    private fun pointerParentIndices(linesToSave: List<NoteLine>): IntArray? {
        val out = IntArray(linesToSave.size)
        for (i in linesToSave.indices) {
            val p = linesToSave[i].parentIndex ?: return null
            // structuralParentIndices already clamps unresolvable/forward refs to
            // 0, so p is a valid preceding index; guard against a hand-built line.
            out[i] = if (p in 0 until i) p else 0
        }
        return out
    }

    /**
     * Phase 6 flip (F1) save-boundary shadow check. Compares the pointer-derived
     * parent (threaded from the editor's parentBranchId chain) against the tab
     * derivation planSave reads today, on a real save, AFTER resolveBranchIds.
     * Throws when the throwing oracle is enabled (tests -- fail fast); otherwise
     * records to the mismatch store (real-data soak; never crashes a live save).
     * Removed with the tab derivation at the reader flip (F2).
     */
    private fun crossCheckSaveBoundaryParents(
        noteId: String,
        linesToSave: List<NoteLine>,
        tabParentOfLine: IntArray,
        pointerParentOfLine: IntArray,
    ) {
        val violations = mutableListOf<StructuralViolation>()
        for (i in 1 until linesToSave.size) {
            if (tabParentOfLine[i] != pointerParentOfLine[i]) {
                violations.add(
                    StructuralViolation(
                        index = i,
                        text = linesToSave[i].content,
                        expected = "line ${tabParentOfLine[i]}",
                        actual = "line ${pointerParentOfLine[i]}",
                    ),
                )
            }
        }
        if (violations.isEmpty()) return
        if (isStructuralParentOracleEnabled()) {
            val v = violations.first()
            throw IllegalStateException(
                "[save-boundary] note $noteId line ${v.index} (\"${v.text}\"): " +
                    "pointer parent ${v.actual} disagrees with tab derivation ${v.expected}",
            )
        }
        StructuralMismatchStore.record(noteId, violations, MismatchSource.SAVE_BOUNDARY)
    }

    /**
     * Builds the writes for a single-note save without committing them. Pure
     * planning step shared by [saveNote] (single note) and
     * [saveNotes] (combined batch). Runs the same assertions and
     * content-drop guard as before — assertions throw inline so a bad item in
     * a multi-note save aborts the whole batch before any commit.
     *
     * [childrenBases], when non-null, is the `children` snapshot the
     * editor observed at edit-session start (root + every live descendant);
     * used to 3-way merge against the current remote at every depth so
     * concurrent edits from other clients aren't silently overwritten.
     * [ctx.pendingCuts] is the editor's cut buffer; planSave excludes its
     * keys from soft-delete so cross-note moves aren't lost when this
     * note's save runs ahead of the destination's.
     */
    private fun planSave(
        noteId: String,
        trackedLines: List<NoteLine>,
        extraOpsBuilder: ExtraOpsBuilder?,
        childrenBases: Map<String, List<String>>?,
        ctx: SaveContext,
    ): SavePlan {
        val (userId, pendingCuts) = ctx
        assertNoteStoreLoaded("saveNote", noteId)
        warnIfDescendantsLikelyStale("saveNote", noteId)

        // [NoteLine.branchId] is non-nullable, so every descendant arrives with
        // a real id or a sentinel — no null possible. Tally sentinel origins
        // for diagnostics.
        val sentinelByOrigin = HashMap<String, Int>()
        for (idx in 1 until trackedLines.size) {
            val id = trackedLines[idx].branchId
            if (BranchIdSentinel.isSentinel(id)) {
                val origin = BranchIdSentinel.originOf(id) ?: "unknown"
                sentinelByOrigin.merge(origin, 1) { a, b -> a + b }
            }
        }
        if (sentinelByOrigin.isNotEmpty()) {
            Log.d(TAG, "saveNote($noteId): sentinel origins=$sentinelByOrigin")
        }

        val parentRef = noteRef(noteId)
        val rootContent = trackedLines[0].content.trimStart('\t')
        val linesToSave = trackedLines

        // Pre-allocate refs for lines that need a fresh Firestore doc —
        // either null (bug path — id was wiped) or a sentinel (expected —
        // marks a new line from paste/split/agent/typed/etc.).
        val newRefs = mutableMapOf<Int, DocumentReference>()
        for (i in 1 until linesToSave.size) {
            if (BranchIdSentinel.isSentinel(linesToSave[i].branchId)) {
                newRefs[i] = newNoteRef()
            }
        }

        fun effectiveId(lineIndex: Int): String = when {
            lineIndex == 0 -> noteId
            lineIndex in newRefs -> newRefs[lineIndex]!!.id
            else -> linesToSave[lineIndex].branchId!!
        }

        // Empty lines don't push the indent stack — indented children
        // below them attach to the last content-bearing ancestor.
        val tabParentOfLine = IntArray(linesToSave.size)

        data class StackEntry(val depth: Int, val lineIndex: Int)
        val stack = mutableListOf(StackEntry(0, 0))

        for (i in 1 until linesToSave.size) {
            val depth = linesToSave[i].content.takeWhile { it == '\t' }.length
            val content = linesToSave[i].content.trimStart('\t')

            while (stack.size > 1 && stack.last().depth >= depth) {
                stack.removeLast()
            }
            tabParentOfLine[i] = stack.last().lineIndex
            if (content.isNotEmpty()) {
                stack.add(StackEntry(depth, i))
            }
        }

        // Phase 6 flip (F1). The editor threads each line's structural parent as a
        // positional index (NoteLine.parentIndex) from its parentBranchId chain.
        // When present on every line, cross-check it against the tab derivation on
        // THIS real save -- the one surface the per-mutation notifyChange oracle
        // can't see (it runs pre-resolveBranchIds, on LineState not NoteLine). For
        // whitelisted canary notes, WRITE parents from the pointer; every other
        // note keeps writing from tabs (byte-identical). childrenOfLine is built
        // from whichever source we write, so the two stay internally consistent.
        val pointerParentOfLine = pointerParentIndices(linesToSave)
        if (pointerParentOfLine != null) {
            crossCheckSaveBoundaryParents(noteId, linesToSave, tabParentOfLine, pointerParentOfLine)
        }
        val parentOfLine =
            if (pointerParentOfLine != null && StructuralWriteWhitelist.has(noteId)) pointerParentOfLine
            else tabParentOfLine

        val childrenOfLine = Array(linesToSave.size) { mutableListOf<String>() }
        for (i in 1 until linesToSave.size) {
            childrenOfLine[parentOfLine[i]].add(effectiveId(i))
        }

        // Get existing descendants from in-memory NoteStore (works offline,
        // unlike the Firestore query that fetchExistingDescendantIds used).
        val existingDescendantIds = NoteStore.getDescendantBranchIds(noteId)

        // Compute surviving IDs upfront for the content-drop guard.
        val survivingBranchIds = mutableSetOf<String>()
        for (i in 1 until linesToSave.size) {
            survivingBranchIds.add(effectiveId(i))
        }
        // Subtrees a concurrent client added — at any depth — since the editor
        // captured [childrenBases] aren't represented in our trackedLines.
        // Without this, the soft-delete pass below would wipe their work. Captured
        // for reuse below: the same set drives both survival AND the stray re-link.
        val concurrentSurvivors = findConcurrentSubtree(childrenBases, existingDescendantIds, NoteStore::getBranch)
        survivingBranchIds += concurrentSurvivors
        // Cut lines awaiting paste in this session aren't local survivors here,
        // but their destination's planSave (or the cut-delete pass) handles
        // them — exclude from toDelete so this save doesn't soft-delete a
        // line that's being moved cross-note.
        // Cross-session reparent: see SaveContext.globalSurvivingBranchIds. A
        // line claimed by another session in the same batch is being kept
        // (not deleted from existence), even if pendingCuts is already
        // empty (e.g., paste consumed it via tryReclaim).
        val toDelete = existingDescendantIds - survivingBranchIds - pendingCuts.keys - ctx.globalSurvivingBranchIds

        // Content-drop guard: compare against the note's children
        // intersected with real descendants. Orphan refs (children
        // entries without a live child) are routinely dropped by the
        // auto-fix reconstruction; counting them as deletions would cause
        // a save of a healed note to falsely trip the guard.
        val declaredContainedNotes = (NoteStore.getBranch(noteId)?.children
            ?: emptyList()).toSet()
        val realContainedNotes = declaredContainedNotes.intersect(existingDescendantIds)

        val orphanRefs = declaredContainedNotes - existingDescendantIds
        if (orphanRefs.isNotEmpty()) {
            Log.w(
                TAG,
                "saveNote($noteId): ignoring ${orphanRefs.size} orphan " +
                    "containedNotes refs for content-drop guard (no live child): $orphanRefs"
            )
        }

        // Count children this save will ACTUALLY soft-delete — i.e. those in the
        // real [toDelete] set. Using `children - survivors` instead over-counts:
        // a child parked in the cut buffer (pendingCuts) or preserved as a
        // concurrent subtree is not a survivor here, yet it's excluded from
        // [toDelete] and won't be deleted. Cutting a majority of a note's
        // top-level children (a legitimate move, pending paste) was tripping this
        // guard and hard-blocking every autosave of the source note. [toDelete]
        // already encodes every "this line is safe" exclusion, so intersect it.
        val directToDelete = realContainedNotes.intersect(toDelete)
        if (realContainedNotes.size >= 3 && directToDelete.size > realContainedNotes.size / 2) {
            val diagnostics = buildContentDropDiagnostics(
                noteId, trackedLines, linesToSave, existingDescendantIds, survivingBranchIds, toDelete
            )
            Log.e(TAG, diagnostics)
            launchDescendantDiagnostics(noteId, toDelete)
            val summary = "would delete ${toDelete.size} of " +
                "${existingDescendantIds.size} child notes (saving ${linesToSave.size} lines)"
            // Persist the failure (debug builds only) so it survives app restarts
            // and can be read from Admin > Guard failures long after logcat has
            // rotated it out. The guard itself runs in every build; only this
            // diagnostic capture is debug-gated. Mirror: web planSave.
            if (BuildConfig.DEBUG) {
                ContentGuardFailureStore.record(noteId, summary, diagnostics)
            }
            throw ContentDropAbortException(
                "Save aborted: $summary. " +
                    "This was blocked to prevent data loss. " +
                    "Your note content is still safe — please save again. " +
                    "Connect to a computer and check logcat tag '$TAG' for diagnostics."
            )
        }

        // Fix parent cycles: if this note's parent chain loops back
        // to itself, clear parentId/rootId to make it a root note.
        val hasCycle = hasParentCycle(noteId)

        // Collect all write operations, then commit in batches of 500
        // (Firestore batch limit). Batch writes queue offline, unlike
        // transactions which require a server roundtrip.
        val ops = mutableListOf<BatchOp>()
        var skippedUnchanged = 0

        // 3-way merge of `children` runs uniformly at the root and every
        // real-id descendant: combine our local children list with the doc's
        // remote `children` using its base from edit-session start.
        // Picks up concurrent additions by other clients and respects their
        // removals. Sentinel (new) lines have no remote — fall through to
        // the local list.
        val mergedContained: List<List<String>> = childrenOfLine.mapIndexed { i, local ->
            if (i > 0 && !BranchIdSentinel.isRealBranchId(linesToSave[i].branchId)) return@mapIndexed local.toList()
            val id = effectiveId(i)
            val base = childrenBases?.get(id)
            val remote = NoteStore.getBranch(id)?.children ?: emptyList()
            // Keep our own live strays: a local child whose doc is still alive and
            // still parented here was clobbered out of remote by a stale write, not
            // deleted -- the merge must not drop it (that's how the originator
            // re-links it in place).
            val keep = local.filter { it in existingDescendantIds && NoteStore.getBranch(it)?.parentId == id }.toSet()
            mergeContainedNotes(local = local.toList(), base = base, remote = remote, keep = keep)
        }

        // NOTE: a concurrent survivor that isn't one of our tracked lines (a "stray"
        // dropped from its parent's `children` by a stale-remote merge) is deliberately
        // NOT re-linked here. Under the concurrent-edit protocol the client that saved
        // over it (the "winner") leaves it alone; the ORIGINATOR -- whose editor still
        // holds the line in its correct position -- re-saves and re-links it in place
        // (ownership-gated auto-heal in the editor layer). Re-linking here would append
        // it in the wrong spot. Survival above keeps it from being soft-deleted.

        val existingRoot = NoteStore.getBranch(noteId)
        val rootUnchanged = !hasCycle &&
            existingRoot != null &&
            existingRoot.selfLine == rootContent &&
            existingRoot.children == mergedContained[0] &&
            existingRoot.state == null
        if (rootUnchanged) {
            skippedUnchanged++
        } else {
            val rootBase = childrenBases?.get(noteId)
            val rootData = baseNoteData(userId, rootContent).apply {
                put("containedNotes", mergedContained[0])
                // Stamp childrenBase only when an anchor was recorded —
                // skipping when null avoids writing a tautological field on
                // legacy paths that don't track an edit-session anchor.
                if (rootBase != null) put("containedNotesBase", rootBase)
                if (hasCycle) {
                    put("parentNoteId", FieldValue.delete())
                    put("rootNoteId", FieldValue.delete())
                }
            }
            ops.add(BatchOp(parentRef, rootData, merge = true))
        }

        for (i in 1 until linesToSave.size) {
            val content = linesToSave[i].content.trimStart('\t')
            val parentId = effectiveId(parentOfLine[i])

            if (BranchIdSentinel.isRealBranchId(linesToSave[i].branchId)) {
                val descId = effectiveId(i)
                val base = childrenBases?.get(descId)
                val existingDescendant = NoteStore.getBranch(descId)
                val unchanged = existingDescendant != null &&
                    existingDescendant.selfLine == content &&
                    existingDescendant.parentId == parentId &&
                    existingDescendant.rootId == noteId &&
                    existingDescendant.children == mergedContained[i] &&
                    existingDescendant.state == null
                if (unchanged) {
                    skippedUnchanged++
                    continue
                }
                val descData = HashMap<String, Any?>().apply {
                    put("content", content)
                    put("parentNoteId", parentId)
                    put("rootNoteId", noteId)
                    put("containedNotes", mergedContained[i])
                    put("state", null)
                    put("updatedAt", FieldValue.serverTimestamp())
                    if (base != null) put("containedNotesBase", base)
                    // A real id whose doc doesn't exist yet was pre-allocated without
                    // a save (e.g. copy-reference on an unsaved line: newNoteRef().id).
                    // This merge write CREATES the doc, so it must carry userId
                    // (+createdAt) or the Firestore `create` rule denies it in prod.
                    if (existingDescendant == null) {
                        put("userId", userId)
                        put("createdAt", FieldValue.serverTimestamp())
                    }
                }
                ops.add(BatchOp(noteRef(descId), descData, merge = true))
            } else {
                ops.add(BatchOp(
                    newRefs[i]!!,
                    hashMapOf<String, Any?>(
                        "userId" to userId,
                        "content" to content,
                        "parentNoteId" to parentId,
                        "rootNoteId" to noteId,
                        "containedNotes" to mergedContained[i],
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                    merge = false
                ))
            }
        }
        if (skippedUnchanged > 0) {
            Log.d(TAG, "saveNote($noteId): skipped $skippedUnchanged unchanged docs of ${linesToSave.size}, writing ${ops.size}")
        }

        // F1 flip: on a canary write, record which save-path shapes were exercised
        // so Admin > Coverage doubles as the F1 checklist. Only runs when this note
        // is whitelisted (pointer was the write source) — i.e. debug only. Mirror
        // of web recordF1SaveCoverage.
        if (pointerParentOfLine != null && StructuralWriteWhitelist.has(noteId)) {
            val n = linesToSave.size
            StructuralCoverageStore.record("f1-canary-save", noteId)
            if ((1 until n).any { i -> parentOfLine[i] > 0 && parentOfLine[parentOfLine[i]] > 0 }) {
                StructuralCoverageStore.record("f1-nested", noteId)
            }
            if ((1 until n).any { i ->
                    parentOfLine[i] > 0 && !BranchIdSentinel.isRealBranchId(linesToSave[parentOfLine[i]].branchId)
                }) {
                StructuralCoverageStore.record("f1-new-parent-alloc", noteId)
            }
            if (childrenOfLine.indices.any { i -> childrenOfLine[i] != mergedContained[i] }) {
                StructuralCoverageStore.record("f1-concurrent-merge", noteId)
            }
            val descendantsSkipped = skippedUnchanged - (if (rootUnchanged) 1 else 0)
            if (n > 1 && descendantsSkipped == n - 1) StructuralCoverageStore.record("f1-skip-resave", noteId)
            if (toDelete.isNotEmpty()) StructuralCoverageStore.record("f1-child-delete", noteId)
        }

        // Soft-delete removed notes. Preserve parentId/rootId so the
        // deleted-notes view can distinguish removed child lines (have a parent)
        // from deleted top-level notes (don't). Group by deletion source so
        // each source within this save gets its own batchId; lines without a
        // recorded source fall back to UNKNOWN (an `unknown_*` batchId in
        // the data flags an uninstrumented removal path — drive to zero).
        val batchIdsBySource = HashMap<DeletionSource, String>()
        for (id in toDelete) {
            val source = ctx.deletionSources[id] ?: DeletionSource.UNKNOWN
            val batchId = batchIdsBySource.getOrPut(source) {
                DeletionSource.newBatchId(source)
            }
            ops.add(BatchOp(
                noteRef(id),
                mapOf(
                    "state" to NoteState.DELETED,
                    "deletionBatchId" to batchId,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
                merge = true
            ))
        }

        extraOpsBuilder?.build(::effectiveId, userId)?.forEach { extra ->
            ops.add(BatchOp(extra.ref, extra.data, extra.merge, extra.signalChannel))
        }

        val postSaveChildren = HashMap<String, List<String>>(linesToSave.size).apply {
            put(noteId, mergedContained[0])
            for (i in 1 until linesToSave.size) {
                put(effectiveId(i), mergedContained[i])
            }
        }

        assertPlanInvariants(noteId, linesToSave, toDelete, ::effectiveId)

        return SavePlan(
            noteId = noteId,
            ops = ops,
            createdBranchIds = newRefs.mapValues { it.value.id },
            survivingBranchIds = survivingBranchIds,
            postSaveChildren = postSaveChildren,
        )
    }

    /**
     * Phase 3 line-id stability chokepoint. Throws on:
     *   1. Two lines resolving to the same effective doc id (collision).
     *   2. A real id present in both linesToSave and toDelete (would
     *      simultaneously claim and soft-delete the same doc).
     * See `docs/line-id-stability-catalog.md`. `feedback_surface_errors`:
     * surface invariant violations rather than logging and continuing.
     */
    private fun assertPlanInvariants(
        noteId: String,
        linesToSave: List<NoteLine>,
        toDelete: Set<String>,
        effectiveId: (Int) -> String,
    ) {
        val seenEffective = HashSet<String>(linesToSave.size)
        for (i in linesToSave.indices) {
            val eid = effectiveId(i)
            check(seenEffective.add(eid)) {
                "planSave invariant violation [collision]: two lines in note $noteId " +
                    "resolve to the same effective id '$eid'."
            }
            val declared = linesToSave[i].branchId
            if (BranchIdSentinel.isRealBranchId(declared)) {
                check(declared !in toDelete) {
                    "planSave invariant violation [save-vs-delete]: line $i of note $noteId " +
                        "has real id '$declared' but the same id is in toDelete."
                }
            }
        }
    }

    /**
     * Checks if a note's parent chain contains a cycle (using NoteStore's in-memory data).
     */
    private fun hasParentCycle(noteId: String): Boolean {
        val visited = mutableSetOf<String>()
        var current: String? = noteId
        while (current != null) {
            if (!visited.add(current)) return true
            current = NoteStore.getBranch(current)?.parentId
        }
        return false
    }

    /**
     * Saves a note with full multi-line content, properly handling child notes.
     * Used for inline editing of notes within view directives.
     */
    suspend fun saveNoteFromText(noteId: String, text: String): Result<Unit> = ioLogged("saveNoteFromText") {
        Log.d(TAG, "saveNoteFromText($noteId): start (${text.length} chars)")
        // No editorNoteIds on this legacy unmount path — content is the only
        // signal we have. Save will fall back to content/positional matching.
        val trackedLines = prepareInlineEditTrackedLines(
            noteId, text, "saveNoteFromText", editorBranchIds = null,
        )
        // No edit-session anchor on this legacy path — pass null so planSave
        // skips the 3-way merge and writes through.
        saveNote(
            noteId, trackedLines, extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()
        Log.d(TAG, "Saved note with full content: $noteId (${trackedLines.size} lines)")
    }

    /**
     * Builds tracked lines for an inline-edited note by matching its flat
     * editor content against the existing tree (preserving grandchild
     * relationships). Exposed so callers can pre-build the planning input
     * for [saveNotes] without committing each session separately.
     * Mirrors the load+match step inside [saveNoteFromText].
     *
     * [operation] tags any [NoteStoreNotLoadedException] thrown from the load
     * step with the caller's name; pass an explicit value so the user-facing
     * error reflects the originating call site.
     */
    suspend fun prepareInlineEditTrackedLines(
        noteId: String,
        text: String,
        operation: String,
        editorBranchIds: List<String?>?,
    ): List<NoteLine> {
        requireUserId()
        assertNoteStoreLoaded(operation, noteId)
        warnIfDescendantsLikelyStale(operation, noteId)

        val existingLines = NoteStore.getNote(noteId)?.lines
            ?: loadNote(noteId).getOrThrow().lines

        return matchLinesToIds(noteId, existingLines, text.lines(), editorBranchIds)
    }

    /**
     * Creates a new empty note.
     */
    suspend fun createNote(): Result<String> = ioLogged("createNote") {
        val userId = requireUserId()
        val data = newNoteData(userId, "")
        val ref = notesCollection.add(data).await()
        FirestoreUsage.recordWrite("createNote", FirestoreUsage.WriteType.SET)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)
        Log.d(TAG, "Note created with ID: ${ref.id}")
        ref.id
    }

    /**
     * Creates a new multi-line note with tree structure derived from indentation.
     */
    suspend fun createMultiLineNote(content: String): Result<String> = ioLogged("createMultiLineNote") body@{
        val userId = requireUserId()
        return@body createMultiLineNoteInner(userId, content)
    }

    private suspend fun createMultiLineNoteInner(
        userId: String,
        content: String,
    ): String {
        val lines = content.lines()
        val firstLine = lines.firstOrNull()?.trimStart('\t') ?: ""
        val childLines = lines.drop(1)

        if (childLines.isEmpty() || childLines.all { it.trimStart('\t').isEmpty() }) {
            val data = newNoteData(userId, firstLine)
            val ref = notesCollection.add(data).await()
            FirestoreUsage.recordWrite("createMultiLineNote", FirestoreUsage.WriteType.SET)
            UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)
            return ref.id
        }

        val parentRef = newNoteRef()

        // Two-pass: first compute tree structure with allocated refs, then write
        data class NodeInfo(
            val ref: DocumentReference,
            val content: String,
            val parentId: String,
            val children: MutableList<String>,
        )

        val nodes = mutableListOf<NodeInfo>()
        val rootChildren = mutableListOf<String>()

        data class StackEntry(val depth: Int, val id: String, val children: MutableList<String>)
        val stack = mutableListOf(StackEntry(0, parentRef.id, rootChildren))

        for (i in 1 until lines.size) {
            val depth = lines[i].takeWhile { it == '\t' }.length
            val lineContent = lines[i].trimStart('\t')

            while (stack.size > 1 && stack.last().depth >= depth) {
                stack.removeLast()
            }
            val parent = stack.last()

            // Empty lines don't push the indent stack — children below
            // attach to the last content-bearing ancestor.
            val ref = newNoteRef()
            val nodeChildren = mutableListOf<String>()
            nodes.add(NodeInfo(ref, lineContent, parent.id, nodeChildren))
            parent.children.add(ref.id)
            if (lineContent.isNotEmpty()) {
                stack.add(StackEntry(depth, ref.id, nodeChildren))
            }
        }

        val batch = db.batch()

        batch.set(parentRef, newNoteData(userId, firstLine).apply {
            put("containedNotes", rootChildren)
        })

        for (node in nodes) {
            batch.set(node.ref, hashMapOf<String, Any?>(
                "userId" to userId,
                "content" to node.content,
                "parentNoteId" to node.parentId,
                "rootNoteId" to parentRef.id,
                "containedNotes" to node.children.toList(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ))
        }

        batch.commit().await()
        // Root note + N descendants written in a single batch.
        FirestoreUsage.recordWrite("createMultiLineNote", FirestoreUsage.WriteType.BATCH_COMMIT, nodes.size + 1)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)
        Log.d(TAG, "Multi-line note created with ID: ${parentRef.id}")
        return parentRef.id
    }

    // ── Delete/restore operations ───────────────────────────────────────

    /**
     * Soft-deletes a note and all its descendants.
     */
    suspend fun softDeleteNote(noteId: String): Result<Unit> = ioLogged("softDeleteNote") {
        Log.d(TAG, "softDeleteNote($noteId): start")
        requireUserId()
        assertNoteStoreLoaded("softDeleteNote", noteId)
        warnIfDescendantsLikelyStale("softDeleteNote", noteId)
        val idsToDelete = NoteStore.getDescendantBranchIds(noteId) + noteId
        val batchId = DeletionSource.newBatchId(DeletionSource.WHOLE_NOTE)
        commitInBatches(
            "softDeleteNote",
            buildStateChangeOps(idsToDelete, NoteState.DELETED, batchId),
        )
    }

    /**
     * Restores a deleted note and all its descendants.
     */
    suspend fun undeleteNote(noteId: String): Result<Unit> = ioLogged("undeleteNote") {
        Log.d(TAG, "undeleteNote($noteId): start")
        val userId = requireUserId()
        assertNoteStoreLoaded("undeleteNote", noteId)
        // Skip warnIfDescendantsLikelyStale: a deleted note's children
        // only lists active children, so it can't detect missing soft-deleted
        // descendants — the heuristic doesn't apply here.
        //
        // Read root + descendants from Firestore — NOT from NoteStore.
        // Reason: the Firestore listener that updates NoteStore can lag the
        // actual Firestore state by a snapshot tick. A user clicking
        // Restore right after Delete can observe a stale NoteStore where
        // the just-committed softDelete hasn't propagated; rootBatchId
        // would read as null, falling into the legacy "restore everything"
        // path and resurrecting older-deleted descendants. One extra doc
        // read + one descendant query per restore is a fine cost to pay
        // for race-free correctness.
        val rootSnap = noteRef(noteId).get().await()
        FirestoreUsage.recordRead("undeleteNote", FirestoreUsage.ReadType.DOC_GET)
        val rootBatchId = rootSnap.getString("deletionBatchId")
        val idsToRestore: Set<String> = if (rootBatchId != null) {
            // Scope the restore to descendants from the same delete batch.
            // Older-deleted children (different batchId) stay deleted —
            // they weren't part of this delete operation; bringing them
            // back would resurrect notes the user removed on purpose.
            val descendantsSnap = notesCollection
                .whereEqualTo("userId", userId)
                .whereEqualTo("rootNoteId", noteId)
                .whereEqualTo("deletionBatchId", rootBatchId)
                .get().await()
            FirestoreUsage.recordRead(
                "undeleteNote", FirestoreUsage.ReadType.GET_DOCS, descendantsSnap.size(),
            )
            descendantsSnap.documents.map { it.id }.toSet() + noteId
        } else {
            // Legacy deletes pre-batchId have no `deletionBatchId`. Restore
            // every descendant — preserves pre-feature behavior. NoteStore
            // is fine here: a legacy deletion is by definition not racing
            // with a just-fired softDelete.
            NoteStore.getAllDescendantIds(noteId) + noteId
        }
        commitInBatches("undeleteNote", buildStateChangeOps(idsToRestore, null))
    }

    /**
     * Restores parked cut-delete docs by flipping `state` back to null. The
     * stray-child healing inside reconstruction picks each restored doc up
     * under its preserved parentId; the next save of that root writes
     * the healed `children` back to Firestore.
     */
    suspend fun restoreCutDeletedNotes(branchIds: List<String>): Result<Unit> = ioLogged("restoreCutDeletedNotes") body@{
        requireUserId()
        if (branchIds.isEmpty()) return@body
        commitInBatches("restoreCutDeletedNotes", buildStateChangeOps(branchIds, null))
    }

    // ── Utility operations ──────────────────────────────────────────────

    suspend fun updateShowCompleted(noteId: String, showCompleted: Boolean): Result<Unit> = ioLogged("updateShowCompleted") {
        val userId = requireUserId()
        noteRef(noteId).update(
            mapOf(
                "showCompleted" to showCompleted,
                "updatedAt" to FieldValue.serverTimestamp(),
            ),
        ).await()
        FirestoreUsage.recordWrite("updateShowCompleted", FirestoreUsage.WriteType.UPDATE)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)
    }

    /**
     * Builds tracked lines from existing lines + new content via the shared
     * [reconcileLineBranchIds] / [enforceParentBranchId] helpers.
     *
     * Logs a warning if any non-empty new line loses its noteId during matching —
     * those lines will allocate fresh ids on save, which is correct semantically but
     * worth surfacing because it almost always indicates either editor corruption or
     * a substantial content rewrite.
     */
    @androidx.annotation.VisibleForTesting
    internal fun matchLinesToIds(
        parentId: String,
        existingLines: List<NoteLine>,
        newLinesContent: List<String>,
        editorBranchIds: List<String?>?,
    ): List<NoteLine> {
        // Phase 0 — foreign-id detection. When the editor hands us a real
        // noteId for a line that ISN'T part of this note's tree, trust it.
        // Lines pasted from another inline session carry the source note's
        // real id; without this phase, content matching falls through to a
        // fresh sentinel, the planner allocates a new doc, and the original
        // gets parked as cut-delete instead of reparented. Mirrors the web
        // matchLinesToIds Phase 0. Sentinel ids are excluded — they're
        // per-allocation unique and would spuriously clear the
        // existingNoteIdSet check; the save planner is responsible for
        // resolving those.
        val foreignIds: Array<String?>? = editorBranchIds?.let { ids ->
            val existingNoteIdSet = existingLines.mapNotNull { it.branchId }.toSet()
            Array(newLinesContent.size) { i ->
                val editorId = ids.getOrNull(i) ?: return@Array null
                if (!BranchIdSentinel.isRealBranchId(editorId)) return@Array null
                if (editorId in existingNoteIdSet) return@Array null
                editorId
            }
        }

        // Compute per-line id from foreign / reconciled / fresh sentinel,
        // then post-loop force line 0 to parentId. A foreign id on line 0
        // of an inline-edited note would silently swap the note's own root
        // content to a different doc — see catalog Section C "first-line
        // forced override".
        val withParent: List<List<String>> = if (existingLines.isEmpty()) {
            emptyList()
        } else {
            val unmatched = mutableListOf<Pair<Int, String>>()
            val reconciled = reconcileLineBranchIds(
                oldContents = existingLines.map { it.content },
                oldBranchIds = existingLines.map { listOfNotNull(it.branchId) },
                newContents = newLinesContent,
                onUnmatchedNonEmpty = { idx, content -> unmatched.add(idx to content) },
            )
            if (unmatched.isNotEmpty()) {
                Log.w(
                    TAG,
                    "matchLinesToIds: ${unmatched.size} non-empty new line(s) lost branchIds " +
                        "(no exact or similarity match). parentId=$parentId, " +
                        "existing.size=${existingLines.size}, new.size=${newLinesContent.size}. " +
                        "First: ${unmatched.take(3).joinToString { "[${it.first}] '${it.second.take(40)}'" }}"
                )
            }
            enforceParentBranchId(reconciled, parentId)
        }

        return newLinesContent.mapIndexed { index, content ->
            val id = when {
                index == 0 -> parentId
                foreignIds?.get(index) != null -> foreignIds[index]!!
                else -> withParent.getOrNull(index)?.firstOrNull()
                    ?: BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)
            }
            NoteLine(content, id)
        }
    }

    /**
     * Builds a detailed diagnostic string for content-drop guard violations.
     * Logged at ERROR level so it can be retrieved via logcat for debugging.
     */
    private fun buildContentDropDiagnostics(
        noteId: String,
        originalTrackedLines: List<NoteLine>,
        linesToSave: List<NoteLine>,
        existingDescendantIds: Set<String>,
        survivingBranchIds: Set<String>,
        toDelete: Set<String>,
    ): String = buildString {
        appendLine("=== CONTENT DROP GUARD TRIGGERED ===")
        appendLine("noteId: $noteId")
        appendLine("originalTrackedLines: ${originalTrackedLines.size}")
        appendLine("linesToSave: ${linesToSave.size}")
        appendLine("existingDescendants (rootId query): ${existingDescendantIds.size} $existingDescendantIds")
        appendLine("survivingBranchIds: ${survivingBranchIds.size} $survivingBranchIds")
        appendLine("toDelete: ${toDelete.size} $toDelete")

        appendLine("--- children guard ---")
        val storeNote = NoteStore.getNote(noteId)
        val rootBranch = NoteStore.getBranch(noteId)
        val children = rootBranch?.children ?: emptyList()
        appendLine("  children: ${children.size} $children")
        // The guard keys on children actually in [toDelete]; `children - surviving`
        // is shown too because the gap between them is usually the tell (cut-buffer
        // / concurrent-subtree lines that are non-surviving but not deleted).
        val directToDelete = children.filter { it in toDelete }
        val nonSurviving = children.filter { it !in survivingBranchIds }
        appendLine("  directToDelete (children ∩ toDelete): ${directToDelete.size} $directToDelete")
        appendLine("  nonSurviving (children - surviving): ${nonSurviving.size} $nonSurviving")

        appendLine("--- trackedLines detail ---")
        for ((i, line) in originalTrackedLines.withIndex()) {
            val preview = line.content.take(60).replace("\n", "\\n")
            appendLine("  [$i] branchId=${line.branchId ?: "null"} content='$preview'")
        }

        appendLine("--- NoteStore state ---")
        if (storeNote != null) {
            appendLine("  parentId: ${storeNote.parentId ?: "null"}")
            appendLine("  rootId: ${storeNote.rootId ?: "null"}")
            appendLine("  state: ${storeNote.state ?: "active"}")
            val storeLines = storeNote.text.lines()
            appendLine("  content lines: ${storeLines.size}")
            for ((i, line) in storeLines.withIndex()) {
                appendLine("  [$i] '${line.take(60)}'")
            }
        } else {
            appendLine("  NoteStore has NO entry for $noteId")
        }

        appendLine("--- Thread ---")
        appendLine("  ${Thread.currentThread().name}")
        appendLine("--- Stack trace ---")
        for (frame in Thread.currentThread().stackTrace.drop(2).take(15)) {
            appendLine("  at $frame")
        }
        appendLine("=== END CONTENT DROP GUARD ===")
    }

    /**
     * Fetches Firestore details for each note in [toDelete] and logs them.
     * Called after the main diagnostics to provide full context without
     * blocking the guard (runs as a separate coroutine).
     */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun launchDescendantDiagnostics(noteId: String, toDelete: Set<String>) {
        GlobalScope.launch(Dispatchers.IO) {
            try {
                val sb = StringBuilder()
                sb.appendLine("=== DESCENDANT DETAIL FOR $noteId (${toDelete.size} notes to delete) ===")
                // Fetch in batches of 30 (Firestore whereIn limit)
                val sorted = toDelete.sorted()
                for (batch in sorted.chunked(30)) {
                    try {
                        val snapshot = notesCollection
                            .whereIn(com.google.firebase.firestore.FieldPath.documentId(), batch)
                            .get().await()
                        val fetched = snapshot.documents.associateBy { it.id }
                        FirestoreUsage.recordRead(
                            "launchDescendantDiagnostics",
                            FirestoreUsage.ReadType.GET_DOCS,
                            fetched.size,
                        )
                        for (id in batch) {
                            val doc = fetched[id]
                            if (doc == null || !doc.exists()) {
                                sb.appendLine("  $id: DOES NOT EXIST in Firestore")
                                continue
                            }
                            val data = doc.data ?: emptyMap()
                            val parentId = data["parentNoteId"] as? String
                            val rootId = data["rootNoteId"] as? String
                            val state = data["state"] as? String
                            val content = (data["content"] as? String)?.take(60) ?: ""
                            @Suppress("UNCHECKED_CAST")
                            val contained = (data["containedNotes"] as? List<String>)?.size ?: 0
                            sb.appendLine("  $id: parent=$parentId root=$rootId state=${state ?: "active"} children=$contained content='$content'")
                        }
                    } catch (e: Exception) {
                        sb.appendLine("  batch ${batch.first()}..${batch.last()}: FETCH ERROR: ${e.message}")
                    }
                }
                sb.appendLine("=== END DESCENDANT DETAIL ===")
                Log.e(TAG, sb.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch descendant diagnostics", e)
            }
        }
    }

    private data class BatchOp(
        val ref: DocumentReference,
        val data: Map<String, Any?>,
        val merge: Boolean,
        val signalChannel: UserDocSignal.Channel? = null,
    )

    /**
     * 3-way merge of `children` ID lists. Returns:
     *   (local ∪ remote_added) − remote_removed
     * where remote_added = remote − base and remote_removed = base − remote.
     *
     * Behavior:
     * - [base] is null (legacy / no session tracking): returns [local] unchanged.
     * - [base] equals [remote] (no concurrent edit): returns [local].
     * - Otherwise: keeps everything in [local], appends remote-only additions
     *   in their relative remote order at the end, and drops items removed by
     *   remote even if local still had them.
     */
    private fun mergeContainedNotes(
        local: List<String>,
        base: List<String>?,
        remote: List<String>,
        // Ids that must NOT be treated as remote-removed even when `base` has them
        // and `remote` doesn't -- live "strays" a stale-remote write clobbered out
        // of the parent's `children`. Not a deletion to honor; the originator's own
        // line to re-link. Without this, an originator's auto-heal save drops its
        // own line and writes nothing. Empty ⇒ the plain 3-way behavior.
        keep: Set<String> = emptySet(),
    ): List<String> {
        if (base == null) return local
        // Fast path: no concurrent edit since base was captured. Skip the Set
        // construction — this is the dominant case in practice.
        if (base == remote) return local

        val baseSet = base.toSet()
        val remoteSet = remote.toSet()
        val localSet = local.toSet()
        val remoteRemoved = baseSet - remoteSet - keep

        // Start from local order, minus anything the remote removed.
        val result = ArrayList<String>(local.size + remote.size)
        for (id in local) if (id !in remoteRemoved) result.add(id)
        // Insert each remote-added item at its position RELATIVE TO THE REMOTE ORDER
        // -- right after its nearest preceding remote neighbor that's already placed
        // (or at the front if none). Anchored, not appended-at-end: both clients
        // derive the same anchor from the shared remote list, so concurrent inserts
        // converge in place (non-conflicting) or land adjacent (conflicting), without
        // a position key. Mirror of web mergeContainedNotes.
        for (r in remote.indices) {
            val id = remote[r]
            if (id in baseSet || id in localSet) continue // not a remote add
            var insertAt = 0
            for (k in r - 1 downTo 0) {
                val idx = result.indexOf(remote[k])
                if (idx >= 0) {
                    insertAt = idx + 1
                    break
                }
            }
            result.add(insertAt, id)
        }
        return result
    }

    /**
     * IDs of every doc whose ancestor chain reaches a `children` entry
     * added by a concurrent client at any anchored parent in [bases] — i.e.
     * an item present in that parent's remote `children` but not in
     * its recorded base. Used to extend the surviving set in the planner so
     * the soft-delete pass doesn't wipe subtrees a different client just
     * created.
     *
     * The BFS walks within [existingDescendantIds] so survivors are bounded
     * to the current subtree. Returns an empty set when [bases] is null/empty.
     */
    private fun findConcurrentSubtree(
        bases: Map<String, List<String>>?,
        existingDescendantIds: Set<String>,
        getNote: (String) -> NoteBranch?,
    ): Set<String> {
        if (bases.isNullOrEmpty()) return emptySet()

        // Index the live existing descendants by their `parentId`. This is the same
        // tree-membership source of truth reconstruction uses -- deliberately NOT
        // the parent's `children` list, which a stale-remote merge can clobber
        // (dropping a concurrently-added child out of it while its `parentId` still
        // points into the tree). Keying off `children` here is exactly what let such
        // a "stray" get soft-deleted even though reconstruction still shows it.
        val childrenByParent = HashMap<String, MutableList<String>>()
        for (id in existingDescendantIds) {
            val parent = getNote(id)?.parentId ?: continue
            childrenByParent.getOrPut(parent) { mutableListOf() }.add(id)
        }

        val result = HashSet<String>()
        val queue = ArrayDeque<String>()
        // Seed: any existing child (by `parentId`) of a base-tracked parent that the
        // base snapshot didn't contain is a concurrent addition -- or a stray
        // dropped from that parent's `children` by a prior stale merge. Either way
        // it must survive. A child that IS in base but absent from trackedLines is a
        // genuine user deletion, so it's excluded here and falls through to toDelete.
        for ((parentId, base) in bases) {
            val baseSet = base.toSet()
            for (id in childrenByParent[parentId].orEmpty()) {
                if (id !in baseSet && result.add(id)) queue.addLast(id)
            }
        }
        // A protected concurrent parent's whole subtree survives with it.
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            for (child in childrenByParent[id].orEmpty()) {
                if (result.add(child)) queue.addLast(child)
            }
        }
        return result
    }

    /**
     * Build merge writes that flip `state` for each id. Skips ids absent
     * from NoteStore (defends against the doc being hard-deleted between
     * caller's id-collection and write). Shared by softDeleteNote,
     * undeleteNote, restoreCutDeletedNotes, and buildCutDeleteOps.
     */
    private fun buildStateChangeOps(
        ids: Iterable<String>,
        newState: String?,
        deletionBatchId: String? = null,
    ): List<BatchOp> {
        // Stamp `deletionBatchId` only when entering DELETED; clear it on
        // any other transition (LIVE on undelete, CUT_DELETE on park) so a
        // subsequent re-delete starts a fresh batch. Pass-through writes
        // (newState == DELETED with a null batchId) shouldn't happen but
        // we tolerate them — the field just stays whatever it was.
        val data: Map<String, Any?> = when {
            newState == NoteState.DELETED && deletionBatchId != null -> mapOf(
                "state" to newState,
                "deletionBatchId" to deletionBatchId,
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            newState == NoteState.DELETED -> mapOf(
                "state" to newState,
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            else -> mapOf(
                "state" to newState,
                "deletionBatchId" to null,
                "updatedAt" to FieldValue.serverTimestamp(),
            )
        }
        val ops = mutableListOf<BatchOp>()
        for (id in ids) {
            if (NoteStore.getBranch(id) == null) continue
            ops.add(BatchOp(noteRef(id), data, merge = true))
        }
        return ops
    }

    private suspend fun commitInBatches(operation: String, ops: List<BatchOp>) {
        if (ops.isEmpty()) return
        for (chunk in ops.chunked(MAX_BATCH_SIZE)) {
            val batch = db.batch()
            for (op in chunk) {
                if (op.merge) {
                    batch.set(op.ref, op.data, SetOptions.merge())
                } else {
                    batch.set(op.ref, op.data)
                }
            }
            batch.commit().await()
            FirestoreUsage.recordWrite(operation, FirestoreUsage.WriteType.BATCH_COMMIT, chunk.size)
        }
        // Bump every channel touched by this batch in one merged write.
        // NOTES is always bumped; extras (e.g., alarms inside a save)
        // contribute their own channels.
        val channels = mutableSetOf(UserDocSignal.Channel.NOTES)
        for (op in ops) op.signalChannel?.let { channels.add(it) }
        UserDocSignal.bump(db, requireUserId(), channels)
    }

    companion object {
        private const val TAG = "NoteRepository"
        private const val MAX_BATCH_SIZE = 500
        private const val NOTE_STORE_AWAIT_MS = 1500L
        /**
         * Shorter cap used once the store is already fully loaded. When the
         * initial pull is done, a still-missing child is a genuine orphan (it
         * isn't coming), so waiting the full [NOTE_STORE_AWAIT_MS] before the
         * Firestore one-shot is dead time paid per orphan-bearing note — a view
         * directive can reference dozens. A short grace still covers a delta
         * that's momentarily in flight.
         */
        private const val LOADED_TREE_AWAIT_MS = 250L
    }
}

/**
 * Assemble a user-facing [Note] from a root [NoteBranch] and its resolved
 * lines. Shared by the in-memory heal path and the Firestore one-shot in
 * [NoteRepository.loadNoteFullyAwait] so both produce an identically-shaped Note.
 */
private fun branchToNote(branch: NoteBranch, lines: List<NoteLine>): Note = Note(
    id = branch.id,
    userId = branch.userId,
    parentId = branch.parentId,
    rootId = branch.rootId,
    path = branch.path,
    text = lines.joinToString("\n") { it.content },
    lines = lines,
    state = branch.state,
    showCompleted = branch.showCompleted,
    tags = branch.tags,
    onceCache = branch.onceCache,
    createdAt = branch.createdAt,
    updatedAt = branch.updatedAt,
    deletionBatchId = branch.deletionBatchId,
)

/**
 * Thrown when [NoteRepository.saveNote] aborts because the save
 * would soft-delete an unreasonable number of descendant notes, indicating
 * a likely race condition or stale editor state.
 */
class ContentDropAbortException(message: String) : Exception(message)
