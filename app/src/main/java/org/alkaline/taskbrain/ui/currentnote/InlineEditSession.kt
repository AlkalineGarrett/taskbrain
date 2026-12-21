package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.foundation.ScrollState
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
import org.alkaline.taskbrain.data.hopperNFromVisible
import org.alkaline.taskbrain.data.hopperVisibleBranchIds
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
    noteId: String,
    editorState: EditorState,
    controller: EditorController,
    /**
     * Optional explicit baseline. Production callers omit it (the base captures
     * `editorState.text`); a few unit tests pass a specific baseline to exercise
     * dirty detection against a known-clean text. Applied after super-init via
     * [resetBaseline] so it also stamps the parallel `parentBranchId` chain.
     */
    savedBaseline: String? = null,
) : EditSession(noteId, editorState, controller) {

    init {
        if (savedBaseline != null) resetBaseline(savedBaseline)
    }

    /**
     * Hopper mode. When set, this session's [editorState] holds
     * the FULL backing note, but only the lines whose head branchId is in this
     * set — the label + first-N-unchecked subtrees — are VISIBLE (the rest are
     * hidden at render, see [InlineNoteEditor]). Editing/saving hits the whole
     * note (a normal full-note save), so the filtered-out siblings can never be
     * clobbered. Null for a normal (non-hopper) session. State-backed so a
     * re-derive recomposes the filter.
     */
    var hopperVisibleIds: Set<String>? by mutableStateOf(null)

    /**
     * The effective N for a hopper session — how many unchecked top-level items
     * the window shows. Recovered from the initial visible set (see
     * [hopperNFromVisible]) rather than threaded through the DSL value round-trip.
     * Drives [recomputeHopperVisibleIds] so a local checkbox toggle re-derives the
     * window from editor state alone. Null for non-hopper sessions.
     */
    private var hopperN: Int? = null

    /** Adopt a fresh visible set from an external (other-client) backing change,
     *  re-seeding [hopperN] so subsequent local re-derives track the new window. */
    fun setHopperVisibleIds(visibleIds: Set<String>, backingLines: List<NoteLine>) {
        hopperVisibleIds = visibleIds
        hopperN = hopperNFromVisible(backingLines, visibleIds)
    }

    /** Seed the hopper window (N + visible set) at session construction. */
    internal fun initHopper(visibleIds: Set<String>, backingLines: List<NoteLine>) {
        hopperVisibleIds = visibleIds
        hopperN = hopperNFromVisible(backingLines, visibleIds)
    }

    /**
     * ADVANCE the hopper window: recompute [hopperVisibleIds] from THIS session's
     * current editor state (root + first-[hopperN]-unchecked subtrees). Call this at
     * SAVE, right after `sortCompletedToBottom` — the just-checked items drop out of
     * the window and the next unchecked ones rise, editor-authoritatively (no save ->
     * store -> directive re-eval round-trip). Do NOT call it on the toggle itself:
     * the window stays frozen while the user checks items, so a checked line holds
     * its slot (stays visible, no replacement pops in) until save. No-op for
     * non-hopper sessions. See the local-first principle and docs/hopper.md.
     */
    fun recomputeHopperVisibleIds() {
        val n = hopperN ?: return
        val editorLines = editorState.lines.map {
            NoteLine(
                content = it.text,
                branchId = it.branchIds.firstOrNull() ?: "",
                parentBranchId = it.parentBranchId,
            )
        }
        hopperVisibleIds = hopperVisibleBranchIds(editorLines, n)
    }

    /**
     * Directive results for the viewed note's content. Keyed by "lineId:startOffset".
     */
    var directiveResults: Map<String, DirectiveResult> by mutableStateOf(emptyMap())
        internal set

    /**
     * Keys of the currently expanded directives (each shows a DirectiveEditRow). MULTIPLE
     * can be open at once — parity with the main editor; expanding one no longer collapses
     * the others. Empty = none expanded.
     *
     * Each key is the directive's content-hash key — [onceAwareKey], i.e.
     * `hashDirective(sourceText)` (or `"lineBranchId:hash"` for `once{}`) — the SAME key
     * the tap (`range.key`) and this session's `directiveResults` use. To associate a key
     * with its line the render RECOMPUTES it via `onceAwareKey(found.sourceText, branchId)`
     * (exactly like the main editor recomputes `hashDirective`), so only the key set lives
     * here; the source text is re-derived from `DirectiveFinder.findDirectives`.
     */
    var expandedDirectiveKeys: Set<String> by mutableStateOf(emptySet())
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
     * Toggle the expanded state of a directive. Expanding does NOT collapse the others —
     * several directive editors can be open at once (main-editor parity).
     */
    fun toggleDirectiveExpanded(directiveKey: String) {
        expandedDirectiveKeys = if (directiveKey in expandedDirectiveKeys) {
            isCollapsingDirective = true
            expandedDirectiveKeys - directiveKey
        } else {
            expandedDirectiveKeys + directiveKey
        }
    }

    /**
     * Collapse one expanded directive. Sets isCollapsingDirective so focus loss doesn't
     * exit edit mode while the row closes.
     */
    fun collapseDirective(directiveKey: String) {
        if (directiveKey in expandedDirectiveKeys) {
            isCollapsingDirective = true
            expandedDirectiveKeys = expandedDirectiveKeys - directiveKey
        }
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
    fun isDirectiveExpanded(directiveKey: String): Boolean = directiveKey in expandedDirectiveKeys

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
val LocalDisplayContext = compositionLocalOf<String?> { null }
val LocalDisplayAncestors = compositionLocalOf<List<String>> { emptyList() }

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
 * CompositionLocal carrying the main editor's vertical [ScrollState] down to embedded
 * view-directive editors, which render inside it but own no scroll surface. Read by
 * [org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor] to blur its focused caret
 * (dismissing the keyboard) when that line scrolls out of the viewport — parity with the
 * main editor's blur-on-scroll-out. Null outside a scroll host.
 */
val LocalParentScrollState = compositionLocalOf<ScrollState?> { null }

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

    /** The embedded editing session for [noteId], or null if none is open. */
    fun getSession(noteId: String): InlineEditSession? = viewSessions[noteId]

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
     * Each view note section's rendered height in px, keyed by noteId — the placeholder's before the
     * note's editor exists, the editor's after. The gutter sizes a not-yet-ready note's loading hatch
     * from it, so the boxes of the (ready) notes below stay aligned with their content.
     */
    internal val viewNoteRenderedHeights = mutableStateMapOf<String, Float>()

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
        // Parallel: each loadNote call may await NoteStore + Firestore. For a
        // synthesized (hopper) note, note.id is the backing note id, so this
        // resolves the FULL backing note.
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
            if (note.synthesized) {
                // Hopper : editable session over the FULL backing
                // note, filtered to the visible line ids. The backing may be a
                // CHILD subtree (hopper(branch(...))) — getSubtreeNote handles both
                // root and child; fall back to the loaded lines only if the store
                // is cold. Skip if neither yields a tree (healed) — no editable
                // session over a partial tree.
                val fullLines = NoteStore.getSubtreeNote(note.id)?.lines ?: lines
                if (fullLines.isEmpty()) continue
                newSessions += note.id to buildViewSession(note.id, fullLines, hopperVisibleIds(note))
            } else {
                newSessions += note.id to buildViewSession(note.id, lines)
            }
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
    /**
     * Whether [ensureSessionsFromStore] can build [note]'s session now (its full tree is in the store or
     * its snapshot). The rest need [ensureSessionsForNotes] — e.g. a hopper on a cold start, whose
     * backing subtree only exists once the store loads.
     */
    fun canCreateFromStore(note: Note, linesOf: (Note) -> List<NoteLine>?): Boolean =
        if (note.synthesized) NoteStore.getSubtreeNote(note.id)?.lines != null
        else linesOf(note) != null || NoteStore.getSubtreeNote(note.id)?.lines != null

    fun ensureSessionsFromStore(
        notes: List<Note>,
        linesOf: (Note) -> List<NoteLine>?,
    ): List<String> {
        val newSessions = mutableListOf<Pair<String, InlineEditSession>>()
        for (note in notes) {
            if (viewSessions.containsKey(note.id)) continue
            if (note.synthesized) {
                // Hopper : build over the FULL backing note,
                // filtered to the visible line ids. getSubtreeNote resolves both a
                // root backing (hopper(note(...))) and a CHILD backing
                // (hopper(branch(...))). Skip if the full tree isn't in the store
                // yet — don't risk an editable session over the subset;
                // ensureSessionsForNotes retries.
                val fullLines = NoteStore.getSubtreeNote(note.id)?.lines ?: continue
                newSessions += note.id to buildViewSession(note.id, fullLines, hopperVisibleIds(note))
            } else {
                // A non-synthesized backing may still be a CHILD subtree
                // (view(branch(...))): linesOf (root-only) returns null, so fall
                // back to the subtree reconstruction before giving up.
                val lines = linesOf(note) ?: NoteStore.getSubtreeNote(note.id)?.lines ?: continue
                newSessions += note.id to buildViewSession(note.id, lines)
            }
        }
        if (newSessions.isEmpty()) return emptyList()
        for ((id, session) in newSessions) viewSessions[id] = session
        return newSessions.map { it.first }
    }

    /**
     * The visible line ids of a synthesized (hopper) note — the label + the
     * first-N-unchecked subtrees. This subset is what the filter shows; the
     * session itself holds the FULL backing note. Empty when reconstruction
     * healed the synthesized note to null lines.
     */
    private fun hopperVisibleIds(synthNote: Note): Set<String> =
        synthNote.lines?.map { it.branchId }?.toSet() ?: emptySet()

    /**
     * Build a display-mode session from pre-resolved, structurally-valid
     * [lines].
     *
     * CRITICAL: savedBaseline MUST match the joined-lines form so [InlineEditSession.isDirty] returns false
     * on a freshly-loaded session. Using the parent doc's first-line-only `NoteBranch.selfLine` here would
     * make every multi-line session permanently dirty and save 30+ no-op items on every save.
     */
    private fun buildViewSession(
        noteId: String,
        lines: List<NoteLine>,
        hopperVisibleIds: Set<String>? = null,
    ): InlineEditSession {
        val editorState = EditorState()
        editorState.initFromNoteLines(lines, preserveCursor = false)
        // (the flip): the editor's text is tab-free (depth lives in parentBranchId), but the raw NoteLine content re-prefixes tabs.
        val controller = EditorController(editorState)
        // Hopper: line 0 (the label) is a fixed boundary — see EditorController.protectTopLine.
        if (hopperVisibleIds != null) controller.protectTopLine = true
        return InlineEditSession(
            noteId = noteId,
            editorState = editorState,
            controller = controller,
        ).also { if (hopperVisibleIds != null) it.initHopper(hopperVisibleIds, lines) }
    }

    /**
     * Remove sessions for notes no longer displayed in view directives.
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
        onExecuteDirectives?.invoke(session) { results ->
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
     * Set by the screen that provides the ViewModel. Takes the session (not just its
     * text) so the executor can key the once-cache per note + line — see
     * NoteDirectiveManager.executeDirectivesForContent.
     */
    var onExecuteDirectives: ((InlineEditSession, (Map<String, DirectiveResult>) -> Unit) -> Unit)? = null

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
        onExecuteDirectives?.invoke(session) { results ->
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
    fun toggleDirectiveExpanded(directiveKey: String) {
        activeSession?.toggleDirectiveExpanded(directiveKey)
    }

    /**
     * Collapse one expanded directive in the active session.
     */
    fun collapseDirective(directiveKey: String) {
        activeSession?.collapseDirective(directiveKey)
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

                val editorState = activeSession?.editorState ?: return@let
                val line = editorState.lines.getOrNull(lineIndex) ?: return@let
                val content = line.content
                // Locate the directive by its source text — the key is a content hash
                // (onceAwareKey), NOT a "lineId:offset", so startOffsetFromKey can't
                // recover the position (it always returned null → the edit was dropped).
                val startOffset = content.indexOf(oldSourceText).takeIf { it >= 0 } ?: return@let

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

        // Collapse the confirmed directive
        activeSession?.collapseDirective(directiveKey)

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
