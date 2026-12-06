package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore

/**
 * The shared editing-session core for BOTH the main editor and the embedded (inline view-directive) editor.
 *
 * Wraps an already-initialized [editorState] + [controller]; the baseline is
 * captured from whatever's currently in [editorState] at construction. Callers
 * that build the editor from note lines must initialize it BEFORE constructing
 * the session.
 *
 * [InlineEditSession] extends this, adding directive-expansion ergonomics. The
 * main editor holds a plain `EditSession` (created in `EditorContentState`,
 * bridged to `CurrentNoteViewModel` for save/reload orchestration).
 *
 * (The web `EditSession` additionally carries `snapshotBaseline`/`adoptBaseline`
 * for its instant tab-switch cache, which stores/restores the clean baseline so
 * an unsaved delta survives a switch. Android's tab cache doesn't carry editor
 * baselines, so those accessors are web-only — re-add here if that changes.)
 */
@Stable
open class EditSession(
    val noteId: String,
    val editorState: EditorState,
    val controller: EditorController,
) {
    /**
     * The full joined-lines content this session was initialized from / last
     * synced to. Compared against [editorState]'s `text` to compute [isDirty].
     */
    var savedBaseline by mutableStateOf(editorState.text)
        private set

    /**
     * The `parentBranchId` chain at the saved/synced baseline, parallel to [savedBaseline]'s lines.
     */
    private var savedBaselineIds = editorState.lines.map { it.effectiveId }
    private var savedBaselineParents: List<String?> = editorState.lines.map { it.parentBranchId }

    init {
        editorState.onBandDisplayOrderChanged = { now, zone ->
            val texts = savedBaseline.split('\n')
            val depths = mutableMapOf<String, Int>()
            val tabbed = texts.mapIndexed { i, text ->
                val parent = savedBaselineParents.getOrNull(i)
                val depth = if (i == 0 || parent == savedBaselineIds.firstOrNull()) 0 else (depths[parent] ?: -1) + 1
                depths[savedBaselineIds[i]] = depth
                "\t".repeat(depth.coerceAtLeast(0)) + text
            }
            val permutation = org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.sortCompletedToBottomIndexed(tabbed, now, zone)
            savedBaseline = permutation.joinToString("\n") { texts[it] }
            savedBaselineParents = permutation.map { savedBaselineParents[it] }
            savedBaselineIds = permutation.map { savedBaselineIds[it] }
        }
    }

    private fun currentParents(): List<String?> = editorState.lines.map { it.parentBranchId }

    /**
     * `children` snapshot captured at session start, keyed by id for the root
     * and every live descendant. Anchors the 3-way merge in
     * [NoteRepository.planSave] at every depth. Refreshed after each save via
     * [refreshChildrenBase] and on external reload via [reloadFrom].
     */
    private var childrenBases: Map<String, List<String>> = NoteStore.snapshotChildrenBases(noteId)

    fun getChildrenBases(): Map<String, List<String>> = childrenBases

    /**
     * Refresh from the just-committed save's own post-write state. Reading from
     * `NoteStore.snapshotChildrenBases` here would race the Firestore listener
     * echo: branches may not yet reflect the save, leaving a stale base that
     * causes the next save's 3-way merge to re-add removed items.
     */
    fun refreshChildrenBase(postSaveChildren: Map<String, List<String>>) {
        childrenBases = postSaveChildren
    }

    val isDirty: Boolean
        get() = editorState.occurrenceReversals.isNotEmpty() || editorState.historyChanges.isNotEmpty() || editorState.text != savedBaseline || currentParents() != savedBaselineParents

    /** The current (tab-free) content of the editor. */
    val text: String get() = editorState.text

    /**
     * Everything a save persists, captured in one synchronous step BEFORE the save's await. Edits
     * made while the save is in flight are not in it, so [markSaved] leaves them dirty instead of
     * recording them as saved.
     */
    class SaveSnapshot internal constructor(
        internal val text: String,
        internal val parents: List<String?>,
        internal val ids: List<String>,
        internal val lineTexts: Map<String, String>,
        internal val branchIds: List<String>,
        internal val historyChanges: Map<String, org.alkaline.taskbrain.data.HistoryChange>,
        internal val occurrenceReversals: Map<String, org.alkaline.taskbrain.data.LineHistoryEntry>,
    )

    fun beginSave(): SaveSnapshot = SaveSnapshot(
        text = editorState.text,
        parents = currentParents(),
        ids = editorState.lines.map { it.effectiveId },
        lineTexts = editorState.lines.associate { it.effectiveId to it.text },
        branchIds = editorState.lines.flatMap { it.branchIds },
        historyChanges = editorState.historyChanges.toMap(),
        occurrenceReversals = editorState.occurrenceReversals.toMap(),
    )

    /**
     * Record [snapshot] (taken by [beginSave] before the save's await) as saved. Default: the
     * current state, for synchronous callers that just wrote it.
     */
    fun markSaved(snapshot: SaveSnapshot = beginSave()) {
        savedBaseline = snapshot.text
        savedBaselineParents = snapshot.parents
        savedBaselineIds = snapshot.ids
        // Every saved line now has a doc — record its ids so identity logic (merge
        // head-selection, hopper, cut-reclaim) treats them as saved.
        editorState.markLinesSaved(snapshot.lineTexts, snapshot.branchIds, snapshot.historyChanges, snapshot.occurrenceReversals)
    }

    /** Update the baseline content after an external change was applied to the EditorState. */
    fun resetBaseline(text: String) {
        savedBaseline = text
        savedBaselineParents = currentParents()
        savedBaselineIds = editorState.lines.map { it.effectiveId }
    }

    /**
     * Save payload for this session — delegates to the shared
     * [EditorState.toNoteLines] so the main editor and inline sessions can never
     * drift on payload construction. Pins line 0 to this session's [noteId].
     */
    fun getTrackedLines(): List<NoteLine> = editorState.toNoteLines(rootIdOverride = noteId)

    /**
     * Per-line head branchIds, parallel to `editorState.text`'s lines. The head
     * id is what `matchLinesToIds` uses to detect foreign-tree paste
     * lines (carrying the source session's real id) and preserve them through
     * save instead of re-allocating a fresh doc.
     */
    fun getEditorBranchIds(): List<String?> = editorState.headBranchIds()

    /**
     * Re-initialize the editor from an authoritative external state (NoteStore
     * reconstruction) and re-anchor the baseline + merge base to it. The single
     * external-reload body shared by the main editor's reload effect and the
     * inline resync — so the two can't drift on the reload sequence.
     *
     * Does NOT touch undo state — callers own that.
     */
    fun reloadFrom(lines: List<NoteLine>, preserveCursor: Boolean = true) {
        controller.resetPendingSoftDeletes()
        editorState.initFromNoteLines(lines, preserveCursor = preserveCursor)
        savedBaseline = editorState.text
        savedBaselineParents = currentParents()
        savedBaselineIds = editorState.lines.map { it.effectiveId }
        childrenBases = NoteStore.snapshotChildrenBases(noteId)
    }
}
