package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.directives.DirectiveResult

/**
 * Represents an active inline editing session for a note within a view directive.
 *
 * When a user taps on a note's content within a view, an InlineEditSession is created
 * to manage the editing state separately from the host note's editor.
 *
 * Key responsibilities:
 * - Hold EditorState and EditorController for the viewed note
 * - Track the note ID being edited
 * - Track whether content has been modified (dirty state)
 * - Provide the original content for comparison on save
 * - Hold directive results for rendering directives within the viewed note
 * - Track expanded directive state for inline directive editing
 */
@Stable
class InlineEditSession(
    val noteId: String,
    savedBaseline: String,
    val editorState: EditorState,
    val controller: EditorController
) {
    /**
     * The full joined-lines content this session was initialized from /
     * last synced to. Compared against [editorState]'s `text` to compute
     * [isDirty].
     *
     * **Shape contract**: this MUST be the multi-line joined content, the
     * same shape as `editorState.text` and as `getNote(id).selfLine`
     * (the reconstructed NoteBranch). NEVER set this to
     * `NoteStore.getBranch(id).selfLine`, which is the first-line-only
     * Firestore field — that asymmetry was the 581c5a1 regression.
     * See `InlineEditSessionTest` for the invariants that pin this.
     */
    var savedBaseline by mutableStateOf(savedBaseline)
        private set

    /**
     * The `parentBranchId` chain at the saved/synced baseline, parallel to
     * [savedBaseline]'s lines. Post-flip, structural edits (indent / unindent /
     * move) change depth via `parentBranchId` and leave the text untouched, so
     * [savedBaseline] (text) alone can't detect them — comparing this too is
     * what makes a reparent in an embedded note register as an unsaved edit
     * instead of an undoable-but-lost one.
     */
    private var savedBaselineParents: List<String?> = editorState.lines.map { it.parentBranchId }

    private fun currentParents(): List<String?> = editorState.lines.map { it.parentBranchId }

    /**
     * `children` snapshot captured at session start, keyed by id for
     * the root and every live descendant. Anchors the 3-way merge in
     * [NoteRepository.planSave] at every depth. Refreshed
     * after each save via [refreshChildrenBase].
     */
    private var childrenBases: Map<String, List<String>> = NoteStore.snapshotChildrenBases(noteId)

    fun getChildrenBases(): Map<String, List<String>> = childrenBases

    /**
     * Refresh from the just-committed save's own post-write state.
     * Reading from `NoteStore.snapshotChildrenBases` here would race the
     * Firestore listener echo: branches may not yet reflect the save,
     * leaving a stale base that causes the next save's 3-way merge to
     * re-add removed items.
     */
    fun refreshChildrenBase(postSaveChildren: Map<String, List<String>>) {
        childrenBases = postSaveChildren
    }

    val isDirty: Boolean
        get() = editorState.text != this@InlineEditSession.savedBaseline ||
            currentParents() != savedBaselineParents

    /**
     * Mark the current content as saved, resetting the dirty state.
     * Called after a successful save so [isDirty] becomes false.
     */
    fun markSaved() {
        this@InlineEditSession.savedBaseline = editorState.text
        savedBaselineParents = currentParents()
    }

    /** Update the baseline content after an external change was applied to the EditorState. */
    fun resetBaseline(text: String) {
        this@InlineEditSession.savedBaseline = text
        savedBaselineParents = currentParents()
    }

    /**
     * Builds tracked lines (content + noteId) from editor state, ready for
     * saveNote. Mirrors the main editor's save path.
     *
     * Empty lines are first-class docs now, so no trailing-empty stripping is
     * needed here.
     */
    /**
     * Save payload for this inline session — delegates to the shared
     * [EditorState.toNoteLines] so it can never drift from the main editor's
     * payload construction. Pins line 0 to this session's [noteId].
     */
    fun getTrackedLines(): List<NoteLine> = editorState.toNoteLines(rootIdOverride = noteId)

    /**
     * Per-line head branchIds, parallel to `editorState.text`'s lines. The
     * head id is what `matchLinesToIds` Phase 0 uses to detect foreign-tree
     * paste lines (carrying the source session's real id) and preserve
     * them through save instead of re-allocating a fresh doc.
     */
    fun getEditorBranchIds(): List<String?> =
        editorState.lines.map { it.branchIds.firstOrNull() }

    /**
     * The current content of the editor.
     */
    val text: String
        get() = editorState.text

    /**
     * Directive results for the viewed note's content.
     * Keyed by "lineId:startOffset".
     * These are used to render directives within the inline editor.
     */
    var directiveResults: Map<String, DirectiveResult> by mutableStateOf(emptyMap())
        internal set

    /**
     * The key of the currently expanded directive (for showing DirectiveEditRow).
     * Format: "lineId:startOffset"
     * Null means no directive is expanded.
     */
    var expandedDirectiveKey: String? by mutableStateOf(null)
        private set

    /**
     * The source text of the currently expanded directive.
     */
    var expandedDirectiveSourceText: String? by mutableStateOf(null)
        private set

    /**
     * Flag indicating we're in the process of collapsing a directive.
     * When true, focus loss should not trigger edit mode exit.
     * This is set before collapsing and cleared when focus is regained.
     */
    var isCollapsingDirective: Boolean by mutableStateOf(false)


    /**
     * Update directive results (called after execution completes).
     */
    fun updateDirectiveResults(results: Map<String, DirectiveResult>) {
        directiveResults = results
    }

    /**
     * Toggle the expanded state of a directive.
     * If already expanded, collapses it. If collapsed, expands it (and collapses any other).
     */
    fun toggleDirectiveExpanded(directiveKey: String, sourceText: String) {
        if (expandedDirectiveKey == directiveKey) {
            // Already expanded - collapse it
            collapseDirective()
        } else {
            // Expand this directive (collapses any other)
            expandedDirectiveKey = directiveKey
            expandedDirectiveSourceText = sourceText
        }
    }

    /**
     * Collapse the currently expanded directive.
     * Sets isCollapsingDirective flag to prevent focus loss from exiting edit mode.
     */
    fun collapseDirective() {
        isCollapsingDirective = true
        expandedDirectiveKey = null
        expandedDirectiveSourceText = null
    }

    /**
     * Clear the collapsing flag. Call this when focus is regained after collapsing.
     */
    fun clearCollapsingFlag() {
        isCollapsingDirective = false
    }

    /**
     * Check if a specific directive is expanded.
     */
    fun isDirectiveExpanded(directiveKey: String): Boolean {
        return expandedDirectiveKey == directiveKey
    }

    /**
     * Update a directive's result after refresh/confirm.
     */
    fun updateDirectiveResult(directiveKey: String, result: DirectiveResult) {
        directiveResults = directiveResults.toMutableMap().apply {
            put(directiveKey, result)
        }
    }
}

/**
 * CompositionLocal carrying the parent editor's `showCompleted` setting down the tree.
 * Read by [InlineNoteEditor] inside a view directive so the parent's setting overrides
 * each embedded note's own setting. Null when not inside a parent editor context.
 */
val LocalParentShowCompleted = compositionLocalOf<Boolean?> { null }

/**
 * CompositionLocal carrying "is a save currently in flight?" down the tree.
 * Read by inline-editor reload effects so they skip while
 * [CurrentNoteViewModel.saveAll] is mid-batch — mirrors the main editor's
 * `if (saving) return@collect` guard in the NoteStore listener flow.
 *
 * Without this, a listener echo can fire between save-batch-prepare and
 * onSuccess, and a non-dirty session that's part of the batch would reload
 * from the in-progress NoteStore state, blowing away the editor state the
 * save planner is mid-way through committing.
 */
val LocalSaveInFlight = compositionLocalOf { false }

/**
 * State holder for managing inline edit sessions.
 *
 * Only one inline edit session can be active at a time. When a new session is started,
 * the previous one should be saved (if dirty) and closed.
 */
@Stable
class InlineEditState {
    /**
     * The currently active inline edit session, or null if none.
     */
    var activeSession: InlineEditSession? by mutableStateOf(null)
        private set

    /**
     * Display-mode sessions for view lines, keyed by noteId. SnapshotState
     * map so consumers (e.g. [EditableViewNoteSection]) re-render when
     * [ensureSessionsForNotes] finishes populating it asynchronously.
     */
    internal val viewSessions = mutableStateMapOf<String, InlineEditSession>()

    /**
     * Line layouts for view notes, keyed by noteId.
     * Decoupled from the editing session so they survive session transitions.
     * Updated by InlineNoteEditor/ViewNoteDisplayLines via onGloballyPositioned.
     *
     * Snapshot-backed (like the main note's `lineLayouts`) so the gutter recomposes
     * when a note first registers its layouts — otherwise a plain-map put wouldn't
     * invalidate the gutter and it could keep showing the unmeasured fallback.
     */
    internal val viewLineLayouts = mutableStateMapOf<String, List<org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo>>()

    /**
     * Gutter selection states for view notes, keyed by noteId.
     * Decoupled from the editing session so they survive session transitions.
     */
    internal val viewGutterStates = mutableMapOf<String, org.alkaline.taskbrain.ui.currentnote.selection.GutterSelectionState>()

    /**
     * Eagerly create sessions for [notes] that don't already have one.
     * Returns the ids of newly created sessions. [loadNote] is the bridge
     * to [NoteRepository.loadNoteAwait] — sessions are always
     * initialized from structurally-valid (non-synth) lines.
     */
    suspend fun ensureSessionsForNotes(
        notes: List<Note>,
        loadNote: suspend (String) -> Note,
    ): List<String> = coroutineScope {
        val toCreate = notes.filterNot { viewSessions.containsKey(it.id) }
        if (toCreate.isEmpty()) return@coroutineScope emptyList()
        // Parallel: each loadNote call may await NoteStore + Firestore.
        val resolved = toCreate.map { note ->
            async { note to (loadNote(note.id).lines ?: emptyList()) }
        }.awaitAll()
        // Build sessions outside the snapshot, then publish all writes in a
        // single atomic mutation so Compose dispatches one recomposition for
        // the whole batch instead of N — important when a view directive
        // arrives with many notes at once.
        val newSessions = mutableListOf<Pair<String, InlineEditSession>>()
        for ((note, lines) in resolved) {
            if (viewSessions.containsKey(note.id)) continue
            newSessions += note.id to buildViewSession(note.id, lines)
        }
        if (newSessions.isEmpty()) return@coroutineScope emptyList()
        Snapshot.withMutableSnapshot {
            for ((id, session) in newSessions) viewSessions[id] = session
        }
        newSessions.map { it.first }
    }

    /**
     * Synchronous fast path for [ensureSessionsForNotes]: create sessions for
     * any [notes] whose full line tree is already reconstructed in NoteStore, so
     * the real inline editor renders on the FIRST composition instead of a
     * plain-Text placeholder that then swaps in and shifts layout (the pixel
     * nudge + open-note-icon pop-in described in
     * `ViewDirectiveContent.EditableViewNoteSection`).
     *
     * [linesOf] supplies the note's structurally-valid lines. The caller prefers
     * the authoritative in-memory reconstruction (`NoteStore.getNote(id)?.lines`,
     * the warm case) and falls back to the note's own snapshot-carried
     * `Note.lines` (the cold-start case, restored from the on-disk NoteSnapshot).
     * A null result means "skip — fall through to the repository" per the
     * partial-tree defense in `docs/main-vs-inline-editor.md`; those notes are
     * picked up by [ensureSessionsForNotes], which resolves them via
     * `loadNoteAwait` (Firestore one-shot fallback) and shows the placeholder in
     * the meantime. This method NEVER synthesizes a default tree — every non-null
     * source is a complete prior reconstruction (the snapshot is written only
     * when `Note.lines` was non-null, and cold-start bootstrap is gated on a
     * non-dirty snapshot), reconciled by the background hydrate.
     *
     * Non-suspend so it can run during composition. Returns the ids of sessions
     * created here so the caller can execute their directives.
     */
    fun ensureSessionsFromStore(
        notes: List<Note>,
        linesOf: (Note) -> List<NoteLine>?,
    ): List<String> {
        val newSessions = mutableListOf<Pair<String, InlineEditSession>>()
        for (note in notes) {
            if (viewSessions.containsKey(note.id)) continue
            val lines = linesOf(note) ?: continue
            newSessions += note.id to buildViewSession(note.id, lines)
        }
        if (newSessions.isEmpty()) return emptyList()
        for ((id, session) in newSessions) viewSessions[id] = session
        return newSessions.map { it.first }
    }

    /**
     * Build a display-mode session from pre-resolved, structurally-valid
     * [lines].
     *
     * CRITICAL: savedBaseline MUST match the joined-lines form so
     * [InlineEditSession.isDirty] returns false on a freshly-loaded session.
     * Using the parent doc's first-line-only `NoteBranch.selfLine` here would
     * make every multi-line session permanently dirty and save 30+ no-op items
     * on every save. See the post-mortem for commit 581c5a1.
     */
    private fun buildViewSession(noteId: String, lines: List<NoteLine>): InlineEditSession {
        val editorState = EditorState()
        editorState.initFromNoteLines(lines, preserveCursor = false)
        // Phase 6 (the flip): the editor's text is tab-free (depth lives in
        // parentBranchId), but the raw NoteLine content re-prefixes tabs. Take the
        // baseline from the editor's own joined text so a freshly-loaded session
        // isn't spuriously dirty (which would save 30+ no-op items — the 581c5a1
        // failure mode) when the note is multi-level.
        val joinedContent = editorState.text
        return InlineEditSession(
            noteId = noteId,
            savedBaseline = joinedContent,
            editorState = editorState,
            controller = EditorController(editorState),
        )
    }

    /**
     * Remove sessions for notes no longer displayed in view directives.
     * Returns any dirty sessions that were removed (caller may want to save them).
     */
    fun removeStaleSessionsExcept(activeNoteIds: Set<String>): List<InlineEditSession> {
        val removed = mutableListOf<InlineEditSession>()
        val iterator = viewSessions.iterator()
        while (iterator.hasNext()) {
            val (noteId, session) = iterator.next()
            if (noteId !in activeNoteIds) {
                if (session.isDirty) removed.add(session)
                iterator.remove()
                // Also clean up associated layout/gutter state
                viewLineLayouts.remove(noteId)
                viewGutterStates.remove(noteId)
            }
        }
        return removed
    }

    /** Get all sessions that have unsaved changes. */
    fun getAllDirtySessions(): List<InlineEditSession> =
        viewSessions.values.filter { it.isDirty }

    /**
     * Register an existing session as the active session (no new EditorState created).
     * Selection clearing is handled by SelectionCoordinator.activate().
     */
    fun activateExistingSession(session: InlineEditSession) {
        activeSession = session
        // Execute directives for the content
        onExecuteDirectives?.invoke(session.text) { results ->
            session.updateDirectiveResults(results)
        }
    }

    /** Clear selections on all view sessions (called when parent gutter is used). */
    /**
     * Whether an inline edit session is currently active.
     */
    val isActive: Boolean
        get() = activeSession != null

    /**
     * Callback to execute directives for content.
     * Set by the screen that provides the ViewModel.
     * Parameters: (content: String, onResults: (Map<String, DirectiveResult>) -> Unit)
     */
    var onExecuteDirectives: ((String, (Map<String, DirectiveResult>) -> Unit) -> Unit)? = null

    /**
     * Callback to execute a single directive and get the result.
     * Used for refresh/confirm actions.
     * Parameters: (sourceText: String, onResult: (DirectiveResult) -> Unit)
     */
    var onExecuteSingleDirective: ((String, (DirectiveResult) -> Unit) -> Unit)? = null

    /**
     * Callback when a directive edit is confirmed.
     * The directive source text may have been modified.
     * Parameters: (lineIndex: Int, directiveKey: String, oldSourceText: String, newSourceText: String)
     */
    var onDirectiveEditConfirm: ((Int, String, String, String) -> Unit)? = null

    /**
     * Start a new inline edit session for a note.
     * Automatically triggers directive execution for the content.
     *
     * Caller must pre-resolve [lines] (e.g. via [NoteRepository.loadNoteAwait])
     * so the session is always initialized from structurally-valid lines —
     * never from synthesized null-id lines.
     *
     * @param noteId The ID of the note being edited
     * @param lines Pre-resolved tracked lines (root + descendants with real ids)
     * @return The created session
     */
    fun startSession(noteId: String, lines: List<NoteLine>): InlineEditSession {
        val session = buildViewSession(noteId, lines)
        activeSession = session

        // Execute directives for the content
        onExecuteDirectives?.invoke(session.text) { results ->
            session.updateDirectiveResults(results)
        }

        return session
    }

    /**
     * End the current inline edit session.
     *
     * @return The session that was ended (for saving if dirty), or null if no session was active
     */
    fun endSession(): InlineEditSession? {
        val session = activeSession
        activeSession = null
        return session
    }

    /**
     * Check if we're currently editing a specific note.
     */
    fun isEditingNote(noteId: String): Boolean {
        return activeSession?.noteId == noteId
    }

    /**
     * Toggle expanded state for a directive in the active session.
     * Shows/hides the DirectiveEditRow for the directive.
     */
    fun toggleDirectiveExpanded(directiveKey: String, sourceText: String) {
        activeSession?.toggleDirectiveExpanded(directiveKey, sourceText)
    }

    /**
     * Collapse any expanded directive in the active session.
     */
    fun collapseDirective() {
        activeSession?.collapseDirective()
    }

    /**
     * Refresh a directive (re-execute and update result, keeping it expanded).
     */
    fun refreshDirective(directiveKey: String, sourceText: String) {
        onExecuteSingleDirective?.invoke(sourceText) { result ->
            activeSession?.updateDirectiveResult(directiveKey, result)
        }
    }

    /**
     * Confirm a directive edit - update the source text in the editor if changed.
     */
    fun confirmDirective(lineIndex: Int, directiveKey: String, oldSourceText: String, newSourceText: String) {
        // If text changed, update the editor content
        if (oldSourceText != newSourceText) {
            activeSession?.controller?.let { controller ->
                // Replace the old directive text with the new one
                val editorState = activeSession?.editorState ?: return@let
                val line = editorState.lines.getOrNull(lineIndex) ?: return@let
                val content = line.content
                val startOffset = DirectiveFinder.startOffsetFromKey(directiveKey) ?: return@let

                // Find and replace the directive text
                val newContent = content.replaceRange(
                    startOffset,
                    startOffset + oldSourceText.length,
                    newSourceText
                )
                // Update line content with cursor at end of new directive
                val newCursor = startOffset + newSourceText.length
                controller.updateLineContent(line.effectiveId, newContent, newCursor)
            }

            // Re-execute to get the new result
            onExecuteSingleDirective?.invoke(newSourceText) { result ->
                activeSession?.updateDirectiveResult(directiveKey, result)
            }
        }

        // Collapse the directive
        activeSession?.collapseDirective()

        // Notify callback
        onDirectiveEditConfirm?.invoke(lineIndex, directiveKey, oldSourceText, newSourceText)
    }
}

/**
 * Remember an InlineEditState for managing inline editing within views.
 */
@Composable
fun rememberInlineEditState(): InlineEditState {
    return remember { InlineEditState() }
}

/**
 * CompositionLocal for providing InlineEditState to nested composables.
 * This allows view directive components to access the inline edit state
 * without threading it through all intermediate layers.
 */
val LocalInlineEditState = compositionLocalOf<InlineEditState?> { null }

/**
 * Provides InlineEditState to the composition tree via CompositionLocal.
 */
@Composable
fun ProvideInlineEditState(
    inlineEditState: InlineEditState,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalInlineEditState provides inlineEditState) {
        content()
    }
}
