package org.alkaline.taskbrain.data

import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.alkaline.taskbrain.data.NoteStore._notes
import org.alkaline.taskbrain.data.NoteStore.branches
import org.alkaline.taskbrain.data.NoteStore.enqueueSave
import org.alkaline.taskbrain.data.NoteStore.getBranch
import org.alkaline.taskbrain.data.NoteStore.noteSink
import org.alkaline.taskbrain.data.NoteStore.notesNeedingFix
import org.alkaline.taskbrain.data.NoteStore.persistCallback
import org.alkaline.taskbrain.data.NoteStore.setPersistCallback
import org.alkaline.taskbrain.data.NoteStore.updateNote
import org.alkaline.taskbrain.data.NoteStore.updateNoteText
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Singleton reactive store for all notes with reconstructed content.
 * Sync architecture: see `docs/live-cross-platform-sync.md`.
 * - [branches]: every Firestore doc indexed by id
 * - [_notes]: top-level notes with content reconstructed from their tree
 */
object NoteStore {
    private const val TAG = "NoteStore"

    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    val notes: StateFlow<List<Note>> = _notes.asStateFlow()

    /** IDs of notes whose content changed in the most recent incremental snapshot. */
    private val _changedNoteIds = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val changedNoteIds: SharedFlow<Set<String>> = _changedNoteIds

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun clearError() {
        _error.value = null
    }

    /**
     * Raise a user-visible warning from anywhere in the data layer. The
     * ViewModel's `NoteStore.error` collector routes it to
     * `directiveManager.setSaveWarning` which pops the warning dialog —
     * same channel the reconstruction errors used to flow through.
     */
    fun raiseWarning(message: String) {
        _error.value = message
    }

    /**
     * IDs of top-level notes whose reconstruction had to auto-heal a
     * discrepancy (orphan ref dropped or stray child appended). The editor
     * shows the healed content; saving a note in this set writes the fix
     * back to Firestore and removes it from the set on the next snapshot.
     */
    private val _notesNeedingFix = MutableStateFlow<Set<String>>(emptySet())
    val notesNeedingFix: StateFlow<Set<String>> = _notesNeedingFix.asStateFlow()

    /** All notes from Firestore, indexed by ID (including descendants). */
    private val branches = mutableMapOf<String, NoteBranch>()

    /**
     * Guards [branches] against data races between the Firestore listener
     * (main thread) and save operations (IO dispatcher). Reads use the read
     * lock for concurrent throughput; snapshot handlers use the write lock.
     */
    private val rawNotesLock = ReentrantReadWriteLock()

    /** Owns the signal+pull/hydrate/detect/foreground machinery. NoteStore
     *  provides the cache shape via [noteSink]. */
    private val noteSink = object : DeltaPullEngine.DeltaPullSink<NoteBranch> {
        override fun applyFullPull(items: List<NoteBranch>) {
            rawNotesLock.write {
                branches.clear()
                for (note in items) branches[note.id] = note
                rebuildAll()
            }
        }

        override fun applyDelta(items: List<NoteBranch>) {
            if (items.isEmpty()) return
            // The delta query re-fetches with a 5s watermark overlap
            // (DeltaPullEngine.overlapBuffered), so every pull re-delivers the
            // most-recently-updated docs byte-identical. A branch whose updatedAt
            // is unchanged is the same version — its reconstruction can't have
            // changed, so there is nothing to rebuild or notify. Emitting those as
            // "changed" spuriously invalidated cold-start snapshots (dirtying a
            // dashboard's own snapshot every session), busted directive caches,
            // and triggered editor reloads. updatedAt is Firestore's per-write
            // version marker: an equal updatedAt means the same version.
            val changedRoots = mutableSetOf<String>()
            rawNotesLock.write {
                for (note in items) {
                    val existing = branches[note.id]
                    branches[note.id] = note
                    val changed = existing == null ||
                        note.updatedAt == null ||
                        existing.updatedAt != note.updatedAt
                    if (changed) changedRoots.add(note.rootId ?: note.id)
                }
                if (changedRoots.isNotEmpty()) rebuildAffected(changedRoots)
            }
            if (changedRoots.isNotEmpty()) {
                _changedNoteIds.tryEmit(changedRoots)
            }
        }

        override fun localCount(): Long = rawNotesLock.read { branches.size.toLong() }

        override fun raiseSyncWarning(message: String) {
            _error.value = message
        }

        override fun clearSyncWarning() {
            _error.value = null
        }
    }

    private val pullEngine = DeltaPullEngine(
        channel = UserDocSignal.Channel.NOTES,
        tag = "NoteStore",
        collectionRef = { db, uid -> db.collection("notes").whereEqualTo("userId", uid) },
        parse = ::parseNote,
        updatedAt = { it.updatedAt },
        sink = noteSink,
    )

    /** In-flight saves keyed by noteId, so loaders can await before reading. */
    private val pendingSaves = mutableMapOf<String, Deferred<Unit>>()

    /**
     * Serializes all save operations so concurrent saves of different notes
     * (e.g., A's autosave on tab switch racing B's autosave after a cross-note
     * paste) run sequentially rather than overlapping on shared state. See
     * [enqueueSave] for rationale.
     */
    private val saveQueueMutex = Mutex()
    private val enqueueSaveSeq = java.util.concurrent.atomic.AtomicLong(0)

    /**
     * Debounced fire-and-forget save. Set via [setPersistCallback] during app init.
     * Called automatically by [updateNote] to ensure every local edit reaches Firestore.
     * Debouncing prevents stale-content races: if the user types "4" then "5" quickly,
     * only one save fires with the final content ("4 5"), not two competing saves.
     * Callers with their own structured save pass `persist = false` to avoid double-writes.
     */
    private var persistCallback: ((noteId: String, content: String) -> Unit)? = null
    private val pendingPersistContent = mutableMapOf<String, String>()
    private val pendingPersistRunnables = mutableMapOf<String, Runnable>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private const val PERSIST_DEBOUNCE_MS = 500L
    /** Cap for waiting on the listener to surface a specific note. */
    private const val NOTE_STORE_AWAIT_MS = 1500L

    fun setPersistCallback(callback: (noteId: String, content: String) -> Unit) {
        persistCallback = callback
    }

    /**
     * Schedule a debounced Firestore save. Each call captures the content and
     * replaces any pending save for this note. When the debounce fires, it saves
     * the LAST captured content — never re-reads from NoteStore, which might have
     * been overwritten by the collection listener.
     */
    private fun debouncePersist(noteId: String, content: String) {
        pendingPersistContent[noteId] = content
        // Cancel any previously scheduled persist for this note
        pendingPersistRunnables.remove(noteId)?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingPersistRunnables.remove(noteId)
            val savedContent = pendingPersistContent.remove(noteId) ?: return@Runnable
            persistCallback?.invoke(noteId, savedContent)
        }
        pendingPersistRunnables[noteId] = runnable
        mainHandler.postDelayed(runnable, PERSIST_DEBOUNCE_MS)
    }

    /**
     * Idempotent. Hands the user-doc signal subscription, hydrate, delta
     * pull, count() detection, and foreground observer over to
     * [DeltaPullEngine]. Re-calling after a successful start is a no-op.
     */
    fun start(db: FirebaseFirestore, userId: String) {
        pullEngine.start(db, userId)
    }

    /** Returns after the initial hydrate+pull completes. */
    suspend fun ensureLoaded() = pullEngine.ensureLoaded()

    /** Whether the initial pull has completed. */
    fun isLoaded(): Boolean = pullEngine.isLoaded()

    /** Test seam: invoke applyDelta directly without going through the
     *  engine's pull machinery. Used by unit tests that pin the
     *  rebuildAffected → changedNoteIds emission contract. */
    @androidx.annotation.VisibleForTesting
    internal fun applyDeltaForTest(notes: List<NoteBranch>) {
        noteSink.applyDelta(notes)
    }

    /**
     * Apply a just-committed LOCAL write OPTIMISTICALLY — merge [branches] into the
     * raw map and rebuild the affected roots, exactly as the Firestore echo would,
     * so the acting client sees its own create / soft-delete / undelete WITHOUT the
     * network round-trip (the local-first principle). Because the branches live in
     * the map, the note survives a later full-pull (unlike a bare [addNote]), and
     * the real echo (server `updatedAt`) reconciles idempotently via the
     * rebuild's replace-by-id. Pass `updatedAt = null` on the branches so the
     * rebuild isn't dedup-skipped. Cross-platform mirror: web NoteStore.applyLocalWrite.
     */
    fun applyLocalWrite(branches: List<NoteBranch>) {
        noteSink.applyDelta(branches)
    }

    /** Stop listening and clear all data (e.g., on logout). */
    fun clear() {
        pullEngine.clear()
        rawNotesLock.write { branches.clear() }
        pendingPersistContent.clear()
        pendingPersistRunnables.clear()
        mainHandler.removeCallbacksAndMessages(null)
        // persistCallback is NOT cleared: it's set once in CurrentNoteViewModel.init
        // (which doesn't re-run on sign-out → sign-in within the same Activity), and
        // the callback dispatches via FirebaseAuth.currentUser at fire time, so it
        // works correctly under the new user. Nulling it here silently breaks saves
        // after re-login.
        _notes.value = emptyList()
        _error.value = null
        _notesNeedingFix.value = emptySet()
    }

    /** Clear a note from [notesNeedingFix] (e.g., after a successful save). */
    fun markNoteFixed(noteId: String) {
        val current = _notesNeedingFix.value
        if (noteId !in current) return
        _notesNeedingFix.value = current - noteId
    }

    /**
     * Update a note locally and (by default) persist to Firestore.
     * Marks the note as "hot" so the collection listener won't overwrite it.
     *
     * @param persist If true (default), fires a background Firestore save via [persistCallback].
     *   Pass false when the caller has its own structured save (e.g., saveNote).
     */
    fun updateNote(noteId: String, updatedNote: Note, persist: Boolean = true) {
        val current = _notes.value
        val index = current.indexOfFirst { it.id == noteId }
        if (index >= 0) {
            _notes.value = current.toMutableList().apply { set(index, updatedNote) }
            if (persist) {
                debouncePersist(noteId, updatedNote.text)
            }
        }
    }

    /**
     * Optimistic text-only update for save paths. Skips when the in-memory
     * text already matches so listeners don't recompose for no-op writes.
     * Always [persist]=false — the caller drives the structured save.
     *
     * Only advances [Note.text]; [Note.lines] stays stale until the next
     * reconstruction (per D6 — `lines` is the save layer's responsibility).
     */
    fun updateNoteText(noteId: String, text: String) {
        val existing = getNote(noteId) ?: return
        if (existing.text == text) return
        updateNote(noteId, existing.copy(text = text), persist = false)
    }

    /**
     * `children` snapshot for [rootId] and every live descendant
     * under it, keyed by id. Editors capture this at edit-session start so
     * the 3-way merge in [NoteRepository.planSave] runs
     * uniformly at every depth (concurrent additions another client made
     * under any descendant survive, not just additions to the root). Returns
     * an empty Map if the root isn't loaded yet.
     */
    fun snapshotChildrenBases(rootId: String): Map<String, List<String>> = rawNotesLock.read {
        val result = HashMap<String, List<String>>()
        branches[rootId]?.let { result[rootId] = it.children.toList() }
        for (id in descendantIdsOf(rootId, branches)) {
            branches[id]?.let { result[id] = it.children.toList() }
        }
        result
    }

    /** Mirrors web NoteStore.pendingCuts — see that file for full rationale. */
    private val pendingCuts = ConcurrentHashMap<String, String>()

    /** Add a cut line's id + content to the reclaim buffer. */
    fun recordCut(lineId: String, content: String) {
        pendingCuts[lineId] = content
    }

    /**
     * Find a pendingCut with matching content; remove it from the buffer and
     * return its lineId. Returns `null` on miss (the paste then falls back
     * to sentinel allocation). Removal is one-shot so duplicate-content
     * paste doesn't double-claim a single cut line.
     */
    fun tryReclaim(content: String): String? {
        for ((lineId, c) in pendingCuts) {
            if (c == content) {
                pendingCuts.remove(lineId)
                return lineId
            }
        }
        return null
    }

    /** Snapshot of pending cuts for save planning. */
    fun getPendingCuts(): Map<String, String> = pendingCuts.toMap()

    /** Drop a single entry — used after the cut-delete write commits. */
    fun clearPendingCut(lineId: String) {
        pendingCuts.remove(lineId)
    }

    /** Test-only hatch — singleton state leaks across tests. */
    @androidx.annotation.VisibleForTesting
    fun clearPendingCutsForTest() {
        pendingCuts.clear()
    }

    /** Add a new note to the reconstructed list. */
    fun addNote(note: Note) {
        _notes.value = _notes.value + note
    }

    /** Remove a note from the reconstructed list by ID. */
    fun removeNote(noteId: String) {
        val filtered = _notes.value.filter { it.id != noteId }
        if (filtered.size != _notes.value.size) {
            _notes.value = filtered
        }
    }

    /**
     * The note as the user sees it — **fully reconstructed** as a [Note]:
     * `text` joins the root branch's first line + every descendant branch's
     * content (with per-depth indents), and `lines` is the per-line list
     * (or `null` when reconstruction had to heal a structural issue —
     * mirrors the legacy null-on-fix contract). Reflects optimistic
     * [updateNoteText] writes that the save path applies before Firestore
     * confirms (only `text` advances; `lines` lags until the next
     * reconstruction).
     *
     * Returns null if [noteId] isn't a top-level (root) note — children
     * are only reachable via [getBranch].
     *
     * **Don't confuse with [getBranch]** — that returns the raw Firestore-
     * stored doc whose `selfLine` field is the first line only. Mixing the
     * two when comparing against an editor's full text was the root of the
     * 581c5a1 regression; the new type distinction in Landing 1b prevents
     * that confusion at the type level.
     */
    fun getNote(noteId: String): Note? =
        _notes.value.find { it.id == noteId }

    /**
     * The raw Firestore doc by ID, **unreconstructed**. The returned
     * `NoteBranch.content` is the doc's `content` field as stored — i.e. the
     * **first line only** for a multi-line note (per the foundational
     * invariant: additional lines are separate child docs). Includes
     * notes filtered from the top-level list (children, deleted, etc.).
     * Does NOT reflect [updateNoteText] optimistic writes —
     * those only mutate the reconstructed list.
     *
     * Use this when you actually need the per-doc Firestore field
     * (e.g., `children`, `parentId`, deletion state). **Don't
     * use [getBranch]`.content` as a comparison anchor against an
     * editor's joined multi-line text** — they're different shapes,
     * and (separately) raw notes don't see optimistic writes. That
     * conflation is the 581c5a1 bug; see the post-mortem.
     */
    fun getBranch(noteId: String): NoteBranch? = rawNotesLock.read { branches[noteId] }

    /**
     * The reconstructed subtree rooted at [branchId] as a standalone [Note] —
     * works for ANY live branch, including a CHILD deep in a note's tree (unlike
     * [getNote], which is root-only). Resolves the branch's original root via
     * [getBranch], reconstructs THAT root's [Note] (so optimistic [updateNoteText]
     * writes are reflected), then slices + re-roots the subtree via
     * [Note.extractSubtree] (real parent/root preserved for save-back). Returns
     * null if the branch is unknown/dead or its root isn't currently
     * reconstructable. Backs the `branch(...)` builtin's editable sessions; see
     * `docs/hopper.md`.
     */
    fun getSubtreeNote(branchId: String): Note? {
        val branch = getBranch(branchId) ?: return null
        if (!isLive(branch.state)) return null
        val rootId = branch.rootId ?: branchId
        return getNote(rootId)?.extractSubtree(branchId)
    }

    /**
     * Optimistic post-save push of the editor's AUTHORITATIVE post-save lines into
     * the reconstructed store, so readers see the final `.lines` (and tab-bearing
     * `.text`) at the first emit — instead of the stale-`.lines` D6 gap that made
     * consumers (hopper views) depend on the Firestore echo's reconstruction to
     * catch up. The editor already holds these lines and this runs once per save
     * (never per keystroke), so there's no reconstruction cost — D6's rationale
     * doesn't apply here. The own-echo rebuild is content-identical, so readers
     * observe ONE transition.
     *
     * [backingId] is the note the editor saved. It may be a root (main editor,
     * normal embedded note, or `hopper(note(...))`) — the whole reconstructed note
     * is replaced — or a CHILD subtree (`hopper(branch(...))`), in which case the
     * lines are spliced back into their root (re-tabbed to root depth, the child's
     * real parent restored) since the hopper builtin re-evaluates against roots.
     *
     * [lines] are TAB-BEARING NoteLines (depth encoded as leading tabs, matching
     * reconstruction), built from the editor's own line states via
     * [EditorState.toSavedLines]. No-op if the backing note's root isn't currently
     * reconstructed. Cross-platform mirror: web NoteStore.pushSavedLines.
     */
    /** Number of leading tab characters (the reconstruction's depth encoding).
     *  Mirror: web NoteStore.ts leadingTabCount. */
    private fun leadingTabCount(content: String): Int {
        var n = 0
        while (n < content.length && content[n] == '\t') n++
        return n
    }

    fun pushSavedLines(backingId: String, lines: List<NoteLine>) {
        val rootId = getBranch(backingId)?.rootId ?: backingId
        val rootNote = getNote(rootId) ?: return

        if (rootId == backingId) {
            updateNote(
                rootId,
                rootNote.copy(text = lines.joinToString("\n") { it.content }, lines = lines),
                persist = false,
            )
            return
        }

        // Child backing: splice the subtree lines into the root's line list,
        // replacing the old subtree span (backingId + its contiguous descendants).
        val rootLines = rootNote.lines ?: return
        val startIdx = rootLines.indexOfFirst { it.branchId == backingId }
        if (startIdx < 0) return
        val childTabs = leadingTabCount(rootLines[startIdx].content)
        val realParent = rootLines[startIdx].parentBranchId
        val subtreeIds = hashSetOf(backingId)
        var endIdx = startIdx + 1
        while (endIdx < rootLines.size && rootLines[endIdx].parentBranchId in subtreeIds) {
            subtreeIds.add(rootLines[endIdx].branchId)
            endIdx++
        }
        val spliced = lines.mapIndexed { i, l ->
            val body = l.content.trimStart('\t')
            val tabs = if (i == 0) childTabs
            else leadingTabCount(l.content) + childTabs + 1
            NoteLine(
                "\t".repeat(tabs) + body,
                l.branchId,
                parentBranchId = if (i == 0) realParent else l.parentBranchId,
            )
        }
        val newRootLines = rootLines.subList(0, startIdx) + spliced + rootLines.subList(endIdx, rootLines.size)
        updateNote(
            rootId,
            rootNote.copy(text = newRootLines.joinToString("\n") { it.content }, lines = newRootLines),
            persist = false,
        )
    }

    /**
     * Reconstruct a note's lines from the in-memory branch tree — the same walk
     * [rebuildAllNotes] runs, but for a single note and returning the HEALED
     * result (orphan dropped / stray appended) that [getNote]`.lines` nulls out
     * per the null-on-fix contract.
     *
     * Used by [NoteRepository.loadNoteFullyAwait] to avoid a redundant Firestore
     * round-trip for a healed note: once the store is loaded, [branches] is the
     * authoritative full-pull data, so reconstructing from it yields the same
     * lines the Firestore fallback would produce — without the network. Returns
     * null if the note isn't in [branches]. Callers must gate on [isLoaded] so a
     * mid-load partial tree doesn't produce a spuriously-healed result.
     */
    fun reconstructLinesFromCache(noteId: String): List<NoteLine>? = rawNotesLock.read {
        val branch = branches[noteId] ?: return@read null
        val childrenByParent = indexChildrenByParent(branches)
        reconstructNoteLines(branch, branches, childrenByParent).first
    }

    /**
     * Undo an optimistic [pushSavedLines] / [updateNoteText] by re-deriving the note's
     * reconstructed lines from the authoritative raw branch tree ([branches]) — which
     * a save that aborted (e.g. the flatten guard) never wrote. Restores local state
     * to what's actually persisted instead of leaving the rejected optimistic edit in
     * [_notes], where a later reopen would show it. Only [_notes] is touched by the
     * optimistic push, so the raw tree is a clean source.
     */
    fun revertOptimisticLines(noteId: String) {
        val lines = reconstructLinesFromCache(noteId) ?: return
        pushSavedLines(noteId, lines)
    }

    /** Find a note by its path from in-memory data. */
    fun getNoteByPath(path: String): NoteBranch? = rawNotesLock.read {
        branches.values.find { it.path == path && isLive(it.state) }
    }

    /** IDs of all non-deleted descendants of [noteId] from in-memory state. */
    fun getDescendantBranchIds(noteId: String): Set<String> = rawNotesLock.read {
        descendantIdsOf(noteId, branches)
    }

    /** IDs of all descendants of [noteId] including deleted ones. */
    fun getAllDescendantIds(noteId: String): Set<String> = rawNotesLock.read {
        descendantIdsOf(noteId, branches, includeDeleted = true)
    }

    /**
     * Live descendants of [rootId] grouped by parent id. Used by the
     * save-side null-id recovery to look up candidate matches in O(1).
     * Mirrors the web [NoteStore.getLiveDescendantsByParent].
     */
    fun getLiveDescendantsByParent(rootId: String): Map<String, ArrayDeque<NoteBranch>> = rawNotesLock.read {
        val byParent = HashMap<String, ArrayDeque<NoteBranch>>()
        for (id in descendantIdsOf(rootId, branches)) {
            val d = branches[id] ?: continue
            val p = d.parentId ?: continue
            byParent.getOrPut(p) { ArrayDeque() }.addLast(d)
        }
        byParent
    }

    /** In-memory note by ID, falling back to Firestore if not cached. */
    suspend fun getNoteOrLoad(noteId: String, repository: NoteRepository): NoteBranch? =
        getBranch(noteId) ?: repository.loadNoteById(noteId).getOrNull()

    /** In-memory top-level notes, falling back to Firestore if empty. */
    suspend fun getNotesOrLoad(repository: NoteRepository): List<Note> =
        notes.value.ifEmpty {
            repository.loadAllUserNotes().getOrNull()?.map { it.toNote() } ?: emptyList()
        }

    /** Track an in-flight save so loaders can await it before reading from Firestore. */
    fun trackSave(noteId: String, deferred: Deferred<Unit>) {
        pendingSaves[noteId] = deferred
    }

    /** Await any pending save for a noteId. Call before loading from Firestore. */
    suspend fun awaitPendingSave(noteId: String) {
        val pending = pendingSaves[noteId] ?: return
        try {
            pending.await()
        } finally {
            if (pendingSaves[noteId] === pending) {
                pendingSaves.remove(noteId)
            }
        }
    }

    /**
     * Suspend until [noteId] AND every doc it references (transitively
     * via `children`) is loaded into [branches], or [timeoutMs]
     * elapses. Editors call this at session start so the listener has a
     * chance to deliver the whole tree before we fall through to a
     * Firestore one-shot read.
     *
     * Why walk the full tree, not just the parent: the listener / delta
     * pull can deliver a parent doc before all its children land in
     * branches. Returning true on parent-only means a session can
     * initialize from a partial tree — the user then edits over children
     * that still exist server-side, and the next save treats them as
     * deletions — the editor state is already wrong by then. Genuine orphan
     * refs (referenced ids that
     * never appear in Firestore at all) time out and route through the
     * Firestore-only fallback in `loadNoteAwait`.
     */
    suspend fun awaitNoteLoaded(noteId: String, timeoutMs: Long = NOTE_STORE_AWAIT_MS): Boolean {
        fun fullyLoaded(): Boolean = rawNotesLock.read {
            val root = branches[noteId] ?: return@read false
            val visited = HashSet<String>().apply { add(root.id) }
            val stack = ArrayDeque<NoteBranch>().apply { addLast(root) }
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                for (childId in current.children) {
                    if (childId.isEmpty()) continue
                    val child = branches[childId] ?: return@read false
                    if (visited.add(childId)) stack.addLast(child)
                }
            }
            true
        }

        if (fullyLoaded()) return true
        awaitPendingSave(noteId)
        if (fullyLoaded()) return true
        return withTimeoutOrNull(timeoutMs) {
            changedNoteIds.first { fullyLoaded() }
            true
        } ?: false
    }

    /**
     * Run [operation] after every previously enqueued save has settled.
     *
     * Cross-note operations (cut/paste, move) leave shared docs in flight
     * between two trees. Two concurrent `saveNote` transactions
     * computing `existingDescendantIds` / `toDelete`
     * from the same NoteStore snapshot can clobber each other — e.g., A's
     * save soft-deletes the moved doc after B has already reparented it.
     * Serializing through this queue means each save reads NoteStore after
     * the prior save's write has committed (and Firestore's local cache
     * reflects it), so the second save sees the up-to-date tree.
     *
     * A failure in one operation does not block subsequent operations —
     * [Mutex.withLock] releases the lock on either return or exception.
     */
    suspend fun <T> enqueueSave(operation: suspend () -> T): T {
        val seq = enqueueSaveSeq.incrementAndGet()
        Log.d(TAG, "enqueueSave[$seq]: queued (locked=${saveQueueMutex.isLocked})")
        return saveQueueMutex.withLock {
            Log.d(TAG, "enqueueSave[$seq]: running")
            try {
                val result = operation()
                Log.d(TAG, "enqueueSave[$seq]: completed")
                result
            } catch (e: Throwable) {
                Log.w(TAG, "enqueueSave[$seq]: operation threw (${e.javaClass.simpleName})")
                throw e
            }
        }
    }

    // --- Internal reconstruction ---
    // Callers must hold rawNotesLock (write).

    private fun rebuildAll() {
        val result = rebuildAllNotes(branches)
        _notes.value = result.notes
        _notesNeedingFix.value = result.notesNeedingFix
    }

    private fun rebuildAffected(rootIds: Set<String>) {
        val previous = _notes.value
        val result = rebuildAffectedNotes(previous, rootIds, branches)
        val defended = preservePartialReconstructions(previous, result, rootIds)
        if (defended.notes !== _notes.value) {
            _notes.value = defended.notes
        }
        mergeNotesNeedingFix(rootIds, defended.notesNeedingFix)
    }

    /**
     * Guard against partial-snapshot windows where descendants haven't arrived
     * in [branches] yet. If reconstruction would shrink a note from many lines
     * to a near-empty single line, the descendants are likely in flight: keep
     * the previous reconstructed entry unchanged and mark it [notesNeedingFix]
     * so the UI surfaces the inconsistency without wiping the editor.
     *
     * Symptoms we protect against: editor loads the emptied content, then the
     * user autosaves on tab switch and persists the loss.
     */
    private fun preservePartialReconstructions(
        previous: List<Note>,
        result: RebuildResult,
        affectedRootIds: Set<String>,
    ): RebuildResult {
        if (result.notes === previous) return result

        var defendedNotes: MutableList<Note>? = null
        val needsFix = result.notesNeedingFix.toMutableSet()

        for (rootId in affectedRootIds) {
            val prev = previous.find { it.id == rootId } ?: continue
            val next = result.notes.find { it.id == rootId } ?: continue
            if (prev === next) continue

            val prevLineCount = prev.text.lines().size
            val nextLineCount = next.text.lines().size
            // Only defend when we'd drop from a meaningful tree to ≤1 line,
            // AND rootId-indexed descendants still exist in branches (the
            // children are loaded but parentId walking didn't find them,
            // which points to a partial-sync window).
            val suspicious = prevLineCount >= 3 && nextLineCount <= 1 &&
                branches.values.any { it.rootId == rootId && isLive(it.state) }
            if (!suspicious) continue

            Log.w(
                TAG,
                "preservePartialReconstructions: keeping previous content for $rootId " +
                    "(prev=$prevLineCount lines, new=$nextLineCount). " +
                    "rootNoteId descendants present but parentId walk found none — " +
                    "likely partial Firestore sync."
            )

            val list = defendedNotes ?: result.notes.toMutableList().also { defendedNotes = it }
            val idx = list.indexOfFirst { it.id == rootId }
            if (idx >= 0) list[idx] = prev
            needsFix.add(rootId)
        }

        return RebuildResult(
            notes = defendedNotes ?: result.notes,
            notesNeedingFix = needsFix,
        )
    }

    /**
     * For the incremental path only: each rebuild sees only the affected roots,
     * so we merge — clear needsFix for any affected root that now reconstructs
     * cleanly, and add any that newly need fixing.
     */
    private fun mergeNotesNeedingFix(affectedRootIds: Set<String>, stillNeedFix: Set<String>) {
        val current = _notesNeedingFix.value
        val updated = (current - affectedRootIds) + stillNeedFix
        if (updated != current) {
            _notesNeedingFix.value = updated
        }
    }

    // --- Parsing ---

    /**
     * Thrown when a code path that depends on a fully-loaded NoteStore runs
     * before the live listener has received its first snapshot. Save/delete
     * operations read the descendant set from NoteStore — running them before
     * the snapshot has arrived would silently miss soft-deleting removed
     * descendants, leaving orphaned documents in Firestore.
     *
     * The Throwable superclass auto-captures the stack, so [Log.e] on the
     * caller side prints the full call chain.
     */
    class NoteStoreNotLoadedException(
        val operation: String,
        val noteId: String,
    ) : IllegalStateException(
        "[NoteStore not loaded] $operation(noteId=$noteId) ran before the " +
            "live note listener received its first snapshot. " +
            "Save/delete operations read descendants from the in-memory NoteStore; " +
            "running them now would silently miss soft-deleting removed descendants, " +
            "leaving orphaned documents. Try again after the note list has loaded."
    )

    @Suppress("UNCHECKED_CAST")
    /**
     * Snapshot doc → [NoteBranch]. Delegates to Firestore's POJO mapper so new
     * fields on [NoteBranch] are picked up automatically via reflection on the
     * data class — no parallel hand-rolled parser to keep in sync.
     *
     * History: this used to be a manual `Map<String, Any>` extractor. Adding
     * `deletionBatchId` exposed the maintenance hazard — the manual parser
     * silently dropped the new field, breaking the deleted-parent
     * reconstruction path. The mapper here calls the same code that
     * `NoteRepository.toObject(NoteBranch::class.java)` already used elsewhere.
     */
    private fun parseNote(doc: DocumentSnapshot): NoteBranch? {
        return try {
            doc.toObject(NoteBranch::class.java)?.copy(id = doc.id)
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing note ${doc.id}", e)
            _error.value = "Failed to parse note ${doc.id}: ${e.message}"
            null
        }
    }
}
