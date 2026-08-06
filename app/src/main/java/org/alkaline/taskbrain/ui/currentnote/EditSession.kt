package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore

/**
 * The shared editing-session core for BOTH the main editor and the embedded
 * (inline view-directive) editor. Owns the session bookkeeping that used to be
 * reimplemented de-normalized on each surface — and drifted (see
 * `docs/main-vs-inline-editor.md` "Flip-era save/flush parity"): the saved
 * baseline (text + structural `parentBranchId` chain), the 3-way-merge
 * `childrenBases`, dirty detection, the save payload, the created-id remap, and
 * the external-reload body.
 *
 * Wraps an already-initialized [editorState] + [controller]; the baseline is
 * captured from whatever's currently in [editorState] at construction. Callers
 * that build the editor from note lines must initialize it BEFORE constructing
 * the session.
 *
 * [InlineEditSession] extends this, adding directive-expansion ergonomics. The
 * main editor holds a plain `EditSession` (created in `EditorContentState`,
 * bridged to `CurrentNoteViewModel` for save/reload orchestration — task #30).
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
     *
     * **Shape contract**: this MUST be the TAB-FREE editor form (post-flip the
     * editor encodes depth in `parentBranchId`, not tabs) — the same shape as
     * `editorState.text`. NEVER set this to `NoteStore.getBranch(id).selfLine`,
     * the first-line-only Firestore field — that asymmetry was the 581c5a1
     * regression. See `InlineEditSessionTest`.
     */
    var savedBaseline by mutableStateOf(editorState.text)
        private set

    /**
     * The `parentBranchId` chain at the saved/synced baseline, parallel to
     * [savedBaseline]'s lines. Post-flip, structural edits (indent / unindent /
     * move) change depth via `parentBranchId` and leave the text untouched, so
     * [savedBaseline] (text) alone can't detect them — comparing this too is
     * what makes a reparent register as an unsaved edit instead of an
     * undoable-but-lost one.
     */
    private var savedBaselineParents: List<String?> = editorState.lines.map { it.parentBranchId }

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
        get() = editorState.text != savedBaseline || currentParents() != savedBaselineParents

    /** The current (tab-free) content of the editor. */
    val text: String get() = editorState.text

    /**
     * Mark the current content as saved, resetting the dirty state. Accepts
     * optional pre-computed content to avoid a redundant `editorState.text` read
     * and to anchor the baseline to the save's prepare-time text (matching the
     * web coordinator).
     */
    fun markSaved(savedContent: String? = null) {
        savedBaseline = savedContent ?: editorState.text
        savedBaselineParents = currentParents()
    }

    /** Update the baseline content after an external change was applied to the EditorState. */
    fun resetBaseline(text: String) {
        savedBaseline = text
        savedBaselineParents = currentParents()
    }

    /**
     * Save payload for this session — delegates to the shared
     * [EditorState.toNoteLines] so the main editor and inline sessions can never
     * drift on payload construction. Pins line 0 to this session's [noteId].
     */
    fun getTrackedLines(): List<NoteLine> = editorState.toNoteLines(rootIdOverride = noteId)

    /**
     * Per-line head branchIds, parallel to `editorState.text`'s lines. The head
     * id is what `matchLinesToIds` Phase 0 uses to detect foreign-tree paste
     * lines (carrying the source session's real id) and preserve them through
     * save instead of re-allocating a fresh doc.
     */
    fun getEditorBranchIds(): List<String?> = editorState.lines.map { it.branchIds.firstOrNull() }

    /**
     * Replaces sentinel head ids with the real Firestore ids the save just
     * allocated, looked up by sentinel id (not by line index) so a mid-save line
     * insert/delete doesn't land the real id on the wrong line. See
     * `docs/line-id-stability-catalog.md` Gap B (D6).
     */
    fun applyCreatedIds(trackedLines: List<NoteLine>, createdBranchIds: Map<Int, String>) {
        if (createdBranchIds.isEmpty()) return
        val sentinelToReal = HashMap<String, String>(createdBranchIds.size)
        for ((index, realId) in createdBranchIds) {
            val tracked = trackedLines.getOrNull(index) ?: continue
            if (BranchIdSentinel.isSentinel(tracked.branchId)) {
                sentinelToReal[tracked.branchId] = realId
            }
        }
        if (sentinelToReal.isNotEmpty()) editorState.replaceSentinelIds(sentinelToReal)
    }

    /**
     * Re-initialize the editor from an authoritative external state (NoteStore
     * reconstruction) and re-anchor the baseline + merge base to it. The single
     * external-reload body shared by the main editor's reload effect and the
     * inline resync — so the two can't drift on the reload sequence.
     *
     * Drops the pending-soft-delete tracker (an external reload supersedes any
     * locally-recorded removals) and refreshes `childrenBases` to the just-loaded
     * remote state (mirrors the old `captureLocalBase` — without it a later local
     * delete could resurrect a remotely-added child via the stale 3-way merge
     * base). Does NOT touch undo state — callers own that.
     */
    fun reloadFrom(lines: List<NoteLine>, preserveCursor: Boolean = true) {
        controller.resetPendingSoftDeletes()
        editorState.initFromNoteLines(lines, preserveCursor = preserveCursor)
        savedBaseline = editorState.text
        savedBaselineParents = currentParents()
        childrenBases = NoteStore.snapshotChildrenBases(noteId)
    }
}
