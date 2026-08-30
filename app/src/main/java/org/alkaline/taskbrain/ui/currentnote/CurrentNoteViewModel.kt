package org.alkaline.taskbrain.ui.currentnote

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.data.Alarm
import org.alkaline.taskbrain.data.AlarmRepository
import org.alkaline.taskbrain.data.AlarmStage
import org.alkaline.taskbrain.data.DeletionSource
import org.alkaline.taskbrain.data.FlattenContext
import org.alkaline.taskbrain.data.FlattenDetection
import org.alkaline.taskbrain.data.FlattenGuard
import org.alkaline.taskbrain.data.FlattenGuardAbortException
import org.alkaline.taskbrain.data.FlattenGuardStore
import org.alkaline.taskbrain.data.normalizedParents
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.structuralSignature
import org.alkaline.taskbrain.data.LineHistoryEntry
import org.alkaline.taskbrain.data.LineHistoryRepository
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteSnapshot
import org.alkaline.taskbrain.data.NoteSnapshotStore
import org.alkaline.taskbrain.data.NoteState
import org.alkaline.taskbrain.data.NoteStatsRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.PrompterAgent
import org.alkaline.taskbrain.data.RecurringAlarmRepository
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.alkaline.taskbrain.dsl.cache.MetadataHasher
import org.alkaline.taskbrain.dsl.directives.DirectiveResultRepository
import org.alkaline.taskbrain.dsl.runtime.NoteRepositoryOperations
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.alkaline.taskbrain.service.AlarmScheduler
import org.alkaline.taskbrain.service.AlarmStateManager
import org.alkaline.taskbrain.service.RecurrenceConfigMapper
import org.alkaline.taskbrain.service.RecurrenceTemplateManager
import org.alkaline.taskbrain.ui.currentnote.components.RecurrenceConfig
import org.alkaline.taskbrain.ui.currentnote.undo.AlarmSnapshot

class CurrentNoteViewModel @JvmOverloads constructor(
    application: Application,
    // External dependencies - injectable for testing, default to real implementations
    private val repository: NoteRepository = NoteRepository(),
    private val statsRepository: NoteStatsRepository = NoteStatsRepository(),
    private val alarmRepository: AlarmRepository = AlarmRepository(),
    private val alarmScheduler: AlarmScheduler = AlarmScheduler(application),
    private val alarmStateManager: AlarmStateManager = AlarmStateManager(application),
    private val sharedPreferences: SharedPreferences = application.getSharedPreferences("taskbrain_prefs", Context.MODE_PRIVATE),
    private val agent: PrompterAgent = PrompterAgent(),
    private val directiveResultRepository: DirectiveResultRepository = DirectiveResultRepository(),
    private val lineHistoryRepository: LineHistoryRepository = LineHistoryRepository(),
    // For testing: provide a way to override noteOperations without Firebase
    private val noteOperationsProvider: (() -> NoteRepositoryOperations?)? = null
) : AndroidViewModel(application) {

    private val recurringAlarmRepository = RecurringAlarmRepository()
    private val templateManager = RecurrenceTemplateManager(recurringAlarmRepository, alarmRepository, alarmStateManager)

    val directiveManager = NoteDirectiveManager(
        scope = viewModelScope,
        repository = repository,
        directiveResultRepository = directiveResultRepository,
        noteOperationsProvider = noteOperationsProvider,
        getCurrentNoteId = { currentNoteId }
    )

    private val _saveStatus = MutableLiveData<UnifiedSaveStatus>()
    val saveStatus: LiveData<UnifiedSaveStatus> = _saveStatus

    // Event emitted when a save completes successfully - allows other screens to refresh
    private val _saveCompleted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val saveCompleted: SharedFlow<Unit> = _saveCompleted.asSharedFlow()

    private val _loadStatus = MutableLiveData<LoadStatus>()
    val loadStatus: LiveData<LoadStatus> = _loadStatus
    
    // Add a LiveData specifically to signal that content has been modified externally (e.g., by AI)
    private val _contentModified = MutableLiveData<Boolean>()
    val contentModified: LiveData<Boolean> = _contentModified
    
    private val _isAgentProcessing = MutableLiveData<Boolean>(false)
    val isAgentProcessing: LiveData<Boolean> = _isAgentProcessing

    val alarmManager = NoteAlarmManager(
        application = application,
        scope = viewModelScope,
        alarmRepository = alarmRepository,
        alarmScheduler = alarmScheduler,
        alarmStateManager = alarmStateManager,
        recurringAlarmRepository = recurringAlarmRepository,
        templateManager = templateManager,
        getCurrentNoteId = { currentNoteId },
        getCurrentNoteLines = { currentNoteLines }
    )

    // Whether the current note is deleted
    private val _isNoteDeleted = MutableLiveData<Boolean>(false)
    val isNoteDeleted: LiveData<Boolean> = _isNoteDeleted

    /**
     * True when the current note's reconstruction had to auto-heal
     * a discrepancy (stray appended or orphan ref dropped). The save
     * button switches to the "needs fix" color and becomes enabled
     * so the user can persist the healed content.
     */
    private val _noteNeedsFix = MutableLiveData<Boolean>(false)
    val noteNeedsFix: LiveData<Boolean> = _noteNeedsFix

    // Per-note toggle: whether completed (checked) lines are visible
    private val _showCompleted = MutableLiveData<Boolean>(true)
    val showCompleted: LiveData<Boolean> = _showCompleted

    /**
     * The main editor's [EditSession], created in Compose ([EditorContentState],
     * over the same editorState/controller) and bridged here so the save
     * orchestration and the external-change reload guard read ONE source of
     * truth (task #30): the session owns the main note's 3-way-merge base, save
     * payload, created-id remap, and the reload body + edit dirtiness — no longer
     * reimplemented de-normalized in this ViewModel. Volatile because the
     * changedNoteIds collector reads `isDirty` off its coroutine.
     *
     * (The Save-button UI still uses the eager `EditorContentState.isSaved` /
     * `_saveStatus` LiveData — see `docs/main-vs-inline-editor.md`. This field is
     * the reload-guard + save-orchestration dirtiness, which the old `@Volatile
     * dirty` duplicated.)
     */
    @Volatile
    var mainSession: EditSession? = null
        private set

    fun attachMainSession(session: EditSession) {
        mainSession = session
    }

    /**
     * Whether a save is currently in flight. The changedNoteIds handler skips
     * while this is true — mirrors the web's `savingRef` pattern — so the
     * echo of our own save can't trigger a reload that races the save's
     * post-completion bookkeeping (noteId reassignment, `_loadStatus` update).
     */
    @Volatile
    private var saving: Boolean = false

    // Current NoteBranch ID being edited — initialized from SharedPreferences so that LiveData
    // exposes the correct value immediately, preventing a race where the sync LaunchedEffect
    // in CurrentNoteScreen sets displayedNoteId to a stale default before loadContent runs.
    // For new users (no stored pref), starts as null/empty — loadContent will create a note.
    //
    // Must be initialized BEFORE `init {}` because the init block launches coroutines
    // that subscribe to StateFlows whose first emission is synchronous; those lambdas
    // dereference currentNoteId and would NPE on the uninitialized JVM backing field.
    private val LAST_VIEWED_NOTE_KEY = "last_viewed_note_id"
    // Last authenticated uid, persisted so the cold-start snapshot path can pick
    // the right per-user snapshot dir before FirebaseAuth has restored its
    // in-memory currentUser (which is async on process start).
    private val LAST_UID_KEY = "last_uid"
    private var currentNoteId = sharedPreferences.getString(LAST_VIEWED_NOTE_KEY, null) ?: ""

    // Expose current note ID for UI (e.g., undo state persistence).
    // Nullable: null means no note loaded yet (new user before first note is created).
    private val _currentNoteIdLiveData = MutableLiveData<String?>(
        sharedPreferences.getString(LAST_VIEWED_NOTE_KEY, null)
    )
    val currentNoteIdLiveData: LiveData<String?> = _currentNoteIdLiveData

    // One-shot "focus this note on its next open" flag. Opening/switching an
    // existing note deliberately leaves the editor unfocused (soft keyboard stays
    // down so more of the note is visible). A BRAND-NEW note is the exception: an
    // empty note has nothing to scan and the intent is to type immediately, so the
    // create sites (the "+" button via markCreatedForFocus, and the first-note-for-
    // new-user path below) flag its id here; CurrentNoteScreen's load effect
    // consumes it once and grabs focus. Plain var (not LiveData): set + read on the
    // main thread, never observed.
    private var pendingFocusNoteId: String? = null

    /** Flag [noteId] to auto-focus the editor on its next open (see [pendingFocusNoteId]). */
    fun markCreatedForFocus(noteId: String) {
        pendingFocusNoteId = noteId
    }

    /**
     * One-shot: true if [noteId] was flagged by [markCreatedForFocus], clearing the
     * flag so the focus grab happens only on the first load after creation.
     */
    fun consumeCreatedFocus(noteId: String): Boolean {
        if (pendingFocusNoteId == noteId) {
            pendingFocusNoteId = null
            return true
        }
        return false
    }

    init {
        directiveManager.start()
        // Start the NoteStore collection listener so notes stay fresh
        val userId = FirebaseAuth.getInstance().currentUser?.uid
        if (userId != null) {
            NoteStore.start(FirebaseFirestore.getInstance(), userId)
            sharedPreferences.edit().putString(LAST_UID_KEY, userId).apply()
        }
        // Wire up the persist callback so every NoteStore.updateNote() automatically
        // saves to Firestore (fire-and-forget). Track in-flight persist jobs so a
        // newer save cancels any older one to prevent stale writes.
        val persistJobs = mutableMapOf<String, kotlinx.coroutines.Job>()
        NoteStore.setPersistCallback { noteId, content ->
            persistJobs[noteId]?.cancel()
            persistJobs[noteId] = viewModelScope.launch {
                NoteStore.enqueueSave { repository.saveNoteFromText(noteId, content) }
                persistJobs.remove(noteId)
            }
        }
        // NoteStore.error is now surfaced globally by MainScreen's Snackbar
        // (see MainScreen.kt). The editor's directiveManager.saveWarning dialog
        // is reserved for directive-save failures originating in this VM
        // (NoteDirectiveManager calls _saveWarning.postValue directly).
        // Update noteNeedsFix when the current note moves in/out of the needs-fix set.
        viewModelScope.launch {
            NoteStore.notesNeedingFix.collect { set ->
                _noteNeedsFix.value = currentNoteId.isNotEmpty() && currentNoteId in set
            }
        }
        // When an edit session ends, refresh the current view
        directiveManager.addSessionEndListener {
            directiveManager.bumpDirectiveCacheGeneration()
        }
        // React to external changes (e.g., web app edits).
        // Two responsibilities:
        // 1. Reload editor if the current note's content changed
        // 2. Invalidate directive cache if any displayed note changed (for view directives)
        viewModelScope.launch {
            NoteStore.changedNoteIds.collect { changedIds ->
                val noteId = currentNoteId.takeIf { it.isNotEmpty() } ?: return@collect

                directiveManager.invalidateDirectivesForChangedNotes(changedIds)

                detectFlattenOnReconstruct(changedIds, noteId)

                // Mark any on-disk snapshot dirty whose main or embedded note
                // just changed remotely, so a future cold start distrusts it and
                // takes the authoritative path. (Changes made while the app was
                // closed aren't seen here — those are caught by the post-hydrate
                // reconcile instead; this is the belt to that's suspenders.)
                currentUserId()?.let { uid ->
                    if (changedIds.isNotEmpty()) {
                        val changedSet = changedIds.toSet()
                        viewModelScope.launch(Dispatchers.IO) {
                            NoteSnapshotStore.invalidateContaining(uid, changedSet)
                        }
                    }
                }

                // Reload editor if the current note itself changed
                if (noteId !in changedIds) return@collect
                // Skip while the user is mid-edit — session.isDirty is the precise
                // baseline comparison (also catches structural-only edits), and
                // replaces the old duplicate @Volatile dirty flag.
                if (mainSession?.isDirty == true) return@collect
                if (saving) return@collect

                val storeNote = NoteStore.getNote(noteId) ?: return@collect
                val current = (_loadStatus.value as? LoadStatus.Success) ?: return@collect

                // Null = note missing OR reconstruction had to heal. Skip the reload
                // either way; falling through to a repo load on every echo would burn
                // a DOC_GET per echo for orphan-bearing notes. Stale view is the
                // accepted trade-off — notesNeedingFix banner is the user-facing cue.
                val storeLines = storeNote.lines ?: return@collect

                // Suppress the note's own echo by comparing STRUCTURE (tab-free text
                // + parentBranchId per line), not the joined string: Note.text
                // re-prefixes depth tabs, so a raw string compare fails to suppress
                // an indented note's self-echo (→ spurious reload → focus loss), and
                // a tab-stripped string compare would miss an external re-indent /
                // reparent. See [structuralSignature].
                if (storeLines.structuralSignature() == current.lines.structuralSignature()) return@collect
                applyNoteContent(
                    noteId, storeLines,
                    isDeleted = storeNote.state == NoteState.DELETED,
                    showCompleted = storeNote.showCompleted,
                )
            }
        }
    }

    /**
     * Saves the current note to Firestore.
     * On success, handles post-save bookkeeping: updating branchIds,
     * notifying the UI, and syncing alarm line content.
     */
    /**
     * Optimistic post-save NoteStore update: push the editor's AUTHORITATIVE
     * tab-bearing lines (via [NoteStore.pushSavedLines]) so readers see the final
     * `.lines` immediately — no dependency on the Firestore echo's reconstruction
     * (the D6 gap that made the hopper flicker). Every line carries a real doc id
     * from creation, so [EditorState.toSavedLines] returns a full list here; the
     * text-only fallback is a bug safety-net for a line that lost its id.
     * [NoteStore.pushSavedLines] handles
     * a root backing (replace) as well as a `branch()` child backing (splice into
     * root), so this one path covers main editor, embedded notes, and hoppers.
     * Mirror: web useSaveCoordinator.pushOptimistic.
     */
    private fun pushOptimisticLines(noteId: String, editorState: EditorState?, fallbackText: String) {
        val saved = editorState?.toSavedLines(noteId)
        if (saved != null) NoteStore.pushSavedLines(noteId, saved)
        else NoteStore.updateNoteText(noteId, fallbackText)
    }

    private suspend fun persistCurrentNote(
        noteId: String,
        trackedLines: List<NoteLine>,
        extraOpsBuilder: NoteRepository.ExtraOpsBuilder?,
        bypassFlattenGuard: Boolean = false,
    ): Result<NoteRepository.SaveResult> {
        Log.d(TAG, "persistCurrentNote($noteId): start (${trackedLines.size} lines)")
        val result = NoteStore.enqueueSave {
            repository.saveNote(
                noteId, trackedLines, extraOpsBuilder, mainSession?.getChildrenBases(),
                bypassFlattenGuard = bypassFlattenGuard,
            )
        }
        result.fold(
            onSuccess = { saveResult ->
                // After a note switch during the save, `currentNoteLines` now
                // holds the new note's lines — writing this save's ids onto it
                // would cross-pollinate. Saved ids are in Firestore; next load
                // picks them up.
                val stillCurrent = currentNoteId == noteId
                alarmManager.syncAlarmLineContent(trackedLines)
                if (stillCurrent) {
                    // See EditSession.refreshChildrenBase.
                    mainSession?.refreshChildrenBase(saveResult.postSaveChildren)
                    mainSession?.markSaved()
                    _saveStatus.value = UnifiedSaveStatus.Saved(noteId)
                    _saveCompleted.tryEmit(Unit)
                    markAsSaved()
                }
            },
            onFailure = { e ->
                Log.e(TAG, "Error saving note", e)
                if (currentNoteId == noteId) {
                    routeSaveFailure(noteId, e, retryWithBypass = {
                        viewModelScope.launch {
                            persistCurrentNote(noteId, trackedLines, extraOpsBuilder, bypassFlattenGuard = true)
                        }
                    })
                }
            }
        )
        return result
    }

    /**
     * Gets the current note ID synchronously.
     */
    fun getCurrentNoteId(): String = currentNoteId

    /**
     * The ViewModel's current view of note lines with their branchIds.
     * Updated on load, save, and when new IDs are assigned.
     * This is the ViewModel's single source of truth for note-line identity.
     */
    private var currentNoteLines: List<NoteLine> = emptyList()

    /**
     * Gets the current tracked lines for cache updates.
     * Returns a copy to prevent external modification.
     */
    fun getTrackedLines(): List<NoteLine> = currentNoteLines

    /**
     * Append each rolled-over occurrence (Phase 6c reconcile, `docs/unified-schedule.md`)
     * to the out-of-tree line-history store. Fire-and-forget in [viewModelScope]; a failed
     * append is logged (the reset line already persisted via the save — history is a side
     * record) rather than blocking the note open. Idempotent at the store: the deterministic
     * `occurrenceId` dedups a re-run.
     */
    fun appendLineHistory(rollovers: List<Pair<String, RecurrenceBookkeeping.OccurrenceRollover>>) {
        if (rollovers.isEmpty()) return
        viewModelScope.launch {
            for ((branchId, r) in rollovers) {
                try {
                    lineHistoryRepository.append(
                        LineHistoryEntry(
                            branchId = branchId,
                            anchorMs = r.anchorMs,
                            glyph = r.glyph,
                            due = r.dueIso,
                            resolvedAt = r.resolvedAtIso,
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "appendLineHistory failed for branchId=$branchId anchor=${r.anchorMs}", e)
                }
            }
        }
    }

    /**
     * Apply resolved note data to the editor: update metadata, lines, load status, and directives.
     * All load paths (dirty cache, NoteStore, Firestore, external change) converge here.
     */
    private fun applyNoteContent(
        noteId: String,
        lines: List<NoteLine>,
        isDeleted: Boolean,
        showCompleted: Boolean,
    ) {
        _isNoteDeleted.value = isDeleted
        _showCompleted.value = showCompleted
        currentNoteLines = lines
        // The 3-way-merge base now lives on the main [EditSession] — captured at
        // session construction (EditorContentState) and refreshed by
        // session.reloadFrom on the Screen's reload effect. No captureLocalBase
        // here.
        val content = lines.joinToString("\n") { it.content }
        _loadStatus.value = LoadStatus.Success(noteId, lines)
        viewModelScope.launch {
            directiveManager.loadDirectiveResults(content, noteId)
            // Refresh the on-disk cold-start snapshot with the freshly reconciled
            // directive results (no-op until the store is loaded).
            persistSnapshotIfLoaded(noteId)
        }
        alarmManager.loadAlarmStates()
    }

    private var recordViewJob: Job? = null

    /** Called only from primary-open code paths, never from the external-change handler. */
    private fun scheduleRecordView(noteId: String) {
        val lastMs = lastViewWriteMs[noteId]
        if (lastMs != null && System.currentTimeMillis() - lastMs < VIEW_COOLDOWN_MS) return

        recordViewJob?.cancel()
        recordViewJob = viewModelScope.launch {
            delay(VIEW_DWELL_MS)
            statsRepository.recordView(noteId).onSuccess {
                lastViewWriteMs[noteId] = System.currentTimeMillis()
            }
        }
    }

    /** Returns per-line branchIds for directive key generation. */
    fun getLineBranchIds(): List<String?> =
        currentNoteLines.map { it.branchId }

    /**
     * Push the current editor content to NoteStore immediately.
     * Called on every user edit so NoteStore always has the latest content.
     * View directives and tab switches just read NoteStore — no flush needed.
     * persist=false because explicit save handles Firestore.
     */
    fun pushContentToNoteStore(noteId: String, content: String) {
        val existing = NoteStore.getNote(noteId) ?: return
        if (existing.text == content) return
        NoteStore.updateNote(noteId, existing.copy(text = content), persist = false)
    }

    /** Auth uid, falling back to the last-known uid pref for the pre-auth window
     *  on cold start (see [LAST_UID_KEY]). */
    private fun currentUserId(): String? =
        FirebaseAuth.getInstance().currentUser?.uid
            ?: sharedPreferences.getString(LAST_UID_KEY, null)

    /**
     * Persist a cold-start snapshot for [noteId] once the note store is loaded
     * (so directive results are the real, reconciled ones — never bootstrap
     * placeholders). Captures the main note's lines (with branchIds), the
     * computed directive results (including the `{view}` result), and the ids of
     * every embedded note so a later remote change can invalidate the snapshot.
     * No-op when the store isn't loaded, the note changed under us, or there's
     * no uid. See [NoteSnapshotStore].
     */
    private fun persistSnapshotIfLoaded(noteId: String) {
        if (!NoteStore.isLoaded()) return
        if (currentNoteId != noteId) return
        val uid = currentUserId() ?: return
        val lines = currentNoteLines
        val content = lines.joinToString("\n") { it.content }
        val results = directiveManager.computeDirectiveResults(content, noteId, lines.map { it.branchId })
        val containedNoteIds = results.values
            .mapNotNull { (it.toValue() as? ViewVal)?.notes }
            .flatten()
            .map { it.id }
            .distinct()
        val snapshot = NoteSnapshot(
            noteId = noteId,
            isDeleted = _isNoteDeleted.value == true,
            showCompleted = _showCompleted.value ?: true,
            lines = lines,
            containedNoteIds = containedNoteIds,
            directiveResults = results,
        )
        viewModelScope.launch(Dispatchers.IO) { NoteSnapshotStore.write(uid, snapshot) }
    }

    /**
     * After a cold-start snapshot paint, reconcile the main note against the
     * authoritative store once it hydrates. The snapshot is last-known-good; a
     * remote edit made while the app was closed isn't reflected until the store
     * loads. `loadNote` waits on the hydrate, so this runs in the background.
     * Re-applies only when the user hasn't started editing and the content
     * actually differs — otherwise just adopts refreshed branchIds.
     */
    private fun reconcileMainNoteAfterHydrate(noteId: String) {
        viewModelScope.launch {
            repository.loadNote(noteId).onSuccess { result ->
                if (currentNoteId != noteId) return@onSuccess
                // Mirror the external-change handler's guard: never clobber
                // unsaved edits or an in-flight save.
                if (mainSession?.isDirty == true || saving) return@onSuccess
                // Structural compare (note-types.md Anti-pattern 5): a joined-string
                // compare both spuriously fires on tab-representation differences and
                // misses an external re-indent/reparent. structuralSignature keys on
                // (tab-free text, parentBranchId) and normalizes the parentIndex vs
                // parentBranchId encoding across sources.
                when {
                    result.lines.structuralSignature() != currentNoteLines.structuralSignature() ->
                        applyNoteContent(noteId, result.lines, result.isDeleted, result.showCompleted)
                    result.lines != currentNoteLines ->
                        currentNoteLines = result.lines
                }
            }
        }
    }

    /**
     * Create a new empty note and invoke [onSuccess] with its id (on the main
     * thread). Backs the status-bar "+ New note" button — the caller navigates to
     * the id. Mirrors [NoteListViewModel.createNote]; on failure logs and no-ops
     * (nothing is created, so nothing to switch to).
     */
    fun createNote(onSuccess: (String) -> Unit) {
        viewModelScope.launch {
            repository.createNote().fold(
                onSuccess = { newId ->
                    Log.d(TAG, "createNote: created $newId")
                    onSuccess(newId)
                },
                onFailure = { e -> Log.e(TAG, "createNote failed", e) },
            )
        }
    }

    fun loadContent(noteId: String? = null, recentTabsViewModel: RecentTabsViewModel? = null) {
        val resolvedId = noteId?.takeIf { it.isNotEmpty() }
            ?: sharedPreferences.getString(LAST_VIEWED_NOTE_KEY, null)

        // On tab switch: invalidate directive cache so view directives re-execute
        // with fresh NoteStore data (pushed by the remember block on every edit).
        if (resolvedId != null && resolvedId != currentNoteId) {
            MetadataHasher.invalidateCache()
            // Leaving the note clears its persistent button result badges.
            directiveManager.clearButtonStates()
            // Don't carry a flatten prompt across a note switch (e.g. a panic save
            // during "close without save" can set one as the screen tears down).
            dismissFlattenGuardPrompt()
            // A flatten acceptance is scoped to the editing session of that note.
            currentNoteId.takeIf { it.isNotEmpty() }?.let { FlattenGuard.clearAccepted(it) }
        }

        if (resolvedId == null) {
            // New user with no notes — create their first note
            _loadStatus.value = LoadStatus.Loading
            viewModelScope.launch {
                repository.createNote().fold(
                    onSuccess = { newId ->
                        Log.d(TAG, "loadContent: created first note for new user: $newId")
                        // Brand-new empty note — focus it on open so the user can type.
                        markCreatedForFocus(newId)
                        loadContent(newId, recentTabsViewModel)
                    },
                    onFailure = { e ->
                        Log.e(TAG, "loadContent: failed to create first note", e)
                        _loadStatus.value = LoadStatus.Error(e)
                    }
                )
            }
            return
        }

        currentNoteId = resolvedId
        _currentNoteIdLiveData.value = currentNoteId
        _noteNeedsFix.value = resolvedId in NoteStore.notesNeedingFix.value

        // A leftover Saved status from the old note blocks the external
        // change detector (NoteStore collector) for the new note.
        _saveStatus.value = UnifiedSaveStatus.Idle

        // Capture noteId for all coroutines in this method. currentNoteId is a mutable
        // field that changes on the next loadContent call, so coroutines MUST NOT read it.
        val noteId = resolvedId

        Log.d(TAG, "loadContent: switching to noteId=$noteId, storeNotes=${NoteStore.notes.value.size}")

        // Save the current note as the last viewed note
        sharedPreferences.edit().putString(LAST_VIEWED_NOTE_KEY, noteId).apply()

        // Reset note lines for the new note
        currentNoteLines = emptyList()

        // Clear expanded state from previous note
        directiveManager.clearExpandedState()

        // --- Tab-switch loading priority (mirrors web's useEditor pattern) ---
        // 1. Dirty editor cache: restore unsaved edits immediately (user's in-progress work)
        // 2. NoteStore: always-fresh reconstructed content (instant, no Firestore round-trip)
        // 3. Firestore: canonical load with full noteId mappings
        //
        // The RecentTabsViewModel cache stores NoteLine[] with per-line noteId mappings.
        // It is ONLY used for dirty notes (unsaved edits).
        // For clean notes, NoteStore has the canonical content and Firestore provides
        // noteId mappings in a background refresh.

        // Path 1: Dirty editor cache — restore unsaved edits
        val cached = recentTabsViewModel?.getCachedContent(noteId)
        if (cached != null && cached.isDirty) {
            Log.d(TAG, "loadContent: restoring dirty editor cache for $noteId")
            applyNoteContent(
                noteId, cached.noteLines,
                isDeleted = cached.isDeleted,
                showCompleted = NoteStore.getNote(noteId)?.showCompleted ?: true,
            )
            scheduleRecordView(noteId)

            // Background refresh for proper noteId mappings (the fire-and-forget save
            // may have created new child notes with IDs we don't have yet)
            val cachedSig = cached.noteLines.structuralSignature()
            viewModelScope.launch {
                repository.loadNote(noteId).onSuccess { result ->
                    if (noteId != currentNoteId) return@onSuccess
                    // Structural compare (note-types.md Anti-pattern 5) — see reconcile.
                    if (result.lines.structuralSignature() == cachedSig) {
                        // Content matches — update noteId mappings without changing editor
                        currentNoteLines = result.lines
                    }
                }
            }
            return
        }
        // Clean cache entries are not useful — NoteStore has fresher data
        recentTabsViewModel?.invalidateCache(noteId)

        // Path 0: on-disk snapshot — cold-start fast paint. The note store's
        // full-collection hydrate holds Firestore's single worker for ~1.4s at
        // launch, so Paths 2/3 both stall behind it. A snapshot is plain local
        // file IO (no Firestore, no auth, no shared worker), so the note + its
        // embedded view paint in tens of ms. Only on cold start (store not
        // loaded) and only for a non-dirty snapshot (a remote change since the
        // snapshot was written marks it dirty — distrust it and take the slow,
        // authoritative path). The view reconciles via applyNoteContent's
        // loadDirectiveResults; the main note reconciles via the background
        // loadNote below once the store hydrates.
        if (!NoteStore.isLoaded()) {
            val uid = currentUserId()
            val snapshot = uid?.let { NoteSnapshotStore.read(it, noteId) }
            if (snapshot != null && !snapshot.dirty) {
                Log.d(TAG, "loadContent: cold-start snapshot serve for $noteId (${snapshot.lines.size} lines, ${snapshot.directiveResults.size} directives, ${snapshot.containedNoteIds.size} embedded notes)")
                directiveManager.primeBootstrapResults(noteId, snapshot.directiveResults)
                applyNoteContent(noteId, snapshot.lines, snapshot.isDeleted, snapshot.showCompleted)
                scheduleRecordView(noteId)
                reconcileMainNoteAfterHydrate(noteId)
                return
            }
        }

        // Path 2: NoteStore — instant display from the collection listener's data.
        // Requires both the raw note AND a structured line list with full branchIds
        // (getNoteLinesById walks the parent/child tree). If either is missing,
        // fall through to Path 3 — never synthesize null child branchIds, since
        // the editor is supposed to carry real IDs end-to-end and a null arrival
        // at save forces reconcile-by-content to recover them.
        val storeNote = NoteStore.getNote(noteId)
        val storeLines = storeNote?.lines
        if (storeNote != null && storeLines != null) {
            Log.d(TAG, "loadContent: using NoteStore content for $noteId (${storeLines.size} lines)")
            applyNoteContent(
                noteId, storeLines,
                isDeleted = storeNote.state == NoteState.DELETED,
                showCompleted = storeNote.showCompleted,
            )
            scheduleRecordView(noteId)
            return
        }

        // Path 3: Firestore — full load (first visit, store not ready, or
        // store had the note but couldn't reconstruct its line tree).
        Log.d(TAG, "loadContent: cache miss for $noteId, fetching from Firebase")

        // Cache miss - fetch from Firebase
        _loadStatus.value = LoadStatus.Loading

        viewModelScope.launch {
            val result = repository.loadNote(noteId)
            result.fold(
                onSuccess = { (loadedLines, isDeleted, showCompleted) ->
                    applyNoteContent(noteId, loadedLines, isDeleted, showCompleted)
                    scheduleRecordView(noteId)
                },
                onFailure = { e ->
                    if (isPermissionDenied(e)) {
                        // Note belongs to a different user (stale SharedPreferences
                        // from a previous sign-in). Clear the stale pref and create
                        // a fresh note for the current user.
                        Log.w(TAG, "Permission denied loading note $noteId — creating new note for current user")
                        sharedPreferences.edit().remove(LAST_VIEWED_NOTE_KEY).apply()
                        loadContent(null, recentTabsViewModel)
                    } else {
                        Log.e(TAG, "Error loading note", e)
                        _loadStatus.value = LoadStatus.Error(e)
                    }
                }
            )
        }
    }

    private fun isPermissionDenied(e: Throwable): Boolean {
        val firestoreException = e as? FirebaseFirestoreException
            ?: e.cause as? FirebaseFirestoreException
        return firestoreException?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
    }

    /**
     * Updates currentNoteLines from raw content using content-based matching.
     * Used as a fallback when editor branchIds are not available — currently the
     * agent-rewrite path, which hands back a plain-text rewrite with no line
     * identity information. Any unmatched-non-empty line loses its noteId; the
     * save layer then allocates fresh docs (losing alarm bindings, etc.). A
     * structured agent output API would remove this lossy reconciliation.
     *
     * Delegates to the shared [reconcileLineNoteIds] / [enforceParentNoteId] helpers.
     */
    fun updateTrackedLines(newContent: String) {
        val newLinesContent = newContent.lines()
        val oldLines = currentNoteLines

        if (oldLines.isEmpty()) {
            // This path allocates null branchIds for every line except the root —
            // if any save fires off this state, the save layer has to recover ids
            // via content match (reconcileNullNoteIdsByContent). Log loudly so
            // the caller that hit the empty-oldLines race shows up in logs.
            Log.w(
                TAG,
                buildUpdateTrackedLinesDiagnostics(
                    reason = "oldLines is empty at updateTrackedLines entry",
                    oldLines = emptyList(),
                    newLinesContent = newLinesContent,
                    unmatched = newLinesContent.mapIndexedNotNull { i, c ->
                        if (c.isNotEmpty() && i != 0) i to c else null
                    },
                ),
                Throwable("updateTrackedLines stack")
            )
            currentNoteLines = newLinesContent.mapIndexed { index, content ->
                NoteLine(
                    content,
                    if (index == 0) currentNoteId
                    else org.alkaline.taskbrain.data.BranchId.allocate(),
                )
            }
            return
        }

        val oldContents = oldLines.map { it.content }
        val oldBranchIds = oldLines.map { listOfNotNull(it.branchId) }

        val unmatched = mutableListOf<Pair<Int, String>>()
        val reconciled = org.alkaline.taskbrain.data.reconcileLineBranchIds(
            oldContents = oldContents,
            oldBranchIds = oldBranchIds,
            newContents = newLinesContent,
            onUnmatchedNonEmpty = { idx, content -> unmatched.add(idx to content) },
        )
        val withParent = org.alkaline.taskbrain.data.enforceParentBranchId(reconciled, currentNoteId)

        if (unmatched.isNotEmpty()) {
            Log.w(
                TAG,
                buildUpdateTrackedLinesDiagnostics(
                    reason = "content-based reconciliation left non-empty lines unmatched",
                    oldLines = oldLines,
                    newLinesContent = newLinesContent,
                    unmatched = unmatched,
                ),
                Throwable("updateTrackedLines stack")
            )
        }

        currentNoteLines = newLinesContent.mapIndexed { index, content ->
            NoteLine(
                content,
                withParent[index].firstOrNull()
                    ?: org.alkaline.taskbrain.data.BranchId.allocate(),
            )
        }
    }

    private fun buildUpdateTrackedLinesDiagnostics(
        reason: String,
        oldLines: List<NoteLine>,
        newLinesContent: List<String>,
        unmatched: List<Pair<Int, String>>,
    ): String = buildString {
        appendLine("=== UPDATE TRACKED LINES (LOSSY) ===")
        appendLine("reason: $reason")
        appendLine("currentNoteId: $currentNoteId")
        appendLine("oldLines: ${oldLines.size}")
        appendLine("newLines: ${newLinesContent.size}")
        appendLine("unmatched (non-empty new lines with no old match): ${unmatched.size}")

        appendLine("--- unmatched new-line detail ---")
        for ((idx, content) in unmatched.take(20)) {
            appendLine("  [$idx] '${content.take(80)}'")
        }
        if (unmatched.size > 20) appendLine("  ... (${unmatched.size - 20} more)")

        appendLine("--- oldLines ---")
        for ((i, line) in oldLines.withIndex().take(40)) {
            val preview = line.content.take(60).replace("\n", "\\n")
            appendLine("  [$i] branchId=${line.branchId ?: "null"} content='$preview'")
        }
        if (oldLines.size > 40) appendLine("  ... (${oldLines.size - 40} more)")

        appendLine("--- newLines ---")
        for ((i, content) in newLinesContent.withIndex().take(40)) {
            val preview = content.take(60).replace("\n", "\\n")
            appendLine("  [$i] '$preview'")
        }
        if (newLinesContent.size > 40) appendLine("  ... (${newLinesContent.size - 40} more)")

        appendLine("=== END UPDATE TRACKED LINES ===")
    }

    fun toggleShowCompleted() {
        val newValue = !(_showCompleted.value ?: true)
        _showCompleted.value = newValue
        val capturedNoteId = currentNoteId
        viewModelScope.launch {
            repository.updateShowCompleted(capturedNoteId, newValue).onFailure { e ->
                Log.e(TAG, "Failed to persist showCompleted", e)
            }
        }
    }

    /**
     * Saves the main note from a pre-built list of [NoteLine]s.
     *
     * Callers must build [trackedLines] via [EditorState.toNoteLines] (or equivalent)
     * — we no longer accept `(text, lineNoteIds)` as parallel arrays because that shape
     * is fragile when text and branchIds drift apart.
     */
    fun saveContent(trackedLines: List<NoteLine>) {
        currentNoteLines = trackedLines
        val content = trackedLines.joinToString("\n") { it.content }

        _saveStatus.value = UnifiedSaveStatus.Saving

        // Capture noteId now — currentNoteId may change before the coroutine runs
        val savedNoteId = currentNoteId

        // Update NoteStore synchronously — before the async Firestore write.
        // markHot (called by updateNote) prevents the collection listener from
        // overwriting this with a potentially stale Firestore echo.
        val existing = NoteStore.getNote(savedNoteId)
        if (existing != null) {
            NoteStore.updateNote(savedNoteId, existing.copy(text = content), persist = false)
        }
        MetadataHasher.invalidateCache()

        // persistCurrentNote does a structured save (with noteId mappings) — more
        // precise than the auto-persist callback, so we passed persist = false above.
        viewModelScope.launch {
            val result = persistCurrentNote(savedNoteId, trackedLines, extraOpsBuilder = null)

            result.onSuccess {
                alarmManager.syncAlarmBranchIds(trackedLines)
                if (currentNoteId == savedNoteId) {
                    directiveManager.onSaveCompleted(content)
                    persistSnapshotIfLoaded(savedNoteId)
                }
            }
        }
    }

    fun processAgentCommand(currentContent: String, command: String) {
        _isAgentProcessing.value = true
        val capturedNoteId = currentNoteId
        viewModelScope.launch {
            try {
                val updatedContent = agent.processCommand(currentContent, command)
                // Also update tracked lines since content changed externally
                updateTrackedLines(updatedContent)

                // Update the UI with the new content
                _loadStatus.value = LoadStatus.Success(capturedNoteId, currentNoteLines)
                
                // Signal that the content has been modified and is unsaved
                _contentModified.value = true
            } catch (e: org.alkaline.taskbrain.data.OfflineException) {
                Log.w("CurrentNoteViewModel", "Agent unavailable offline", e)
                _loadStatus.value = LoadStatus.Error(e)
            } catch (e: Exception) {
                Log.e("CurrentNoteViewModel", "Agent processing failed", e)
                _loadStatus.value = LoadStatus.Error(e)
            } finally {
                _isAgentProcessing.value = false
            }
        }
    }

    /** Mints a fresh branch doc ID client-side, no Firestore write. */
    fun allocateNewBranchId(): String = repository.allocateNewBranchId()

    /** Mints a fresh alarm doc ID client-side, no Firestore write. */
    fun newAlarmId(): String = alarmRepository.newAlarmId()

    /** Mints a fresh recurringAlarm doc ID client-side, no Firestore write. */
    fun newRecurringAlarmId(): String = recurringAlarmRepository.newRecurringAlarmId()

    /**
     * Saves the note and creates the alarm doc atomically in one batch, then
     * schedules and emits [NoteAlarmManager.alarmCreated]. The directive must
     * already be in [trackedLines] (inserted by the caller using [newAlarmId]).
     */
    fun saveAndCreateAlarm(
        trackedLines: List<NoteLine>,
        lineContent: String,
        lineIndex: Int?,
        alarmId: String,
        dueTime: Timestamp?,
        stages: List<AlarmStage>,
        inlineSession: InlineEditSession?,
    ) = saveAndCreateAlarmInBatch(trackedLines, lineContent, lineIndex, inlineSession) { lineBranchId ->
        val alarm = Alarm(
            id = alarmId,
            branchId = lineBranchId,
            lineContent = lineContent,
            dueTime = dueTime,
            stages = stages,
        )
        alarm to listOf(alarmRepository.buildCreateBatchOp(alarm))
    }

    /**
     * Saves the note + recurringAlarm template + first instance alarm
     * atomically in one batch, then schedules and emits the create event.
     */
    fun saveAndCreateRecurringAlarm(
        trackedLines: List<NoteLine>,
        lineContent: String,
        lineIndex: Int?,
        recurringAlarmId: String,
        alarmId: String,
        dueTime: Timestamp?,
        stages: List<AlarmStage>,
        recurrenceConfig: RecurrenceConfig,
        inlineSession: InlineEditSession?,
    ) = saveAndCreateAlarmInBatch(trackedLines, lineContent, lineIndex, inlineSession) { lineBranchId ->
        val recurring = RecurrenceConfigMapper.toRecurringAlarm(
            branchId = lineBranchId,
            lineContent = lineContent,
            dueTime = dueTime,
            stages = stages,
            config = recurrenceConfig,
        ).copy(id = recurringAlarmId, currentAlarmId = alarmId)
        val instance = Alarm(
            id = alarmId,
            branchId = lineBranchId,
            lineContent = lineContent,
            dueTime = dueTime,
            stages = stages,
            recurringAlarmId = recurringAlarmId,
        )
        instance to listOf(
            recurringAlarmRepository.buildCreateBatchOp(recurring),
            alarmRepository.buildCreateBatchOp(instance),
        )
    }

    /**
     * Shared driver for the alarm/recurring-alarm batch-create paths.
     * [build] runs after the save resolves the line's branchId; it returns the
     * Alarm to schedule plus the batch ops to splice into the note save.
     */
    private fun saveAndCreateAlarmInBatch(
        trackedLines: List<NoteLine>,
        lineContent: String,
        lineIndex: Int?,
        inlineSession: InlineEditSession?,
        build: (lineBranchId: String) -> Pair<Alarm, List<NoteRepository.BatchExtraOp>>,
    ) {
        viewModelScope.launch {
            var alarmToSchedule: Alarm? = null
            val builder = NoteRepository.ExtraOpsBuilder { resolveLineId, _ ->
                val lineBranchId = when {
                    lineIndex != null -> resolveLineId(lineIndex)
                    inlineSession != null -> inlineSession.noteId
                    else -> currentNoteId
                }
                val (alarm, ops) = build(lineBranchId)
                alarmToSchedule = alarm
                // Optimistically publish the alarm to the local cache the moment it's
                // formed (with its real branchId), so tapping the just-created chip
                // resolves it immediately — no waiting on the signal-driven delta-pull
                // echo of our own write (local-first). Rolled back below on failure.
                alarmRepository.upsertLocally(alarm)
                ops
            }
            val result = if (inlineSession != null) {
                directiveManager.saveInlineEditSessionWithExtras(inlineSession, builder)
            } else {
                currentNoteLines = trackedLines
                persistCurrentNote(currentNoteId, currentNoteLines, builder)
            }
            if (result.isSuccess) {
                // The embedded persist (saveInlineEditSessionWithExtras) marks the session
                // clean; the two-way inline-dirty reflection (settleIfClean, driven from
                // CurrentNoteScreen) settles the containing note's Save button back to Idle.
                // The main branch's own status is set by persistCurrentNote.
                alarmToSchedule?.let { alarmManager.completeAlarmCreation(it, lineContent) }
            } else {
                alarmToSchedule?.let { alarmRepository.removeLocally(it.id) }
                // Surface an inline-path failure the same way persistCurrentNote surfaces
                // a main-path one (PartialError → ErrorDialog). Without this the inline
                // alarm-create failed silently — session stays dirty (button active) but
                // the user saw no error.
                if (inlineSession != null) {
                    reportInlineSaveFailure(
                        inlineSession.noteId,
                        result.exceptionOrNull() ?: IllegalStateException("inline alarm save failed"),
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        directiveManager.stop()
    }

    companion object {
        private const val TAG = "CurrentNoteViewModel"
        private const val VIEW_DWELL_MS = 1500L
        private const val VIEW_COOLDOWN_MS = 5L * 60L * 1000L
        private val lastViewWriteMs = mutableMapOf<String, Long>()
    }

    fun markAsSaved() {
        _contentModified.value = false
    }

    fun clearSaveError() {
        if (_saveStatus.value is UnifiedSaveStatus.PartialError) {
            _saveStatus.value = UnifiedSaveStatus.Idle
        }
    }

    /**
     * Reports a failure from an inline-edit save (which runs outside
     * [persistCurrentNote] / [saveAll] and so doesn't update _saveStatus
     * itself). Routes the throwable into the same PartialError → ErrorDialog
     * path as main-editor save failures so the user actually sees something
     * went wrong. The inline edit session is kept alive by launchInlineSave so
     * the user's content stays visible and can be retried.
     */
    fun reportInlineSaveFailure(noteId: String, error: Throwable) {
        routeSaveFailure(noteId, error, retryWithBypass = null)
    }

    // region Flatten guard prompt

    private val _flattenGuardPrompt = MutableLiveData<FlattenGuardPrompt?>(null)
    val flattenGuardPrompt: LiveData<FlattenGuardPrompt?> = _flattenGuardPrompt

    /**
     * Route a save failure: a flatten-guard abort ([FlattenGuardAbortException],
     * possibly wrapped) opens the guard dialog with an optional save-anyway retry;
     * anything else is a normal PartialError. Every save-failure site funnels here.
     */
    fun routeSaveFailure(noteId: String, error: Throwable, retryWithBypass: (() -> Unit)?) {
        val detection = flattenAbortDetection(error)
        if (detection != null) {
            showFlattenGuardPrompt(detection, retryWithBypass)
        } else {
            _saveStatus.value = UnifiedSaveStatus.PartialError(listOf(noteId), error)
        }
    }

    /**
     * Open the guard dialog. One dialog per note: if a prompt for the same note is
     * already showing, keep it (a single flatten action is detected at several points
     * — live op, save, echo — and must not stack dialogs).
     */
    fun showFlattenGuardPrompt(detection: FlattenDetection, onSaveAnyway: (() -> Unit)? = null) {
        if (_flattenGuardPrompt.value?.detection?.noteId == detection.noteId) return
        _flattenGuardPrompt.value = FlattenGuardPrompt(detection, onSaveAnyway)
    }

    fun dismissFlattenGuardPrompt() {
        _flattenGuardPrompt.value = null
    }

    private fun flattenAbortDetection(error: Throwable): FlattenDetection? =
        (error as? FlattenGuardAbortException)?.detection
            ?: (error.cause as? FlattenGuardAbortException)?.detection

    /** Last-seen (parent-count, lines) per note — the baseline for LOAD detection. The
     *  forensic dump is built lazily only when a flatten actually fires, not per echo. */
    private val lastKnownStructure = mutableMapOf<String, Pair<Int, List<NoteLine>>>()

    /**
     * Flatten guard, LOAD context: a note that WAS nested reconstructing flat — a
     * remote flat write arriving, or any within-session re-reconstruction. Compares
     * each changed note's fresh parent count against the last we saw. Records always
     * (diagnostic + counter); raises the dialog only for the current note (where
     * "keep editing" / "close without save" make sense). First sight has no baseline,
     * so it can't false-fire on a cold load.
     */
    private fun detectFlattenOnReconstruct(changedIds: Set<String>, currentId: String) {
        for (id in changedIds) {
            // Skip our OWN in-progress edit of the current note: its reconstruction
            // reflects the user's optimistic flat (already caught by EDIT_OP / SAVE),
            // not a flatten arriving from elsewhere. LOAD is for the latter.
            if (id == currentId && (mainSession?.isDirty == true || saving)) continue
            if (FlattenGuard.isAccepted(id)) continue
            val lines = NoteStore.getNote(id)?.lines ?: continue
            val newCount = FlattenGuard.distinctParentCount(lines.normalizedParents())
            val prev = lastKnownStructure[id]
            lastKnownStructure[id] = newCount to lines
            if (prev != null && prev.first >= 2 && newCount <= 1) {
                val detection = FlattenDetection(
                    noteId = id,
                    context = FlattenContext.LOAD,
                    beforeParentCount = prev.first,
                    afterParentCount = newCount,
                    beforeDump = "prior reconstructed lines:\n${FlattenGuard.dumpNoteLines(prev.second)}",
                    afterDump = "now-flat reconstructed lines:\n${FlattenGuard.dumpNoteLines(lines)}",
                )
                FlattenGuardStore.record(detection)
                if (id == currentId) showFlattenGuardPrompt(detection, onSaveAnyway = null)
            }
        }
    }

    // endregion

    fun clearLoadError() {
        if (_loadStatus.value is LoadStatus.Error) {
            _loadStatus.value = null
        }
    }

    /**
     * Soft-deletes the current note.
     */
    fun deleteCurrentNote(onSuccess: () -> Unit) {
        val capturedNoteId = currentNoteId
        viewModelScope.launch {
            val result = repository.softDeleteNote(capturedNoteId)
            result.fold(
                onSuccess = {
                    Log.d(TAG, "Note deleted successfully: $capturedNoteId")
                    _isNoteDeleted.value = true
                    onSuccess()
                },
                onFailure = { e ->
                    Log.e(TAG, "Error deleting note", e)
                    _saveStatus.value = UnifiedSaveStatus.PartialError(listOf(capturedNoteId), e)
                }
            )
        }
    }

    /**
     * Restores the current note from deleted state.
     */
    fun undeleteCurrentNote(onSuccess: () -> Unit) {
        val capturedNoteId = currentNoteId
        viewModelScope.launch {
            val result = repository.undeleteNote(capturedNoteId)
            result.fold(
                onSuccess = {
                    Log.d(TAG, "Note restored successfully: $capturedNoteId")
                    _isNoteDeleted.value = false
                    onSuccess()
                },
                onFailure = { e ->
                    Log.e(TAG, "Error restoring note", e)
                    _saveStatus.value = UnifiedSaveStatus.PartialError(listOf(capturedNoteId), e)
                }
            )
        }
    }

    /**
     * Saves the main note and all dirty inline edit sessions at once.
     * On partial failure, saves what succeeds and reports the failures.
     */
    /**
     * Saves the main note and all dirty inline edit sessions.
     *
     * Callers must build [trackedLines] via [EditorState.toNoteLines]; the parallel-array
     * `(text, lineNoteIds)` shape was removed because it was fragile when text and branchIds
     * drift apart (e.g., the editor's branchIds list got mostly emptied via a lossy reload).
     */
    fun saveAll(
        trackedLines: List<NoteLine>,
        dirtySessions: List<InlineEditSession>,
        deletionSources: Map<String, DeletionSource> = emptyMap(),
        bypassFlattenGuard: Boolean = false,
    ) {
        // Trigger trace. Saves come from several call sites: the Save
        // button, tab switches, lifecycle ON_STOP, DisposableEffect
        // onDispose, etc. When a panic save fires with a degenerate
        // editor state (1 empty sentinel-id line over a multi-child
        // note — see content-drop guard logs), the stack trace pinpoints
        // which path triggered it. Always log so a later content-drop
        // event can be correlated with its trigger.
        val origin = Throwable().stackTrace
            .drop(1)
            .take(8)
            .joinToString(" <- ") {
                "${it.fileName?.substringBeforeLast('.')}:${it.lineNumber}"
            }
        val firstLineSummary = trackedLines.firstOrNull()
            ?.let { "first=[id=${it.branchId} content='${it.content.take(40)}']" }
            ?: "empty"
        Log.d(
            TAG,
            "saveAll: noteId=$currentNoteId lines=${trackedLines.size} " +
                "dirtySessions=${dirtySessions.size} $firstLineSummary from=$origin",
        )

        _saveStatus.value = UnifiedSaveStatus.Saving

        val savedNoteId = currentNoteId
        val content = trackedLines.joinToString("\n") { it.content }
        currentNoteLines = trackedLines

        // Optimistic NoteStore updates so directives see edits before Firestore
        // confirms — pushing the editor's AUTHORITATIVE tab-bearing lines (not just
        // text) so readers (hopper views) get the final `.lines` immediately
        // instead of depending on the Firestore echo's reconstruction (D6). Falls
        // back to text-only when a line still has a sentinel id (a new line).
        pushOptimisticLines(savedNoteId, mainSession?.editorState, content)
        for (session in dirtySessions) {
            // Every session-save path funnels through saveAll, so running the save
            // transforms here (not just at the Save button) is what makes them apply
            // on tab-switch flushes, lifecycle saves, and auto-heal too. Idempotent.
            session.controller.prepareForSave()
            // Advance the hopper window in the SAME synchronous pass as the sort:
            // the just-checked items drop out and the next unchecked rise as one
            // transition, editor-authoritatively (no store round-trip). The window
            // is frozen until here, so checking a line kept it visible in place.
            // No-op for non-hopper sessions. See docs/hopper.md.
            session.recomputeHopperVisibleIds()
            pushOptimisticLines(session.noteId, session.editorState, session.editorState.text)
        }
        // Per CLAUDE.md edit-session-lifecycle invariant: suppress directive
        // staleness checks for the originating (main) note during the batch.
        // EditSessionManager holds exactly one active context; all dirty inline
        // sessions share the same originatingNoteId (the main note) so a single
        // session covers them.
        if (dirtySessions.isNotEmpty() && !directiveManager.isInlineEditSessionActive()) {
            directiveManager.startInlineEditSession(dirtySessions.first().noteId)
        }
        MetadataHasher.invalidateCache()

        saving = true
        viewModelScope.launch {
            try {
                val items = mutableListOf<NoteRepository.SaveItem>()
                items.add(NoteRepository.SaveItem(
                    savedNoteId, trackedLines, mainSession?.getChildrenBases(), deletionSources,
                ))

                // Inline-session tracked lines come from session.getTrackedLines()
                // — structural path via resolveNoteIds, mirroring the main editor.
                // Phase 3 D1 fix: previously this used prepareInlineEditTrackedLines
                // (content-matching), which lost identity on substantially-edited
                // lines.
                val inlinePairs = dirtySessions.map { session ->
                    session to session.getTrackedLines()
                }
                for ((session, tracked) in inlinePairs) {
                    items.add(NoteRepository.SaveItem(
                        session.noteId, tracked, session.getChildrenBases(),
                        session.controller.consumePendingSoftDeletes(),
                    ))
                }

                val result = NoteStore.enqueueSave {
                    repository.saveNotes(items, bypassFlattenGuard = bypassFlattenGuard)
                }

                // See persistCurrentNote: skip current-note mutations after a
                // mid-save tab switch; saved ids are persisted in Firestore.
                val stillCurrent = currentNoteId == savedNoteId
                result.fold(
                    onSuccess = { resultsByNote ->
                        val mainResult = resultsByNote[savedNoteId]
                        alarmManager.syncAlarmLineContent(trackedLines)
                        alarmManager.syncAlarmBranchIds(trackedLines)

                        for ((session, _) in inlinePairs) {
                            session.markSaved()
                            resultsByNote[session.noteId]?.let {
                                session.refreshChildrenBase(it.postSaveChildren)
                            }
                            // The pre-save optimistic push above (pushOptimisticLines
                            // → NoteStore.pushSavedLines) already put the just-saved,
                            // checked/re-sorted lines into the store, so the post-save
                            // directive re-eval (onSaveCompleted, below) re-derives a
                            // hopper against fresh lines — no separate hopper push.
                        }
                        directiveManager.endInlineEditSession()

                        if (stillCurrent) {
                            // See EditSession.refreshChildrenBase. markSaved
                            // re-anchors the session baseline so isDirty (the
                            // reload guard) is false post-save.
                            mainResult?.let { mainSession?.refreshChildrenBase(it.postSaveChildren) }
                            mainSession?.markSaved(content)
                            directiveManager.onSaveCompleted(content)
                            persistSnapshotIfLoaded(savedNoteId)
                            _saveStatus.value = UnifiedSaveStatus.Saved(savedNoteId)
                            _saveCompleted.tryEmit(Unit)
                            markAsSaved()
                            // Bring _loadStatus up to date with the just-saved content so
                            // the external change handler's content-equality check
                            // suppresses our own save echo. currentNoteLines has the
                            // freshly assigned branchIds at this point.
                            _loadStatus.value = LoadStatus.Success(savedNoteId, currentNoteLines)
                        }
                        // The save wrote the healed children — clear the
                        // needs-fix flag optimistically so the UI flips back now
                        // instead of waiting for the Firestore echo. Safe to do
                        // even if the user switched away.
                        NoteStore.markNoteFixed(savedNoteId)
                    },
                    onFailure = { e ->
                        Log.e(TAG, "saveAll failed (atomic batch)", e)
                        directiveManager.endInlineEditSession()
                        if (stillCurrent) {
                            // All-or-nothing: every dirty note stays dirty for retry.
                            // A flatten abort opens the guard dialog; its save-anyway
                            // retries the whole batch bypassing the guard.
                            val failedIds = items.map { it.noteId }
                            val detection = flattenAbortDetection(e)
                            if (detection != null) {
                                // The guard blocked the Firestore write, but the pre-save
                                // optimistic push (pushOptimisticLines, above) already
                                // flattened local NoteStore lines. Revert them so the note
                                // — and a later reopen — shows its real, still-nested
                                // structure instead of the rejected flat edit.
                                for (id in failedIds) NoteStore.revertOptimisticLines(id)
                                // Un-stick the "Saving…" status: the note still holds the
                                // unsaved flat edit, so it's Dirty (retry / save-anyway).
                                _saveStatus.value = UnifiedSaveStatus.Dirty
                                showFlattenGuardPrompt(detection, onSaveAnyway = {
                                    saveAll(trackedLines, dirtySessions, deletionSources, bypassFlattenGuard = true)
                                })
                            } else {
                                _saveStatus.value = UnifiedSaveStatus.PartialError(failedIds, e)
                            }
                        }
                    }
                )
            } finally {
                saving = false
            }
        }
    }

    /**
     * Sets the save status to Dirty. Called by the screen when the user edits content.
     */
    fun markAsDirty() {
        // Don't clobber Saving (a save is in flight) or PartialError (user hasn't
        // dismissed the error yet — a stale `anyInlineDirty` SideEffect would otherwise
        // hide the error dialog on the next recomposition).
        val current = _saveStatus.value
        if (current is UnifiedSaveStatus.Saving) return
        if (current is UnifiedSaveStatus.PartialError) return
        _saveStatus.value = UnifiedSaveStatus.Dirty
    }

    /**
     * The clean-direction counterpart to [markAsDirty]: called when the whole note
     * tree (main editor + every inline session) is clean. Downgrades a *lingering*
     * Dirty back to Idle so the Save button doesn't stay stuck active after an inline
     * session is cleaned by a save that didn't itself set _saveStatus (blur /
     * tab-switch / directive-confirm / alarm-create) — the one-way-reflection hole.
     *
     * Only touches Dirty. It must NOT clobber Saved (that would erase the "Saved"
     * confirmation the moment a save settles), Saving (a save is in flight), or
     * PartialError (undismissed error). Because it never *sets* Saved, the caller
     * gates it on the main note's own saved flag lagging behind _saveStatus (see the
     * SideEffect in CurrentNoteScreen) — a Saved status is left to stand on its own.
     */
    fun settleIfClean() {
        if (_saveStatus.value is UnifiedSaveStatus.Dirty) {
            _saveStatus.value = UnifiedSaveStatus.Idle
        }
    }
}

/**
 * A live flatten-guard detection awaiting the user's decision. [onSaveAnyway] is
 * non-null only for the SAVE context (re-run the save bypassing the guard); the
 * dialog reads [FlattenDetection.context] to choose its buttons.
 */
data class FlattenGuardPrompt(
    val detection: FlattenDetection,
    val onSaveAnyway: (() -> Unit)?,
)

sealed class UnifiedSaveStatus {
    object Idle : UnifiedSaveStatus()
    object Dirty : UnifiedSaveStatus()
    object Saving : UnifiedSaveStatus()
    /** @param noteId the note that was saved (may differ from currentNoteId after a tab switch) */
    data class Saved(val noteId: String) : UnifiedSaveStatus()
    data class PartialError(val failedNoteIds: List<String>, val error: Throwable) : UnifiedSaveStatus()
}

sealed class LoadStatus {
    object Loading : LoadStatus()
    /**
     * A note has been loaded.
     *
     * Carries the full [NoteLine] list (text + noteId per line) so the editor can
     * always be initialized via [EditorState.initFromNoteLines]. The earlier shape
     * passed `content: String` and `lineNoteIds: List<List<String>>` as parallel
     * arrays — that shape is fragile because the two could drift out of sync, and
     * forced a lossy `updateFromText` fallback when `lineNoteIds` was missing.
     *
     * [content] is a convenience accessor that joins line texts with newlines.
     */
    data class Success(
        val noteId: String,
        val lines: List<NoteLine>,
    ) : LoadStatus() {
        val content: String get() = lines.joinToString("\n") { it.content }
    }
    data class Error(val throwable: Throwable) : LoadStatus()
}

/**
 * Event emitted when an alarm is successfully created.
 */
data class AlarmCreatedEvent(
    val alarmId: String,
    val lineContent: String,
    val alarmSnapshot: AlarmSnapshot? = null,
    val recurringAlarmId: String? = null
)

/**
 * Warning shown when alarm recreation fails during redo and the document is rolled back.
 * @param rollbackSucceeded true if the cleanup undo succeeded, false if document may be inconsistent
 * @param errorMessage the underlying error message from the alarm creation failure
 */
data class RedoRollbackWarning(
    val rollbackSucceeded: Boolean,
    val errorMessage: String
)
