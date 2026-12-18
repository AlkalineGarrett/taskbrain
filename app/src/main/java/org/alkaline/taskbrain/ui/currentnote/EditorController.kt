package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import org.alkaline.taskbrain.data.BranchId
import org.alkaline.taskbrain.data.DeletionSource
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.isCancelledLine
import org.alkaline.taskbrain.data.isCheckedLine
import org.alkaline.taskbrain.data.isClosedLine
import org.alkaline.taskbrain.data.isExplicitlyClosedLine
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionCoordinates
import org.alkaline.taskbrain.ui.currentnote.undo.AlarmSnapshot
import org.alkaline.taskbrain.ui.currentnote.undo.CommandType
import org.alkaline.taskbrain.ui.currentnote.undo.UndoManager
import org.alkaline.taskbrain.ui.currentnote.undo.UndoSnapshot
import org.alkaline.taskbrain.ui.currentnote.util.ClipboardParser
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.alkaline.taskbrain.ui.currentnote.util.PasteHandler
import org.alkaline.taskbrain.ui.currentnote.util.PasteResult
import java.time.ZoneId

/**
 * Operation types for discrete editing actions.
 *
 * NOTE: TYPING, ENTER, and LINE_MERGE are NOT in this enum because they have
 * specialized handling:
 * - TYPING: Implicit via focus changes (already works correctly)
 * - ENTER: Already correctly handled in splitLine()
 * - LINE_MERGE: Already correctly handled in mergeToPreviousLine()/mergeNextLine()
 */
enum class OperationType {
    COMMAND_BULLET,   // Each press is separate undo step
    COMMAND_CHECKBOX, // Each press is separate undo step
    COMMAND_INDENT,   // Consecutive indent/unindent are grouped
    PASTE,            // Always own undo step
    CUT,              // Always own undo step
    DELETE_SELECTION, // Always own undo step
    CHECKBOX_TOGGLE,  // Gutter checkbox toggle - same as COMMAND_CHECKBOX
    ALARM_SYMBOL,     // Alarm symbol insertion - commits pending, captures state
    MOVE_LINES,       // Consecutive moves of same lines are grouped
    RECYCLE,          // Defer past same-state siblings — each press is its own undo step
    DIRECTIVE_EDIT,   // Confirming directive edit row - always separate undo step
    SORT_COMPLETED,   // Save-time sort of checked lines to bottom - always separate undo step
}

/**
 * State for move up/down buttons.
 */
data class MoveButtonState(
    val isEnabled: Boolean,
    val isWarning: Boolean
)

/**
 * Centralized controller for all editor state modifications.
 *
 * This is the SINGLE CHANNEL through which all state changes flow.
 * Benefits:
 * - Single source of truth
 * - Predictable state transitions
 * - Easy debugging (all changes go through one place)
 * - Proper notification of changes
 *
 * Usage:
 * - ImeState forwards all IME events here
 * - UI components call controller methods instead of directly modifying state
 * - State changes automatically trigger recomposition via stateVersion
 */
class EditorController(
    internal val state: EditorState,
    val undoManager: UndoManager = UndoManager()
) {
    /**
     * Hidden lines (completed lines when showCompleted=false), stored by stable
     * line identity so the set survives reorders. [hiddenIndices] below is a
     * positional shim over it — the UI layer keeps assigning/reading indices while
     * identity is the stored truth.
     */
    var hiddenLineIds: Set<String> = emptySet()

    /** Positional shim over [hiddenLineIds]: reads derive current indices from the
     *  stored ids; writes store each line's `effectiveId`. */
    var hiddenIndices: Set<Int>
        get() = state.lines.indices.filter { state.lines[it].effectiveId in hiddenLineIds }.toSet()
        set(indices) { hiddenLineIds = indices.mapNotNull { state.lines.getOrNull(it)?.effectiveId }.toSet() }

    /**
     * Hopper boundary. When true, line 0 (the note's label) is a
     * FIXED boundary: it can't be moved, and no line can move above it. Required
     * because a hopper session edits the FULL backing note and `planSave` pins line
     * 0 to the note id — so moving a task to index 0 would make it the root and
     * demote the note's title (data corruption). Set on the hopper session's controller.
     */
    var protectTopLine = false

    private val moveHiddenIndices: Set<Int>
        get() = hiddenIndices - state.scheduledHiddenIndices

    /** Whether a [moveUp] from the current selection/block would cross the
     *  protected top boundary (move the label, or land a line at index 0). */
    private fun moveCrossesTopBoundary(moveUp: Boolean): Boolean {
        if (!protectTopLine) return false
        val range = if (state.hasSelection) state.getSelectedLineRange() else state.getLogicalBlock(state.focusedLineIndex)
        if (range.first == 0) return true
        return state.getMoveTarget(moveUp = moveUp, hiddenIndices = moveHiddenIndices) == 0
    }

    /**
     * Lines recently toggled from unchecked to checked — kept visible (reduced
     * opacity) until the next save. Stored by identity ([recentlyCheckedLineIds])
     * so a check-then-move fades the right line; [recentlyCheckedIndices] is a
     * read-only positional shim for the render consumers.
     */
    val recentlyCheckedLineIds: MutableSet<String> = mutableSetOf()
    val recentlyCheckedIndices: Set<Int>
        get() = state.lines.indices.filter { state.lines[it].effectiveId in recentlyCheckedLineIds }.toSet()

    companion object {
        /** Shared across all EditorController instances so cut in one embedded note
         *  can recover branchIds when pasted into a different embedded note. */
        private var sharedCutLines: List<LineState> = emptyList()
    }

    /**
     * Walks from [fromIndex] in [direction] (-1 = up, 1 = down), skipping any
     * lines in [hiddenIndices]. Returns the first visible line index, or null
     * if the walk runs off the edge. Callers typically pass `lineIndex ± 1` to
     * find the visible neighbor of a given line.
     */
    fun findVisibleNeighbor(fromIndex: Int, direction: Int): Int? {
        val max = state.lines.size
        var target = fromIndex
        while (target in 0 until max) {
            if (state.lines[target].effectiveId !in hiddenLineIds) return target
            target += direction
        }
        return null
    }

    // =========================================================================
    // Undo/Redo Operations
    // =========================================================================

    val canUndo: Boolean get() = undoManager.canUndo
    val canRedo: Boolean get() = undoManager.canRedo

    /**
     * Commits any pending undo state. Call at undo boundaries:
     * - Focus changes to different line
     * - Save button clicked
     * - Undo/redo button clicked
     * - Navigate away from screen
     *
     * @param continueEditing If true, sets up a new pending snapshot for subsequent
     *        typing on the current line. Use this for save operations where the user
     *        continues editing. Don't use for navigate-away or undo/redo (which handle
     *        this separately).
     */
    fun commitUndoState(continueEditing: Boolean = false) {
        undoManager.commitPendingUndoState(state)
        if (continueEditing) {
            undoManager.beginEditingLine(state, state.focusedLineId)
        }
    }

    /**
     * Records that an alarm was created, for undo/redo tracking.
     * Ensures there's an undo entry to attach the alarm to.
     */
    fun recordAlarmCreation(alarm: AlarmSnapshot) {
        undoManager.recordAlarmCreation(alarm, state)
    }

    /**
     * Performs undo and restores the snapshot.
     * Returns the snapshot for alarm handling (caller deletes createdAlarm if present).
     */
    fun undo(): UndoSnapshot? {
        val snapshot = undoManager.undo(state) ?: return null
        restoreFromSnapshot(snapshot)
        // Set up pending state for subsequent typing on the restored line
        undoManager.beginEditingLine(state, state.focusedLineId)
        return snapshot
    }

    /**
     * Performs redo and restores the snapshot.
     * Returns the snapshot for alarm handling (caller recreates createdAlarm if present).
     */
    fun redo(): UndoSnapshot? {
        val snapshot = undoManager.redo(state) ?: return null
        restoreFromSnapshot(snapshot)
        // Set up pending state for subsequent typing on the restored line
        undoManager.beginEditingLine(state, state.focusedLineId)
        return snapshot
    }

    /**
     * Updates the alarm ID after redo recreates an alarm with a new ID.
     */
    fun updateLastUndoAlarmId(newId: String) {
        undoManager.updateLastUndoAlarmId(newId)
    }

    /**
     * Restores editor state from a snapshot.
     */
    private fun restoreFromSnapshot(snapshot: UndoSnapshot) {
        // D3: snapshot corruption (lineContents and lineBranchIds
        // disagreeing on length) silently turned missing branchIds into empty
        // lists, dropping line identity on undo. Per `feedback_surface_errors`,
        // fail loud instead.
        check(
            snapshot.lineContents.size == snapshot.lineBranchIds.size &&
                snapshot.lineContents.size == snapshot.lineParentBranchIds.size
        ) {
            "restoreFromSnapshot: undo snapshot is corrupt — " +
                "lineContents.size=${snapshot.lineContents.size} " +
                "lineBranchIds.size=${snapshot.lineBranchIds.size} " +
                "lineParentBranchIds.size=${snapshot.lineParentBranchIds.size}. " +
                "Lines would lose their identity or structure."
        }
        state.lines.clear()
        snapshot.lineContents.forEachIndexed { index, lineText ->
            state.lines.add(LineState(lineText, lineText.length, snapshot.lineBranchIds[index]).also {
                it.parentBranchId = snapshot.lineParentBranchIds[index]
            })
        }
        // restore structural parents directly from the snapshot. A restored
        // pointer that no longer resolves to a preceding line after structural edits is repaired positionally — the current
        // depths, re-derived through the shared arbiter, reattach it validly.
        if (findStructuralPointerAnomalies(state.lines).isNotEmpty()) {
            state.reassignParentsFromDepths(state.tabDepthsFromStructure(), "undo-restore")
        }
        // Prefer the stable focused-line id; fall back to the clamped snapshot
        // position when the id doesn't resolve (a tempId-only line gets a fresh
        // tempId on rebuild above, so its captured id won't be found).
        state.focusedLineIndex = indexOf(snapshot.focusedLineId)
            ?: snapshot.focusedLineIndex.coerceIn(0, state.lines.lastIndex.coerceAtLeast(0))
        state.lines.getOrNull(state.focusedLineIndex)?.let { line ->
            line.updateFull(line.text, snapshot.cursorPosition.coerceIn(0, line.text.length))
        }
        state.clearSelection()
        state.requestFocusUpdate()
        state.notifyChange()
    }

    /**
     * Resets undo history. Call when loading a new note.
     */
    fun resetUndoHistory() {
        undoManager.reset()
    }

    // =========================================================================
    // Operation Executor (centralizes undo boundary management)
    // =========================================================================

    /**
     * Executes an operation with proper undo boundary handling.
     * Pre-operation: Sets up appropriate undo state based on operation type
     * Post-operation: Commits or continues pending state as appropriate
     */
    private fun <T> executeOperation(type: OperationType, action: () -> T): T {
        handlePreOperation(type)
        val result = action()
        handlePostOperation(type)
        return result
    }

    private fun handlePreOperation(type: OperationType) {
        when (type) {
            OperationType.COMMAND_BULLET, OperationType.COMMAND_CHECKBOX,
            OperationType.CHECKBOX_TOGGLE -> {
                undoManager.recordCommand(state, commandTypeFor(type))
            }
            OperationType.COMMAND_INDENT -> {
                undoManager.recordCommand(state, CommandType.INDENT)
            }
            OperationType.PASTE, OperationType.CUT, OperationType.DELETE_SELECTION -> {
                undoManager.captureStateBeforeChange(state)
            }
            OperationType.ALARM_SYMBOL -> {
                undoManager.commitPendingUndoState(state)
                undoManager.captureStateBeforeChange(state)
            }
            OperationType.MOVE_LINES -> {
                // Move lines has its own undo handling via recordMoveCommand
            }
            OperationType.RECYCLE -> {
                undoManager.captureStateBeforeChange(state)
            }
            OperationType.DIRECTIVE_EDIT, OperationType.SORT_COMPLETED -> {
                undoManager.commitPendingUndoState(state)
                undoManager.captureStateBeforeChange(state)
            }
        }
    }

    private fun handlePostOperation(type: OperationType) {
        when (type) {
            OperationType.COMMAND_BULLET, OperationType.COMMAND_CHECKBOX,
            OperationType.CHECKBOX_TOGGLE -> {
                undoManager.commitAfterCommand(state, commandTypeFor(type))
            }
            OperationType.PASTE, OperationType.CUT, OperationType.DELETE_SELECTION -> {
                // The op's undo point was already pushed in the pre-op
                // (captureStateBeforeChange). Re-arm the pending snapshot so that
                // typing IMMEDIATELY AFTER the op is captured as its own undo step
                // — without this, paste left no pending and post-paste typing was
                // silently dropped from undo history.
                undoManager.beginEditingLine(state, state.focusedLineId)
            }
            OperationType.COMMAND_INDENT -> {
                // Indent/unindent captured a pending snapshot but never pushed or
                // marked, so canUndo stayed false after a single indent. Mark it
                // uncommitted so the undo button lights up immediately (consecutive
                // indents still group — markContentChanged no-ops once flagged).
                undoManager.markContentChanged()
            }
            OperationType.ALARM_SYMBOL -> {
                // Nothing - alarm recording happens separately
            }
            OperationType.MOVE_LINES -> {
                // Move lines has its own undo handling via recordMoveCommand/updateMoveRange
            }
            OperationType.RECYCLE -> {
                undoManager.beginEditingLine(state, state.focusedLineId)
            }
            OperationType.DIRECTIVE_EDIT, OperationType.SORT_COMPLETED -> {
                undoManager.beginEditingLine(state, state.focusedLineId)
            }
        }
    }

    private fun commandTypeFor(type: OperationType): CommandType = when (type) {
        OperationType.COMMAND_BULLET -> CommandType.BULLET
        OperationType.COMMAND_CHECKBOX, OperationType.CHECKBOX_TOGGLE -> CommandType.CHECKBOX
        OperationType.COMMAND_INDENT -> CommandType.INDENT
        else -> CommandType.OTHER
    }

    // =========================================================================
    // Command Operations (moved from EditorState, wrapped with undo handling)
    // =========================================================================

    /**
     * Toggles bullet prefix on the current line.
     * Each press is a separate undo step.
     */
    fun toggleBullet() = executeOperation(OperationType.COMMAND_BULLET) {
        state.toggleBulletInternal()
    }

    /**
     * Toggles checkbox prefix on the current line.
     * Cycles: nothing → unchecked → checked → removed
     * Each press is a separate undo step.
     */
    fun toggleCheckbox() {
        val range = state.getSelectedLineRange()
        // Capture each line's before-state so the command-bar toggle drives the SAME implication
        // cascade as a gutter tap (docs/unified-schedule.md) — no perplexing inconsistency between
        // the two ways to check a box. The command-bar cycle only ever produces ☐/☑/plain (never
        // ⊘/▣), so "closed after" == "checked after".
        val before = range.associateWith { i ->
            val line = state.lines.getOrNull(i)
            val wasUnchecked = (line?.prefix ?: "").contains(LinePrefixes.CHECKBOX_UNCHECKED)
            wasUnchecked to isClosedLine(line?.text ?: "")
        }
        val implied = mutableListOf<Int>()
        val reverted = mutableListOf<Int>()
        executeOperation(OperationType.COMMAND_CHECKBOX) {
            state.toggleCheckboxInternal()
            for ((i, b) in before) {
                val nowChecked = state.lines.getOrNull(i)?.let { isCheckedLine(it.text) } ?: false
                when {
                    b.first && nowChecked -> implied += cascadeImpliedToDescendants(i)   // ☐→☑ closes it
                    b.second && !nowChecked -> reverted += cascadeRevertImpliedToDescendants(i) // closed→open
                }
            }
        }
        for ((lineIndex, b) in before) trackRecentlyChecked(lineIndex, b.first)
        implied.forEach { trackRecentlyClosed(it) }
        reverted.forEach { untrackRecentlyClosed(it) }
    }

    /**
     * Indents selected lines or current line.
     * Consecutive indent/unindent presses are grouped into one undo step.
     */
    fun indent() = executeOperation(OperationType.COMMAND_INDENT) {
        state.indentInternal(hiddenIndices)
    }

    /**
     * Unindents selected lines or current line.
     * Consecutive indent/unindent presses are grouped into one undo step.
     */
    fun unindent() = executeOperation(OperationType.COMMAND_INDENT) {
        state.unindentInternal(hiddenIndices)
    }

    /**
     * Pastes text with structure-aware handling (prefix merging, indent shifting, etc.).
     * See docs/paste-requirements.md for the full specification.
     */
    fun paste(plainText: String, html: String? = null) = executeOperation(OperationType.PASTE) {
        val parsed = ClipboardParser.parse(plainText, html)
        val cutLines = sharedCutLines
        sharedCutLines = emptyList()
        // Pre-record selection lines so PasteHandler's "replace the selection"
        // semantics tag any genuinely-removed ids. Lines that the new paste
        // re-claims (same id reappears) survive — the stale tag is harmless.
        if (state.hasSelection) {
            recordRemovalForRange(state.getSelectedLineRange(), DeletionSource.PASTE_REPLACE)
        }
        val result = PasteHandler.execute(
            state.lines.toList(),
            state.focusedLineIndex,
            state.selection,
            parsed,
            cutLines.takeIf { it.isNotEmpty() },
        )
        // The sharedCutLines path inside PasteHandler recovered each cut
        // line's real noteId already — drop those ids from the cross-save
        // buffer so a second paste of the same content doesn't double-claim.
        for (cl in cutLines) {
            val id = cl.branchIds.firstOrNull()
            if (id != null && NoteStore.getBranch(id) != null) NoteStore.clearPendingCut(id)
        }
        // Cross-save reclaim: a pasted line with an unsaved head ID
        // did not recover from this session's sharedCutLines. Try the
        // NoteStore cut buffer — content match recovers cuts parked as
        // cut-delete by an intervening save.
        for (line in result.lines) {
            val head = line.branchIds.firstOrNull()
            if (head != null && NoteStore.getBranch(head) == null) {
                val stripped = line.text.trimStart('\t')
                val reclaimed = NoteStore.tryReclaim(stripped)
                if (reclaimed != null) line.branchIds = listOf(reclaimed)
            }
        }
        applyPasteResult(result)
    }

    /**
     * Replace `state.lines` wholesale without ever passing through an
     * empty intermediate state. The naive `clear() + addAll(...)` makes
     * `state.lines` momentarily empty, which Compose may snapshot — and
     * any observer that fires during that window (a lifecycle save
     * triggered by a phantom activity-stop, the save button, an external
     * change handler) sees a degenerate editor. The save planner then
     * thinks every existing child should be soft-deleted, and only the
     * content-drop guard prevents data loss.
     *
     * Wrapping in [Snapshot.withMutableSnapshot] commits both ops as a
     * single atomic transaction visible to readers.
     */
    private fun replaceAllLinesAtomically(newLines: List<LineState>) {
        Snapshot.withMutableSnapshot {
            state.lines.clear()
            state.lines.addAll(newLines)
        }
    }

    /**
     * Apply a [PasteResult] to the editor state — replace lines, place
     * the cursor, clear selection, and notify. Shared by [paste] and
     * [moveSelectionTo] so both apply pastes identically.
     */
    private fun applyPasteResult(result: PasteResult) {
        // paste is the one tab→structure boundary that survives the flip —
        // the clipboard payload carries indentation as leading tabs, so freshly-pasted
        // lines arrive tab-prefixed while lines retained from the editor are tab-free.
        // Capture each retained line's pre-paste depth by head id (its identity is
        // unchanged through the paste), so retained lines keep their existing depth and
        // pasted lines take the depth their tabs encode — then strip the tabs so no tab
        // ever lands in LineState.text.
        val preDepths = state.tabDepthsFromStructure()
        val depthByHead = HashMap<String, Int>()
        state.lines.forEachIndexed { i, l ->
            val h = l.branchIds.firstOrNull()
            if (h != null && !depthByHead.containsKey(h)) depthByHead[h] = preDepths[i]
        }

        val depths = result.lines.map { l ->
            val tabs = tabDepth(l.text)
            if (tabs > 0) tabs // freshly pasted line — depth from its tabs
            else l.branchIds.firstOrNull()?.let { depthByHead[it] } ?: 0
        }
        // The reported cursor position is measured on the (still-tabbed) cursor line;
        // shift it left by that line's tab count when we strip.
        val cursorTabs = tabDepth(result.lines.getOrNull(result.cursorLineIndex)?.text ?: "")
        // Strip leading tabs from pasted lines.
        result.lines.forEach { l ->
            val tabs = tabDepth(l.text)
            if (tabs > 0) l.updateFull(l.text.substring(tabs), (l.cursorPosition - tabs).coerceAtLeast(0))
        }

        replaceAllLinesAtomically(result.lines)
        state.focusedLineIndex = result.cursorLineIndex
        state.lines.getOrNull(result.cursorLineIndex)?.let { line ->
            line.updateFull(line.text, (result.cursorPosition - cursorTabs).coerceIn(0, line.text.length))
        }
        state.reassignParentsFromDepths(depths, "paste")
        state.clearSelection()
        state.requestFocusUpdate()
        state.notifyChange()
    }

    // =========================================================================
    // Drag-move callbacks (called by the gesture handler)
    // =========================================================================

    /** Update the drop-cursor position to track the user's finger. */
    fun onMoveDragUpdate(globalOffset: Int) {
        val (idx, localOffset) = state.getLineAndLocalOffset(globalOffset)
        state.dropCursorLineIndex = idx
        state.dropCursorLocalOffset = localOffset
    }

    /** Finger released over a valid drop target — clear cursor, perform the move. */
    fun onMoveDragCommit(globalOffset: Int) {
        state.dropCursorLineIndex = null
        moveSelectionTo(globalOffset)
    }

    /** Gesture interrupted (cancellation, scroll takeover, key change) — clear cursor. */
    fun cancelMoveDrag() {
        state.dropCursorLineIndex = null
    }

    // =========================================================================
    // Deletion-source tracking
    // =========================================================================

    /**
     * Per-line deletion source for the next save. Every line-removal site
     * in the editor records its source here before mutating state; the
     * save layer reads this map to stamp source-tagged `deletionBatchId`s
     * onto the docs in its `toDelete` set.
     *
     * Stale entries (a tagged id that ends up surviving — e.g. a moved
     * selection that re-attaches at the drop target) are harmless: the
     * save only consults the map for ids it's already decided to delete.
     */
    private val pendingSoftDeletes = mutableMapOf<String, DeletionSource>()

    /** Consume and clear the tracker. Called by the ViewModel at save time. */
    fun consumePendingSoftDeletes(): Map<String, DeletionSource> {
        val out = pendingSoftDeletes.toMap()
        pendingSoftDeletes.clear()
        return out
    }

    /** Discard any tracked entries — used when the editor is re-initialized for a new note. */
    fun resetPendingSoftDeletes() {
        pendingSoftDeletes.clear()
    }

    private fun recordRemoval(branchIds: Iterable<String>, source: DeletionSource) {
        for (id in branchIds) {
            pendingSoftDeletes[id] = source
        }
    }

    private fun recordRemovalForRange(range: IntRange, source: DeletionSource) {
        val last = range.last.coerceAtMost(state.lines.lastIndex)
        if (range.first < 0 || last < range.first) return
        for (i in range.first..last) recordRemoval(state.lines[i].branchIds, source)
    }

    /**
     * Move the current selection to [targetGlobalOffset] (drop position).
     * Mirrors `EditorController.moveSelectionTo` on web.
     *
     * No-op if there's no selection or the target is inside the selection.
     * Otherwise: snapshot the selected lines (with branchIds), delete them,
     * and re-paste at the adjusted target. The snapshots feed into
     * [PasteHandler.execute]'s `cutLines` so the moved lines retain their
     * Firestore doc ids.
     *
     * Two safety nets:
     * - The whole op is wrapped in [Snapshot.withMutableSnapshot] so
     *   Compose observers can't see a half-mutated editor between
     *   delete-selection and apply-paste.
     * - A pre/post invariant check logs (does NOT throw) if any real
     *   Firestore doc id was lost across the op. The save planner's
     *   content-drop guard is the production backstop;
     *   `MoveSelectionToTest` enforces the invariant in CI.
     */
    fun moveSelectionTo(targetGlobalOffset: Int) {
        if (!state.hasSelection) return
        val (selStart, selEnd) = SelectionCoordinates.getEffectiveSelectionRange(
            state.text, state.selection,
        )
        if (targetGlobalOffset in selStart..selEnd) return

        val realIdsBefore = state.lines
            .flatMap { it.branchIds }
            .filter { state.savedBranchIds.contains(it) }
            .toSet()

        executeOperation(OperationType.PASTE) {
            // Without this outer snapshot, an observer that runs between
            // delete-selection and apply-paste sees a half-modified editor.
            // A lifecycle ON_STOP save firing in that window would persist
            // the half-state (e.g., post-delete + pre-paste = 1 surviving
            // line over a multi-child note → content-drop guard trips).
            Snapshot.withMutableSnapshot {
                val range = state.getSelectedLineRange()
                // Most cuts re-attach via PasteHandler.execute's reuse, so they
                // won't end up in toDelete; tagging them is a safety net for
                // edge cases where a moved id ends up genuinely removed.
                recordRemovalForRange(range, DeletionSource.MOVE)
                val cutLines = state.lines.subList(range.first, range.last + 1)
                    .map { LineState(it.text, branchIds = it.branchIds.toList()) }
                for (line in cutLines) {
                    val id = line.branchIds.firstOrNull()
                    if (id != null && NoteStore.getBranch(id) != null) {
                        NoteStore.recordCut(id, line.text.trimStart('\t'))
                    }
                }

                val clipText = getSelectedTextWithPrefix()
                if (clipText.isEmpty()) return@withMutableSnapshot

                state.deleteSelectionInternal()

                val adjustedTarget = if (targetGlobalOffset > selEnd) {
                    targetGlobalOffset - (selEnd - selStart)
                } else {
                    targetGlobalOffset
                }
                val (lineIndex, localOffset) = state.getLineAndLocalOffset(adjustedTarget)
                state.focusedLineIndex = lineIndex
                state.lines.getOrNull(lineIndex)?.let { line ->
                    line.updateFull(line.text, localOffset)
                }

                val parsed = ClipboardParser.parse(clipText, null)
                val result = PasteHandler.execute(
                    state.lines.toList(),
                    state.focusedLineIndex,
                    state.selection,
                    parsed,
                    cutLines.takeIf { it.isNotEmpty() },
                )
                for (cl in cutLines) {
                    val id = cl.branchIds.firstOrNull()
                    if (id != null && NoteStore.getBranch(id) != null) NoteStore.clearPendingCut(id)
                }
                applyPasteResult(result)
            }
        }

        val realIdsAfter = state.lines
            .flatMap { it.branchIds }
            .filter { state.savedBranchIds.contains(it) }
            .toSet()
        val lost = realIdsBefore - realIdsAfter
        if (lost.isNotEmpty()) {
            android.util.Log.e(
                "EditorController",
                "moveSelectionTo lost ${lost.size} real noteId(s): $lost. " +
                    "Editor's lines now: ${state.lines.size}. " +
                    "Selection moved [$selStart..$selEnd] to $targetGlobalOffset."
            )
        }
    }

    /**
     * Cuts selected text to clipboard.
     * Always creates its own undo step.
     * Returns the cut text, or null if nothing was selected.
     */
    fun cutSelection(clipboard: ClipboardManager): String? {
        if (!state.hasSelection) return null
        return executeOperation(OperationType.CUT) {
            // Capture cut lines (with branchIds) before deletion for paste recovery
            val range = state.getSelectedLineRange()
            sharedCutLines = state.lines.subList(range.first, range.last + 1)
                .map { LineState(it.text, branchIds = it.branchIds.toList()) }

            // Feed every cut line with a real noteId into the cross-save
            // reclaim buffer. Source-note save will skip soft-delete; if a
            // paste in this session matches by content, the line keeps its
            // original noteId. Unmatched cuts get cut-delete on save so
            // they're parked, not orphaned. Content key is tab-stripped so
            // paste at any indent level can match.
            for (line in sharedCutLines) {
                val id = line.branchIds.firstOrNull()
                if (id != null && NoteStore.getBranch(id) != null) {
                    NoteStore.recordCut(id, line.text.trimStart('\t'))
                }
            }

            val clipText = getSelectedTextWithPrefix(normalizeIndentToRoot = true)
            if (clipText.isNotEmpty()) {
                clipboard.setText(AnnotatedString(clipText))
                state.deleteSelectionInternal()
            }
            clipText.takeIf { it.isNotEmpty() }
        }
    }

    // Keep undo boundaries at the call sites: explicit delete is a command,
    // while keyboard deletion participates in the current editing operation.
    private fun deleteSelectedContent() {
        recordRemovalForRange(state.getSelectedLineRange(), DeletionSource.SELECTION_DELETE)
        state.deleteSelectionInternal()
    }

    /**
     * Deletes selected text.
     * Always creates its own undo step.
     */
    fun deleteSelectionWithUndo() {
        if (!state.hasSelection) return
        executeOperation(OperationType.DELETE_SELECTION) {
            deleteSelectedContent()
        }
    }

    /**
     * Inserts text at the end of the current line (for alarm symbol).
     * Commits pending state and creates an undo point.
     */
    fun insertAtEndOfCurrentLine(text: String) =
        executeOperation(OperationType.ALARM_SYMBOL) {
            state.insertAtEndOfCurrentLineInternal(text)
        }

    /**
     * Confirms a directive edit from the edit row.
     * Creates an undo point so the change can be undone.
     *
     * @param lineId The stable id of the line containing the directive
     * @param startOffset Start position within line content (inclusive)
     * @param endOffset End position within line content (exclusive)
     * @param newText New directive source text (e.g., "[99]" replacing "[42]")
     */
    fun confirmDirectiveEdit(lineId: String, startOffset: Int, endOffset: Int, newText: String) =
        executeOperation(OperationType.DIRECTIVE_EDIT) {
            val lineIndex = indexOf(lineId) ?: return@executeOperation
            val line = state.lines.getOrNull(lineIndex) ?: return@executeOperation
            val content = line.content

            // Validate range
            if (startOffset < 0 || endOffset > content.length || startOffset > endOffset) {
                return@executeOperation
            }

            // Replace directive text in content (preserves prefix)
            val newContent = content.substring(0, startOffset) +
                             newText +
                             content.substring(endOffset)

            line.updateContent(newContent, line.contentCursorPosition)
            state.notifyChange()
        }

    // =========================================================================
    // Move Lines Operations
    // =========================================================================

    /**
     * Command-bar enablement for the indent / unindent buttons — grayed out when
     * the action can't change indentation.
     */
    fun getIndentState(): MoveButtonState =
        MoveButtonState(isEnabled = state.canIndent(hiddenIndices), isWarning = false)

    fun getUnindentState(): MoveButtonState =
        MoveButtonState(isEnabled = state.canUnindent(hiddenIndices), isWarning = false)

    /**
     * Gets the current state of the move up button.
     */
    fun getMoveUpState(): MoveButtonState {
        val target = state.getMoveTarget(moveUp = true, hiddenIndices = moveHiddenIndices)
        return MoveButtonState(
            isEnabled = !moveCrossesTopBoundary(moveUp = true) && target != null,
            isWarning = state.wouldOrphanChildren()
        )
    }

    /**
     * Gets the current state of the move down button.
     */
    fun getMoveDownState(): MoveButtonState {
        val target = state.getMoveTarget(moveUp = false, hiddenIndices = moveHiddenIndices)
        return MoveButtonState(
            isEnabled = !moveCrossesTopBoundary(moveUp = false) && target != null,
            isWarning = state.wouldOrphanChildren()
        )
    }

    /**
     * Moves the current line/selection up.
     * Consecutive moves of the same lines are grouped into one undo step.
     * @return true if the move was performed, false if at boundary
     */
    fun moveUp(): Boolean = performMove(moveUp = true)

    /**
     * Moves the current line/selection down.
     * Consecutive moves of the same lines are grouped into one undo step.
     * @return true if the move was performed, false if at boundary
     */
    fun moveDown(): Boolean = performMove(moveUp = false)

    private fun performMove(moveUp: Boolean): Boolean {
        // Hopper boundary: never move the label or land a line above it (would demote
        // the note's title on save). Guards gestures too, not just the command bar.
        if (moveCrossesTopBoundary(moveUp)) return false
        val range = if (state.hasSelection) state.getSelectedLineRange() else state.getLogicalBlock(state.focusedLineIndex)
        val target = state.getMoveTarget(moveUp = moveUp, hiddenIndices = moveHiddenIndices) ?: return false

        // Lay down a gutter-style selection over the moved range before moving:
        // Compose disposes the focused textfield during the reorder, so the
        // text cursor disappears. The blue line-selection highlight is the
        // visual anchor for "this is what just moved." moveLinesInternal
        // updates the selection to follow the new line positions.
        state.selectLineRange(range)

        // Record for undo grouping (uses range BEFORE move for grouping check)
        undoManager.recordMoveCommand(state, range)

        val newRange = state.moveLinesInternal(range, target) ?: return false
        undoManager.updateMoveRange(newRange)
        undoManager.markContentChanged()
        state.requestScrollIntoView()
        return true
    }

    /**
     * Gets the current state of the recycle button.
     */
    fun getRecycleState(): MoveButtonState =
        MoveButtonState(
            isEnabled = state.getRecyclePlan() != null,
            isWarning = false
        )

    /**
     * Move the focused line's logical block (or eligible selection) past the
     * contiguous same-state same-indent siblings that follow. Returns false
     * when there's nothing to leapfrog. Each call is its own undo entry —
     * consecutive recycles are deliberately not grouped (see docs/undo-redo-architecture.md).
     *
     * Focus stays at the original line *index* (the position the cursor was
     * in), not on the moved line. Recycle's UX is "defer this task and bring
     * up the next one" — chasing the deferred line to the bottom would make
     * the button immediately disable itself and prevent the user from
     * recycling further items at the same cursor position. This deliberately
     * diverges from move-up / move-down's focus-follows-the-line semantics.
     */
    fun recycle(): Boolean {
        val plan = state.getRecyclePlan() ?: return false
        var moved = false
        executeOperation(OperationType.RECYCLE) {
            val newRange = state.moveLinesInternal(plan.sourceRange, plan.target, "recycle")
            if (newRange != null) {
                moved = true
                state.clearSelection()
                state.focusedLineIndex = plan.sourceRange.first
                state.lines.getOrNull(plan.sourceRange.first)?.let { line ->
                    line.updateFull(line.text, line.text.length)
                }
                state.requestScrollIntoView()
            }
        }
        return moved
    }

    /**
     * The line transforms that must run at EVERY save — the Save button, tab-switch
     * flushes, lifecycle/panic saves, auto-heal, and inline-session persists — on the
     * MAIN controller AND on every dirty embedded session's controller. The single
     * home for this class so a new save transform is added once and both surfaces +
     * all save paths inherit it (see docs/main-vs-inline-editor.md). `commitUndoState`
     * stays main-only (global undo). Idempotent (the trailing-space flags are cleared
     * on trim and the sort no-ops when already sorted), so a redundant call — e.g.
     * blur-trim already ran, or saveAll re-runs it per session — is a no-op.
     */
    fun prepareForSave(nowMs: Long = System.currentTimeMillis(), zoneId: String = ZoneId.systemDefault().id) {
        // Save transforms rewrite lines (stamps, advances) and reorder them; keep the selection on
        // its lines rather than letting its global offsets land on other text.
        state.preservingSelection { applySaveTransforms(nowMs, zoneId) }
    }

    private fun applySaveTransforms(nowMs: Long, zoneId: String) {
        finalizeAutoTrailingSpaces()
        for ((id, entry) in state.occurrenceReversals) {
            val line = state.lines.find { it.effectiveId == id } ?: continue
            var text = RecurrenceBookkeeping.removeDirective(RecurrenceBookkeeping.removeDirective(line.text, "resolved_at"), "canceled_at")
            entry.due?.let { text = RecurrenceBookkeeping.setTemporalDirective(text, "due", it.replace('T', ' ')) }
            text = RecurrenceBookkeeping.setTemporalDirective(text, "reactivated_at", RecurrenceBookkeeping.wallClock(nowMs, zoneId))
            line.updateFull(LinePrefixes.addPrefix(text, LinePrefixes.CHECKBOX_UNCHECKED), 0)
            state.historyChanges[id] = org.alkaline.taskbrain.data.HistoryChange(entry, remove = true)
        }
        state.occurrenceReversals.clear()
        stampResolutionOnClosedLines(nowMs, zoneId)
        for ((id, rollover) in advanceRecurringOnSave(nowMs, zoneId)) {
            state.historyChanges[id] = org.alkaline.taskbrain.data.HistoryChange(org.alkaline.taskbrain.data.LineHistoryEntry(
                branchId = id, anchorMs = rollover.anchorMs, glyph = rollover.glyph,
                due = rollover.dueIso, resolvedAt = rollover.resolvedAtIso))
        }
        sortCompletedToBottom(nowMs, zoneId)
    }

    /** Stamp resolution audits at save. Recurring terminal glyphs get a due anchor and resolved_at; plain cancellations get canceled_at. This is idempotent and I/O-free. */
    fun stampResolutionOnClosedLines(nowMs: Long, zoneId: String): Boolean {
        var changed = false
        for (line in state.lines) {
            // Dispatch on the closing glyph so each line is parsed at most once (the
            // stamp fns each re-parse internally); open/plain lines skip both entirely.
            val stamped = if (isClosedLine(line.text))
                RecurrenceBookkeeping.stampResolvedAt(line.text, nowMs, zoneId)
                    ?: RecurrenceBookkeeping.stampCanceledAt(line.text, nowMs, zoneId)
                else null
            if (stamped == null) continue
            line.updateFull(stamped, line.cursorPosition.coerceIn(0, stamped.length))
            changed = true
        }
        return changed
    }

    /** Clock-driven band ordering preserves line objects and does not persist content. */
    fun applyBandDisplayOrder(idOrder: List<String>, nowMs: Long, zone: String) {
        // The order was computed from the lines at an earlier composition; apply it by line id,
        // and skip it if the lines have changed since (a positional permutation would drop or
        // misplace lines).
        val current = state.lines.map { it.effectiveId }
        val index = current.withIndex().associate { (i, id) -> id to i }
        if (idOrder.size != current.size || index.size != current.size || idOrder.any { it !in index }) return
        val permutation = idOrder.map { index.getValue(it) }
        if (permutation.indices.all { permutation[it] == it }) return
        state.permuteLines(permutation)
        state.onBandDisplayOrderChanged?.invoke(nowMs, zone)
        state.requestSilentUpdate()
    }

    fun advanceRecurringOnSave(nowMs: Long, zoneId: String): List<Pair<String, RecurrenceBookkeeping.OccurrenceRollover>> {
        val rollovers = mutableListOf<Pair<String, RecurrenceBookkeeping.OccurrenceRollover>>()
        // Only explicitly-closed (☑/⊘) lines advance on their own; a standalone ▣ never advances
        // independently. When a parent advances, its governed ▣ descendants advance with it.
        for (i in state.lines.indices) {
            val line = state.lines[i]
            if (!isExplicitlyClosedLine(line.text)) continue
            val rollover = RecurrenceBookkeeping.advanceCompletedOccurrence(line.text, zoneId) ?: continue
            val branchId = line.branchIds.firstOrNull() ?: continue
            line.updateFull(rollover.newLineText, line.cursorPosition.coerceIn(0, rollover.newLineText.length))
            rollovers.add(branchId to rollover)
            advanceImpliedDescendants(i, nowMs, zoneId, rollovers)
        }
        if (rollovers.isNotEmpty()) state.notifyChange()
        return rollovers
    }

    /**
     * When the parent at [parentIndex] advances, cascade to its governed `▣` descendants:
     * a recurring `▣` rolls to its next occurrence (logging history via a pushed rollover);
     * a non-recurring `▣` reverts to `☐` (no history). Uses [cascadeOverGovernedDescendants],
     * which already skips explicitly-closed (`☑`/`⊘`) subtrees and recurses through `▣`/`☐`,
     * so one call covers all governed `▣` descendants at all depths.
     */
    private fun advanceImpliedDescendants(
        parentIndex: Int,
        nowMs: Long,
        zoneId: String,
        rollovers: MutableList<Pair<String, RecurrenceBookkeeping.OccurrenceRollover>>,
    ) {
        cascadeOverGovernedDescendants(parentIndex) { d ->
            if (!d.prefix.contains(LinePrefixes.CHECKBOX_IMPLIED)) return@cascadeOverGovernedDescendants false
            val rollover = RecurrenceBookkeeping.advanceImpliedDescendant(d.text, nowMs, zoneId)
            if (rollover != null) {
                d.updateFull(rollover.newLineText, d.cursorPosition.coerceIn(0, rollover.newLineText.length))
                val branchId = d.branchIds.firstOrNull()
                if (branchId != null) rollovers.add(branchId to rollover)
            } else {
                d.setCheckedState(false) // non-recurring ▣ → revert to ☐
            }
            true
        }
    }

    /**
     * Partitions each sibling group into FUTURE, ACTIVE, HIDDEN, and COMPLETED at save.
     * Called at save time so undo restores the pre-sort order.
     * @return true if any reordering occurred
     */
    fun sortCompletedToBottom(nowMs: Long = System.currentTimeMillis(), zoneId: String = ZoneId.systemDefault().id): Boolean {
        recentlyCheckedLineIds.clear()
        val currentTexts = state.lines.map { it.text }
        // Sort using the tab-indented (depth-aware) view, but apply the permutation
        // to the tab-free texts so no tab lands back in `LineState.text`.
        val permutation = CompletedLineUtils.sortCompletedToBottomIndexed(
            CompletedLineUtils.toTabIndentedTexts(state.lines), nowMs, zoneId,
        )
        val sorted = permutation.map { currentTexts[it] }
        if (sorted == currentTexts) return false
        // permuteLines moves the line objects (moving content between them made a tap on one
        // checkbox toggle another, B2) and keeps the selection on its lines. Depth travels with
        // the line, so permute the pre-sort structural depths the same way.
        val oldDepths = state.tabDepthsFromStructure()
        executeOperation(OperationType.SORT_COMPLETED) {
            state.permuteLines(permutation)
            state.reassignParentsFromDepths(permutation.map { oldDepths[it] }, "sort-completed")
            state.notifyChange()
        }
        return true
    }

    /**
     * Copies selected text to clipboard without modifying state.
     */
    fun copySelection(clipboard: ClipboardManager) {
        val clipText = getSelectedTextWithPrefix(normalizeIndentToRoot = true)
        if (clipText.isNotEmpty()) {
            clipboard.setText(AnnotatedString(clipText))
        }
    }

    /**
     * Returns the selected text, prepending the first line's prefix when the selection
     * starts at the beginning of content (right after the prefix). This ensures
     * cut/copy of full line content preserves structure (checkboxes, bullets, indentation),
     * while partial selections within content are returned as-is.
     *
     * [normalizeIndentToRoot]: strip the block's common indentation so its shallowest
     * line sits at level 0. External-clipboard callers (copy/cut) pass true so a paste
     * into another app lands at the target's indentation, not the note's absolute depth.
     * Internal move callers keep it false — they hand the text straight to paste, which
     * re-anchors relative to the destination, so normalization there would be a no-op.
     */
    private fun getSelectedTextWithPrefix(normalizeIndentToRoot: Boolean = false): String {
        val text = state.getSelectedText()
        if (text.isEmpty()) return text

        val fullText = state.text
        val (selStart, selEnd) = SelectionCoordinates.getEffectiveSelectionRange(fullText, state.selection)
        val (startLine, startLocal) = state.getLineAndLocalOffset(selStart)
        val (endLine, endLocal) = state.getLineAndLocalOffset(selEnd)

        // Single-line selection: prepend prefix only when selection starts exactly at
        // the content boundary (full content from the start is selected). Partial
        // in-line selections are returned as-is — no depth tabs for an inline copy.
        if (startLine == endLine) {
            val firstLine = state.lines.getOrNull(startLine)
            if (firstLine != null) {
                val prefix = firstLine.prefix
                if (prefix.isNotEmpty() && startLocal == prefix.length) return prefix + text
            }
            return text
        }

        // Multi-line selection: re-add each line's structural-depth tabs (depth left `LineState.text`) so the
// clipboard carries hierarchy for external
        // paste and internal re-paste. A line whose start is inside the selection gets
        // its depth tabs; a partially-selected first line does not. When normalizing,
        // subtract the block's shallowest depth (minDepth) from every line — minDepth
        // spans all selected content lines (a partially-selected first line counts
        // toward it even though it emits no tabs). The trailing boundary line
        // (endLocal == 0) is not content: [lastContentLine] excludes it from both the
        // min scan and the emit loop, and a bare terminator is appended afterward.
        val depths = state.tabDepthsFromStructure()
        val lastContentLine = if (endLocal == 0 && endLine > startLine) endLine - 1 else endLine
        val minDepth =
            if (normalizeIndentToRoot) (startLine..lastContentLine).minOf { depths.getOrElse(it) { 0 } } else 0
        val parts = StringBuilder()
        for (i in startLine..lastContentLine) {
            val line = state.lines.getOrNull(i) ?: continue
            val from = if (i == startLine) startLocal else 0
            val to = if (i == endLine) endLocal else line.text.length
            val tabs = if (from == 0) "\t".repeat((depths.getOrElse(i) { 0 } - minDepth).coerceAtLeast(0)) else ""
            if (i > startLine) parts.append('\n')
            parts.append(tabs).append(line.text.substring(from.coerceIn(0, line.text.length), to.coerceIn(0, line.text.length)))
        }
        // Trailing boundary: the selection ends at the very start of [endLine], so that
        // line is only a boundary, not content. Emit a bare terminator so the clip ends
        // in a clean "\n" rather than a stray whitespace line paste treats as content.
        if (endLocal == 0 && endLine > startLine) parts.append('\n')
        return parts.toString()
    }

    /**
     * Clears selection and positions cursor at selection start.
     */
    fun clearSelection() {
        val selectionStart = state.selection.min
        state.clearSelection()
        setCursorFromGlobalOffset(selectionStart)
    }

    /**
     * "Select children": grow the current selection to be subtree-complete — pull
     * every selected line's descendants into the selection. One-shot, grow-down
     * only (`min(selected) .. max{ getLogicalBlock(i).last }`); re-invoking when
     * already complete is a no-op. Hidden (completed) descendants are included —
     * `getLogicalBlock` walks the full line list, matching move-line's block.
     */
    fun selectChildren() {
        val range = state.getSelectedLineRange()
        val newLast = subtreeCompleteLast(range)
        if (newLast > range.last) state.selectLineRange(range.first..newLast)
    }

    /** Whether [selectChildren] would grow the selection — the menu-item enablement. */
    fun canSelectChildren(): Boolean {
        val range = state.getSelectedLineRange()
        return subtreeCompleteLast(range) > range.last
    }

    /** Last index of the subtree-complete range covering [range] (its descendants). */
    private fun subtreeCompleteLast(range: IntRange): Int {
        var last = range.last
        for (i in range.first..range.last) last = maxOf(last, state.getLogicalBlock(i).last)
        return last
    }

    // =========================================================================
    // Text Input Operations
    // =========================================================================

    /**
     * Insert text at the current cursor position.
     * If there's a selection, replaces it.
     */
    fun insertText(lineIndex: Int, text: String) {
        // Handle newline specially
        if (text.contains('\n')) {
            val parts = text.split('\n')
            parts.forEachIndexed { index, part ->
                if (index > 0) {
                    splitLineAt(lineIndex + index - 1)
                }
                if (part.isNotEmpty()) {
                    insertTextAtCursor(lineIndex + index, part)
                }
            }
            return
        }

        // If there's a selection, replace it
        if (state.hasSelection) {
            state.replaceSelectionInternal(text)
            return
        }

        // Normal insert at cursor
        insertTextAtCursor(lineIndex, text)
    }

    private fun insertTextAtCursor(lineIndex: Int, text: String) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        val cursorInLine = line.cursorPosition
        val newText = line.text.substring(0, cursorInLine) + text + line.text.substring(cursorInLine)
        val newCursor = cursorInLine + text.length

        line.updateFull(newText, newCursor)
        state.requestFocusUpdate()
        state.notifyChange()
    }

    /**
     * Delete backward (backspace) from the current cursor position on the
     * line identified by [lineId]. No-op if the line is gone.
     */
    fun deleteBackward(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        deleteBackwardAt(lineIndex)
    }

    private fun deleteBackwardAt(lineIndex: Int) {
        // If there's a selection, delete it
        if (state.hasSelection) {
            deleteSelectedContent()
            undoManager.markContentChanged()
            return
        }

        val line = state.lines.getOrNull(lineIndex) ?: return
        val cursor = line.cursorPosition

        // At start of line content (at or before prefix end)
        if (cursor <= line.prefix.length) {
            val target = findVisibleNeighbor(lineIndex - 1, -1) ?: return
            val previousLine = state.lines.getOrNull(target) ?: return
            val currentHasContent = line.content.isNotEmpty()
            val previousHasContent = previousLine.content.isNotEmpty()

            when {
                // Previous has content: merge current's content onto previous
                previousHasContent -> {
                    recordRemoval(line.branchIds, DeletionSource.BACKSPACE_MERGE)
                    mergeToPreviousLine(lineIndex, target)
                }
                // Previous empty, current has content: delete the empty previous line
                currentHasContent -> {
                    recordRemoval(previousLine.branchIds, DeletionSource.BACKSPACE_MERGE)
                    deleteLineAndMergeIds(
                        survivor = line, other = previousLine,
                        removeIndex = target, focusIndex = target
                    )
                }
                // Neither has content: keep previous, delete current
                else -> {
                    recordRemoval(line.branchIds, DeletionSource.BACKSPACE_MERGE)
                    deleteLineAndMergeIds(
                        survivor = previousLine, other = line,
                        removeIndex = lineIndex, focusIndex = target
                    )
                }
            }
            return
        }

        // Normal delete within content
        val newText = line.text.substring(0, cursor - 1) + line.text.substring(cursor)
        line.updateFull(newText, cursor - 1)
        state.requestFocusUpdate()
        state.notifyChange()
        undoManager.markContentChanged()
    }

    /**
     * Delete forward from the current cursor position on the line
     * identified by [lineId]. No-op if the line is gone.
     */
    fun deleteForward(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        deleteForwardAt(lineIndex)
    }

    private fun deleteForwardAt(lineIndex: Int) {
        if (state.hasSelection) {
            deleteSelectedContent()
            undoManager.markContentChanged()
            return
        }

        val line = state.lines.getOrNull(lineIndex) ?: return
        val cursor = line.cursorPosition

        // At end of line - merge with next visible line (creates its own undo boundary)
        if (cursor >= line.text.length) {
            val target = findVisibleNeighbor(lineIndex + 1, 1) ?: return
            val nextLine = state.lines.getOrNull(target) ?: return

            val currentHasContent = line.content.isNotEmpty()
            val nextHasContent = nextLine.content.isNotEmpty()

            when {
                currentHasContent -> {
                    recordRemoval(nextLine.branchIds, DeletionSource.DELETE_MERGE)
                    mergeNextLine(lineIndex, target)
                }
                nextHasContent -> {
                    recordRemoval(line.branchIds, DeletionSource.DELETE_MERGE)
                    deleteLineAndMergeIds(
                        survivor = nextLine, other = line,
                        removeIndex = lineIndex, focusIndex = lineIndex
                    )
                }
                else -> {
                    recordRemoval(nextLine.branchIds, DeletionSource.DELETE_MERGE)
                    deleteLineAndMergeIds(
                        survivor = line, other = nextLine,
                        removeIndex = target, focusIndex = lineIndex
                    )
                }
            }
            return
        }

        // Normal delete
        val newText = line.text.substring(0, cursor) + line.text.substring(cursor + 1)
        line.updateFull(newText, cursor)
        state.requestFocusUpdate()
        state.notifyChange()
        undoManager.markContentChanged()
    }

    // =========================================================================
    // Line Operations
    // =========================================================================

    /**
     * Gets the prefix for a new line based on the current line's prefix.
     * When [preserveChecked] is false (splitting at end of line), a new line after
     * a checked or cancelled task starts as an actionable unchecked task — never
     * born checked/cancelled. When true (splitting mid-line), keeps the state.
     */
    private fun getNewLinePrefix(currentPrefix: String, preserveChecked: Boolean): String {
        return if (preserveChecked) currentPrefix else LinePrefixes.demoteToUnchecked(currentPrefix)
    }

    /**
     * Combines branchIds and content-length metadata from two lines being merged.
     * Preserves text order (lineA first, lineB second) so that splitBranchIds can
     * later distribute branchIds back to the correct halves.
     *
     * @param lineA the line whose content appears first in the merged text
     * @param lineB the line whose content appears second in the merged text
     */
    private fun mergeBranchIds(lineA: LineState, lineB: LineState): MergedBranchIds {
        val combined = (lineA.branchIds + lineB.branchIds).distinct()
        // A freshly-allocated (not-yet-saved) id is a "needs a fresh doc" marker.
        // If the merge brings in a saved id (one that owns a Firestore doc)
        // alongside unsaved ones, the saved id wins and the unsaved ones are
        // dropped — the merged line keeps the existing doc as its head instead of
        // orphaning it.
        val hasSaved = combined.any { state.savedBranchIds.contains(it) }
        val allIds = if (hasSaved) combined.filter { state.savedBranchIds.contains(it) } else combined
        val contentLengths = buildMergedContentLengths(lineA) + buildMergedContentLengths(lineB)
        // Keep the length list aligned with the filtered id list.
        val alignedLengths = if (hasSaved && contentLengths.size == combined.size) {
            combined.mapIndexedNotNull { idx, id ->
                if (state.savedBranchIds.contains(id)) contentLengths[idx] else null
            }
        } else contentLengths
        return MergedBranchIds(allIds, alignedLengths)
    }

    /**
     * Extracts per-noteId content lengths from a line.
     * If the line already has content-length metadata (from a prior merge), uses that.
     * Otherwise creates a single entry spanning the full content.
     */
    private fun buildMergedContentLengths(line: LineState): List<Int> {
        if (line.branchIdContentLengths.isNotEmpty() && line.branchIdContentLengths.size == line.branchIds.size) {
            return line.branchIdContentLengths
        }
        // Single noteId (or no metadata) — entire content belongs to this line's branchIds
        return if (line.branchIds.isNotEmpty()) listOf(line.content.length) else emptyList()
    }

    private data class MergedBranchIds(val branchIds: List<String>, val contentLengths: List<Int>)

    /**
     * Creates a new line with prefix continuation and adds it after the specified line.
     * @param lineIndex Index of the current line
     * @param newLineContent Content for the new line (without prefix)
     * @param currentPrefix Prefix from the current line
     */
    private fun createNewLineWithPrefix(
        lineIndex: Int,
        newLineContent: String,
        currentPrefix: String,
        branchIds: List<String> = emptyList(),
        preserveChecked: Boolean,
        preDepths: List<Int>,
        inheritedPrefix: String? = null,
        inheritedDepth: Int? = null,
    ) {
        // [preDepths] is required and MUST be captured by the caller before any
        // branchId reassignment -- split arbitration can move the original id onto
        // the after-half, transiently dangling a child's pointer, so a later
        // structural read would miscompute its depth.
        val depths = preDepths
        val srcDepth = depths.getOrElse(lineIndex) { 0 }

        // When the source line has a first child, the caller passes that child's
        // prefix and depth: the new line inherits them so Enter on a parent starts
        // a new sibling of its children rather than a sibling of the parent. With no
        // child, the new line continues at the source line's own prefix and depth.
        val basePrefix = inheritedPrefix ?: currentPrefix
        val insertDepth = inheritedDepth ?: srcDepth

        val newLinePrefix = getNewLinePrefix(basePrefix, preserveChecked)
        val newLineText = newLinePrefix + newLineContent
        val newLineCursor = newLinePrefix.length

        state.lines.add(lineIndex + 1, LineState(newLineText, newLineCursor, branchIds))
        state.reassignParentsFromDepths(
            depths.subList(0, lineIndex + 1) + insertDepth + depths.subList(lineIndex + 1, depths.size),
            "split",
        )
        state.focusedLineIndex = lineIndex + 1
        state.requestFocusUpdate()
        state.notifyChange()
    }

    /**
     * Split line at cursor (Enter key).
     * Continues the prefix (indentation + bullet/checkbox) on the new line.
     * Checked checkboxes become unchecked on the new line.
     *
     * Undo behavior: Enter + any subsequent typing on the new line are grouped
     * as one undo step. Typing before Enter is a separate undo step.
     */
    fun splitLine(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        splitLineAt(lineIndex)
    }

    /**
     * Inserts an empty line before `lines[index]` (`index == lines.size` appends) at
     * tab-convention [depth], and focuses it. Backs the "+" buttons, which reach gaps the user
     * can't put a cursor next to: a pure-view line hides its own row, so nothing is clickable
     * beside it.
     *
     * `index == 0` keeps the root branch (the noteId) on top so references to the note still
     * resolve: line 0 is emptied in place and its old text moves to a new branch as line 1.
     *
     * Cross-platform mirror: web `EditorController.insertEmptyLine`.
     */
    fun insertEmptyLine(index: Int, depth: Int) {
        if (index < 0 || index > state.lines.size) return
        undoManager.prepareForStructuralChange(state)
        state.clearSelection()
        val depths = state.tabDepthsFromStructure()
        val root = if (index == 0) state.lines.firstOrNull() else null
        if (root != null) {
            state.lines.add(1, LineState(root.text, 0, listOf(BranchId.allocate())))
            root.updateFull("", 0)
            state.reassignParentsFromDepths(listOf(0, 0) + depths.drop(1), "insert")
        } else {
            state.lines.add(index, LineState("", 0, listOf(BranchId.allocate())))
            state.reassignParentsFromDepths(depths.take(index) + depth + depths.drop(index), "insert")
        }
        state.focusedLineIndex = index
        state.requestFocusUpdate()
        state.notifyChange()
        undoManager.continueAfterStructuralChange(state.focusedLineId)
    }

    private fun splitLineAt(lineIndex: Int) {
        // Prepare for structural change - commits prior typing, captures pre-split state
        undoManager.prepareForStructuralChange(state)
        state.clearSelection()
        val line = state.lines.getOrNull(lineIndex) ?: return
        val cursor = line.cursorPosition
        val prefix = line.prefix

        if (cursor < prefix.length) {
            // Cursor inside prefix: text-level split with no prefix continuation.
            val beforeText = line.text.substring(0, cursor)
            val afterText = line.text.substring(cursor)
            // Capture depths BEFORE splitBranchIds: arbitration can move the
            // original id to the after-half, transiently dangling a child's
            // pointer so a post-split structural read would miscompute its depth.
            val depths = state.tabDepthsFromStructure()
            val srcDepth = depths.getOrElse(lineIndex) { 0 }
            val (currentBranchIds, newBranchIds) = org.alkaline.taskbrain.data.splitBranchIds(
                line.branchIds, 0, afterText.length, false, afterText.isNotEmpty(),
                line.branchIdContentLengths,
            )
            line.updateFull(beforeText, beforeText.length)
            line.branchIds = currentBranchIds
            state.lines.add(lineIndex + 1, LineState(afterText, 0, newBranchIds))
            state.reassignParentsFromDepths(
                depths.subList(0, lineIndex + 1) + srcDepth + depths.subList(lineIndex + 1, depths.size),
                "split",
            )
            state.focusedLineIndex = lineIndex + 1
            state.requestFocusUpdate()
            state.notifyChange()
        } else {
            val beforeContent = line.text.substring(prefix.length, cursor)
            val afterContent = line.text.substring(cursor)
            // Whichever side of the split is empty gets unchecked.
            // Mid-line split: both stay checked.
            // Cursor at end: new line is empty → uncheck new line.
            // Cursor at start of content: current line is empty → uncheck current, keep new checked.
            splitLineByContent(lineIndex, line, beforeContent, afterContent, preserveCheckedAfter = afterContent.isNotEmpty())
            if (beforeContent.isEmpty() &&
                (prefix.contains(LinePrefixes.CHECKBOX_CHECKED) || prefix.contains(LinePrefixes.CHECKBOX_CANCELLED))
            ) {
                val uncheckedText = LinePrefixes.demoteToUnchecked(line.text)
                line.updateFull(uncheckedText, uncheckedText.length)
            }
        }

        // Continue pending state on new line (groups Enter + subsequent typing)
        undoManager.continueAfterStructuralChange(state.focusedLineId)
    }

    /**
     * Splits a line at a content boundary: writes [beforeContent] to the existing line
     * (preserving prefix), inserts a new line below with [afterContent] and a continued
     * prefix (per [preserveCheckedAfter]), and distributes branchIds across the split.
     * splitBranchIds allocates a real branch ID for any half without an inherited ID,
     * including empty halves created by Enter at an edge.
     *
     * Caller must wrap with prepareForStructuralChange / continueAfterStructuralChange
     * + clearSelection.
     */
    private fun splitLineByContent(
        lineIndex: Int,
        line: LineState,
        beforeContent: String,
        afterContent: String,
        preserveCheckedAfter: Boolean,
    ) {
        // Capture depths BEFORE splitBranchIds -- arbitration can move the original
        // id to the after-half, transiently dangling a child's pointer so a
        // post-split structural read would miscompute the child's depth.
        val preDepths = state.tabDepthsFromStructure()
        // Detect a first child BEFORE arbitration too: the immediately-following
        // line whose structural parent is this line's head. When present, the new
        // line will inherit its prefix + depth. (parentBranchId still points at the
        // pre-split head here; after arbitration it may name the after-half.)
        //
        // EXCEPT beginning-of-line Enter (empty before-half): that always duplicates
        // THIS line's own prefix + depth — pushing the content down a blank sibling —
        // and must NOT adopt the first child's, unlike an end-of-line or mid-line split.
        val srcHead = line.branchIds.firstOrNull()
        val firstChild = if (beforeContent.isNotEmpty()) {
            state.lines.getOrNull(lineIndex + 1)
                ?.takeIf { srcHead != null && it.parentBranchId == srcHead }
        } else null
        val inheritedPrefix = firstChild?.prefix
        val inheritedDepth = firstChild?.let { preDepths.getOrElse(lineIndex + 1) { 0 } }
        val (currentBranchIds, newBranchIds) = org.alkaline.taskbrain.data.splitBranchIds(
            line.branchIds,
            beforeContent.length, afterContent.length,
            beforeContent.isNotEmpty(), afterContent.isNotEmpty(),
            line.branchIdContentLengths,
        )
        line.updateContent(beforeContent, beforeContent.length)
        line.branchIds = currentBranchIds
        createNewLineWithPrefix(
            lineIndex, afterContent, line.prefix, newBranchIds, preserveCheckedAfter, preDepths,
            inheritedPrefix, inheritedDepth,
        )
    }

    /**
     * Deletes a line and transfers its branchIds to the surviving line.
     * Used by deleteBackward when one or both lines have no content.
     */
    private fun deleteLineAndMergeIds(
        survivor: LineState, other: LineState,
        removeIndex: Int, focusIndex: Int
    ) {
        undoManager.captureStateBeforeChange(state)
        state.clearSelection()
        // capture depths before the removal; the survivor keeps its own
        // depth and any child of the removed line reattaches positionally to the
        // nearest surviving shallower line (decision: merge-with-children promotes).
        val depths = state.tabDepthsFromStructure()
        val merged = mergeBranchIds(survivor, other)
        survivor.branchIds = merged.branchIds
        survivor.branchIdContentLengths = merged.contentLengths
        state.lines.removeAt(removeIndex)
        state.reassignParentsFromDepths(depths.filterIndexed { i, _ -> i != removeIndex }, "merge")
        state.focusedLineIndex = focusIndex
        state.requestFocusUpdate()
        state.notifyChange()
        undoManager.beginEditingLine(state, state.focusedLineId)
    }

    /**
     * Merge current line with previous line.
     * Creates an undo boundary before the merge.
     */
    fun mergeToPreviousLine(lineIndex: Int, targetIndex: Int = lineIndex - 1) {
        if (targetIndex < 0) return

        // Always capture state before merge - line merge is always undoable
        undoManager.captureStateBeforeChange(state)

        state.clearSelection()
        val currentLine = state.lines.getOrNull(lineIndex) ?: return
        val previousLine = state.lines.getOrNull(targetIndex) ?: return

        val depths = state.tabDepthsFromStructure()
        val merged = mergeBranchIds(previousLine, currentLine)

        val previousLength = previousLine.text.length
        previousLine.updateFull(previousLine.text + currentLine.content, previousLength)
        previousLine.branchIds = merged.branchIds
        previousLine.branchIdContentLengths = merged.contentLengths
        state.lines.removeAt(lineIndex)
        state.reassignParentsFromDepths(depths.filterIndexed { i, _ -> i != lineIndex }, "merge")
        state.focusedLineIndex = targetIndex
        state.requestFocusUpdate()
        state.notifyChange()

        // Begin editing the merged line
        undoManager.beginEditingLine(state, state.focusedLineId)
    }

    /**
     * Merge next line into current line.
     * Creates an undo boundary before the merge.
     */
    fun mergeNextLine(lineIndex: Int, targetIndex: Int = lineIndex + 1) {
        if (targetIndex >= state.lines.size) return

        // Always capture state before merge - line merge is always undoable
        undoManager.captureStateBeforeChange(state)

        state.clearSelection()
        val currentLine = state.lines.getOrNull(lineIndex) ?: return
        val nextLine = state.lines.getOrNull(targetIndex) ?: return

        val depths = state.tabDepthsFromStructure()
        val merged = mergeBranchIds(currentLine, nextLine)

        val currentLength = currentLine.text.length
        currentLine.updateFull(currentLine.text + nextLine.content, currentLength)
        currentLine.branchIds = merged.branchIds
        currentLine.branchIdContentLengths = merged.contentLengths
        state.lines.removeAt(targetIndex)
        state.reassignParentsFromDepths(depths.filterIndexed { i, _ -> i != targetIndex }, "merge")
        state.requestFocusUpdate()
        state.notifyChange()

        // Begin editing the merged line
        undoManager.beginEditingLine(state, state.focusedLineId)
    }

    // =========================================================================
    // Cursor Operations
    // =========================================================================

    /**
     * Set cursor position within a line.
     * Properly handles undo state when focus changes.
     */
    fun setCursor(lineId: String, position: Int) {
        val lineIndex = indexOf(lineId) ?: return
        setCursorAt(lineIndex, position)
    }

    /** IME/internal entry point: set cursor by resolved line index. */
    internal fun setCursorAt(lineIndex: Int, position: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        // Handle undo state when changing lines
        if (lineIndex != state.focusedLineIndex) {
            undoManager.commitPendingUndoState(state)
            state.focusedLineIndex = lineIndex
            undoManager.beginEditingLine(state, state.focusedLineId)
        } else {
            state.focusedLineIndex = lineIndex
        }
        line.updateFull(line.text, position.coerceIn(0, line.text.length))
        state.clearSelection()
        state.requestFocusUpdate()
    }

    /**
     * Set cursor position within a line's content (excluding prefix).
     * Use this when the position comes from content-space (e.g., tap on rendered text).
     */
    internal fun setContentCursorAt(lineIndex: Int, contentPosition: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        val fullPosition = line.prefix.length + contentPosition
        setCursorAt(lineIndex, fullPosition)
    }

    /**
     * True if a tap at [contentPosition] within line [lineIndex] would land inside
     * the active selection.
     */
    fun isContentOffsetInSelection(lineIndex: Int, contentPosition: Int): Boolean {
        if (!state.hasSelection) return false
        val line = state.lines.getOrNull(lineIndex) ?: return false
        val globalOffset = state.getLineStartOffset(lineIndex) + line.prefix.length + contentPosition
        return globalOffset in state.selection.min..state.selection.max
    }

    /**
     * Set cursor from global character offset.
     * Properly handles undo state when focus changes.
     */
    fun setCursorFromGlobalOffset(globalOffset: Int) {
        state.clearSelection()
        val (lineIndex, localOffset) = state.getLineAndLocalOffset(globalOffset)
        // Handle undo state when changing lines
        if (lineIndex != state.focusedLineIndex) {
            undoManager.commitPendingUndoState(state)
            state.focusedLineIndex = lineIndex
            undoManager.beginEditingLine(state, state.focusedLineId)
        } else {
            state.focusedLineIndex = lineIndex
        }
        val line = state.lines.getOrNull(lineIndex) ?: return
        line.updateFull(line.text, localOffset)
        state.requestFocusUpdate()
    }

    // =========================================================================
    // Content Update (for composing text / IME sync)
    // =========================================================================

    /**
     * Update line content directly (used by IME for composing text).
     *
     * IMPORTANT: This is a direct content update from IME. Any selection should be
     * cleared first by the caller if needed. We don't try to be clever about
     * selection replacement here - that led to bugs.
     */
    fun updateLineContent(lineId: String, newContent: String, contentCursor: Int) {
        val lineIndex = indexOf(lineId) ?: return
        updateLineContentAt(lineIndex, newContent, contentCursor)
    }

    // =========================================================================
    // IME auto-inserted trailing space (autocomplete/autocorrect junk space)
    //
    // GBoard delivers an autocompleted word as a single multi-char `commitText` ending in a space ("The ",
    // "screen "), whereas a user-typed space is a bare `commitText(" ")`. A pending flag is trimmed when the
    // user commits or leaves the line — Enter, any save, OR clicking away (blur) — and is cleared by any
    // further edit on the line. Scrolling keeps the focused line's focus, so it does NOT trim (only a real
    // focus change does). =========================================================================

    /** Flag [lineId] as carrying an IME-inserted trailing space — but only if its
     *  content actually ends in one (mid-line autocompletes don't leave a trailing
     *  space and must not be flagged). */
    fun markAutoTrailingSpace(lineId: String) {
        val line = state.lines.getOrNull(indexOfTempId(lineId) ?: return) ?: return
        if (line.content.endsWith(" ")) line.autoInsertedTrailingSpace = true
    }

    /** Clear any pending auto-trailing-space flag on [lineId] (a real user edit
     *  invalidates it). */
    fun clearAutoTrailingSpace(lineId: String) {
        val line = state.lines.getOrNull(indexOfTempId(lineId) ?: return) ?: return
        line.autoInsertedTrailingSpace = false
    }

    /** If [lineId] has a pending auto-trailing-space and still ends in a space,
     *  drop that one trailing space (pulling the cursor back with it). Called just
     *  before an Enter split so the junk space doesn't ride onto the split line. */
    fun consumeAutoTrailingSpaceBeforeNewline(lineId: String) {
        trimAutoTrailingSpaceAt(indexOfTempId(lineId) ?: return)
    }

    /** Trim [index]'s pending auto-trailing-space if set and it still ends in a space.
     *  Shared by the whole-note ([finalizeAutoTrailingSpaces]) and single-line
     *  ([finalizeAutoTrailingSpaceForLine], the blur/click-away commit) trims. Returns
     *  true if the line changed. Never splits/merges (no newline), so caller indices
     *  stay stable. */
    private fun trimAutoTrailingSpaceAt(index: Int): Boolean {
        val line = state.lines.getOrNull(index) ?: return false
        if (!line.autoInsertedTrailingSpace) return false
        line.autoInsertedTrailingSpace = false
        if (!line.content.endsWith(" ")) return false
        val trimmed = line.content.dropLast(1)
        updateLineContentAt(index, trimmed, minOf(line.contentCursorPosition, trimmed.length))
        return true
    }

    /** Trim [lineId]'s pending auto-trailing-space — the blur/click-away commit point,
     *  called from the shared line row when a line loses focus. No-op when the line has
     *  no pending flag (the common case), so a plain focus change costs nothing. */
    fun finalizeAutoTrailingSpaceForLine(lineId: String): Boolean {
        val index = indexOfTempId(lineId) ?: return false
        return trimAutoTrailingSpaceAt(index)
    }

    /** Trim every line whose pending auto-trailing-space flag is still set and that
     *  still ends in a space. Called from [prepareForSave] before the note's lines are
     *  gathered, so any save (not just the button) commits a pending space. Returns
     *  true if any line changed. */
    fun finalizeAutoTrailingSpaces(): Boolean {
        var changed = false
        for (index in state.lines.indices) {
            if (trimAutoTrailingSpaceAt(index)) changed = true
        }
        return changed
    }

    private fun updateLineContentAt(lineIndex: Int, newContent: String, contentCursor: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return

        if (newContent.contains('\n')) {
            splitLineOnNewline(lineIndex, line, newContent)
            return
        }

        if (line.content == newContent) {
            // No-op IME sync (e.g. finishComposingText echoing same text): update cursor
            // only — skip selection clear (would wipe gutter selections), prefix conversion,
            // and markContentChanged (would clobber redo after undo).
            line.updateContent(newContent, contentCursor)
            state.notifyChange()
            return
        }

        state.clearSelection()
        applyContent(line, newContent, contentCursor)
        stampBranchIdIfNeeded(lineIndex, line)
        state.notifyChange()
        undoManager.markContentChanged()
    }

    private fun splitLineOnNewline(lineIndex: Int, line: LineState, newContent: String) {
        // prepareForStructuralChange commits prior typing and captures pre-split state.
        undoManager.prepareForStructuralChange(state)
        state.clearSelection()

        val newlineIndex = newContent.indexOf('\n')
        val beforeNewline = newContent.substring(0, newlineIndex)
        val afterNewline = newContent.substring(newlineIndex + 1)
        splitLineByContent(lineIndex, line, beforeNewline, afterNewline, preserveCheckedAfter = afterNewline.isNotEmpty())

        // Continue pending state on new line so Enter + subsequent typing group as one undo.
        undoManager.continueAfterStructuralChange(state.focusedLineId)
    }

    private fun applyContent(line: LineState, newContent: String, contentCursor: Int) {
        val converted = convertSourcePrefix(newContent, line.prefix)
        if (converted != null) {
            // updateFull avoids double-counting the prefix: convertSourcePrefix returns
            // text starting with a display prefix, which updateContent would treat as
            // additional content on top of the existing prefix.
            val newText = line.prefix + converted.text
            val newCursor = line.prefix.length + converted.cursor
            line.updateFull(newText, newCursor)
        } else {
            line.updateContent(newContent, contentCursor)
        }
    }

    // Without this, a save fired before Enter (e.g. Activity ON_STOP from rotation) would
    // carry a bare null id — the upstream-bug shape the recovery path warns about. Line 0
    // is excluded: its id is enforced from parentId in toNoteLines, and an empty list
    // there means "fresh root doc to be allocated" for brand-new notes.
    private fun stampBranchIdIfNeeded(lineIndex: Int, line: LineState) {
        if (lineIndex > 0 && line.branchIds.isEmpty() && line.content.isNotEmpty()) {
            line.branchIds = listOf(BranchId.allocate())
        }
    }

    private data class ConvertedPrefix(val text: String, val cursor: Int)

    /**
     * Converts source prefixes typed by the user into display prefixes.
     * "* " → "• ", "[] " → "☐ ", "[x] " → "☑ "
     * All require a trailing space to trigger conversion.
     * Only converts when the line's existing prefix has no bullet/checkbox (just tabs or empty).
     * Returns the converted content with absolute content cursor, or null if no conversion.
     */
    private fun convertSourcePrefix(content: String, existingPrefix: String): ConvertedPrefix? {
        // Only convert if the existing prefix is tabs-only (no bullet/checkbox already present)
        if (existingPrefix.any { it != '\t' }) return null

        for ((source, glyph) in LinePrefixes.SOURCE_PREFIX_TO_GLYPH) {
            if (content.startsWith(source)) {
                val rest = content.substring(source.length)
                return ConvertedPrefix(glyph + rest, glyph.length + rest.length)
            }
        }
        return null
    }

    // =========================================================================
    // Focus Management
    // =========================================================================

    /**
     * The system reports that [lineIndex] just gained focus. Update our
     * model (focused line + undo boundary) but do NOT re-grab focus: the
     * line already has it. The previous version called
     * [EditorState.requestFocusUpdate] here, which bumps focusVersion,
     * which fires the focus-grabbing LaunchedEffect, which calls
     * requestFocus(), which fires this callback again — a 100Hz IME-show
     * pump that drove the activity to ON_STOP. Use [focusLine] (below)
     * when *intentionally* moving focus to a different line.
     */
    fun markLineFocused(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        markLineFocusedAt(lineIndex)
    }

    private fun markLineFocusedAt(lineIndex: Int) {
        if (lineIndex !in state.lines.indices) return
        if (lineIndex != state.focusedLineIndex) {
            undoManager.commitPendingUndoState(state)
            state.focusedLineIndex = lineIndex
            undoManager.beginEditingLine(state, state.focusedLineId)
        }
    }

    /**
     * Programmatically move focus to the line identified by [lineId]. Bumps
     * focusVersion so the editor's focus LaunchedEffect picks up the change
     * and calls requestFocus() on the line's FocusRequester.
     */
    fun focusLine(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        markLineFocusedAt(lineIndex)
        state.requestFocusUpdate()
    }

    // =========================================================================
    // Selection Operations
    // =========================================================================

    /**
     * Check if there's an active selection.
     */
    fun hasSelection(): Boolean = state.hasSelection

    /**
     * Set selection range using global character offsets.
     * If start == end, this clears selection and sets cursor.
     */
    fun setSelection(start: Int, end: Int) {
        if (start == end) {
            setCursorFromGlobalOffset(start)
        } else {
            state.setSelection(start, end)
        }
    }

    /**
     * Set selection within a line using local content positions.
     * Converts local positions to global offsets and sets selection.
     *
     * IME/internal entry point (resolved line index). The only caller is the
     * IME's selection sync, which is tempId-based by design, so this stays
     * index-addressed rather than gaining a public id overload.
     *
     * @param lineIndex The line containing the selection
     * @param contentStart Start position within content (0 = first char after prefix)
     * @param contentEnd End position within content
     */
    internal fun setSelectionInLineAt(lineIndex: Int, contentStart: Int, contentEnd: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        val lineStart = state.getLineStartOffset(lineIndex)
        val prefixLength = line.prefix.length
        val contentLength = line.content.length

        val globalStart = lineStart + prefixLength + contentStart.coerceIn(0, contentLength)
        val globalEnd = lineStart + prefixLength + contentEnd.coerceIn(0, contentLength)

        if (globalStart == globalEnd) {
            setCursorFromGlobalOffset(globalStart)
        } else {
            state.setSelection(globalStart, globalEnd)
        }
    }

    /**
     * Handles space key when there's a selection.
     * Single space indents, double-space (within 250ms) unindents.
     * Creates an undo point so the indent/unindent can be undone.
     *
     * @return true if the space was handled (there was a selection), false otherwise
     */
    fun handleSpaceWithSelection(): Boolean {
        if (!state.hasSelection) return false
        // Use indent command type for grouping - consecutive space presses are grouped
        undoManager.recordCommand(state, CommandType.INDENT)
        return state.handleSpaceWithSelectionInternal()
    }

    /**
     * Replace the current selection with text (no undo handling).
     * If there's no selection, this is a no-op.
     * INTERNAL: Use paste() for proper undo handling.
     */
    internal fun replaceSelectionNoUndo(text: String) {
        if (state.hasSelection) {
            state.replaceSelectionInternal(text)
        }
    }

    /**
     * Replace the current selection with [text] as a single undoable
     * operation. Used by the IME's commitText path when a selection is
     * active (e.g. GBoard's suggestion-tap fires
     * setSelection(typoStart, typoEnd) → commitText(suggestion)). The
     * user perceives the swap as one action, so undo must restore the
     * pre-replacement state in one step.
     */
    fun replaceSelectionWithUndo(text: String) {
        if (!state.hasSelection) return
        undoManager.captureStateBeforeChange(state)
        state.replaceSelectionInternal(text)
        undoManager.beginEditingLine(state, state.focusedLineId)
    }

    /**
     * Delete the current selection (no undo handling).
     * INTERNAL: Use deleteSelectionWithUndo() for proper undo handling.
     */
    internal fun deleteSelectionNoUndo() {
        if (state.hasSelection) {
            state.deleteSelectionInternal()
        }
    }

    // =========================================================================
    // Line Prefix Operations
    // =========================================================================

    /**
     * Toggle checkbox state on a specific line (checked ↔ unchecked).
     * Does not add or remove the checkbox, only toggles existing ones.
     * Creates an undo point so the toggle can be undone.
     * Uses same undo pattern as command bar checkbox for consistency.
     */
    /**
     * Updates recentlyCheckedIndices after a checkbox toggle.
     * If the line was unchecked and is now checked, adds it; otherwise removes it.
     */
    private fun trackRecentlyChecked(lineIndex: Int, wasUnchecked: Boolean) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        val isNowChecked = line.prefix.contains(LinePrefixes.CHECKBOX_CHECKED)
        if (wasUnchecked && isNowChecked) {
            recentlyCheckedLineIds.add(line.effectiveId)
        } else {
            recentlyCheckedLineIds.remove(line.effectiveId)
        }
    }

    fun toggleCheckboxOnLine(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        val line = state.lines.getOrNull(lineIndex) ?: return
        val wasUnchecked = line.prefix.contains(LinePrefixes.CHECKBOX_UNCHECKED)
        // Use same undo pattern as command bar checkbox toggle
        undoManager.recordCommand(state, CommandType.CHECKBOX)
        line.toggleCheckboxState()
        // #3/#5: when a multi-line selection is active and this box is inside it,
        // force every other same-level task line in the selection to this box's
        // resulting state (overrides cancelled — D2).
        val nowChecked = isCheckedLine(line.text)
        val propagated = applySameLevelCheckedToSelection(lineIndex, nowChecked)
        val roots = listOf(lineIndex) + propagated
        // Implication cascade + its inverse. CLOSING a parent (☐→☑) implies-completes its still-☐
        // governed descendants (▣, the "implication box"); OPENING one (any closed state → ☐, i.e.
        // uncheck / uncancel / reactivate-implied) reverts exactly those ▣ back to ☐, so it
        // round-trips. Explicitly-closed (☑/⊘) descendants and their subtrees are never touched. In
        // a multi-line selection each same-level sibling cascades over its own (disjoint) block.
        // Cancel/uncancel apply the same rule from their own handlers. See docs/unified-schedule.md.
        val implied = if (wasUnchecked && nowChecked) roots.flatMap { cascadeImpliedToDescendants(it) } else emptyList()
        val reverted = if (!wasUnchecked && !nowChecked) roots.flatMap { cascadeRevertImpliedToDescendants(it) } else emptyList()
        undoManager.commitAfterCommand(state, CommandType.CHECKBOX)
        // Silent (stateVersion only): a gutter checkbox tap is a content mutation,
        // not an edit intent — the text cursor is usually on some other, earlier
        // line. requestFocusUpdate would grab that stale line and its focusable()
        // bring-into-view would scroll the viewport there (the multi-screen
        // scroll-jump bug). Mirrors move-line, which is silent for the same reason.
        state.requestSilentUpdate()
        state.notifyChange()
        trackRecentlyChecked(lineIndex, wasUnchecked)
        if (nowChecked) {
            // Closing: the newly-closed siblings + implied children fade before hiding.
            for (i in propagated + implied) trackRecentlyClosed(i)
        } else {
            // Opening: siblings + reverted children are active again — clear any lingering fade.
            for (i in propagated + reverted) untrackRecentlyClosed(i)
        }
    }

    /**
     * #3/#5: if a multi-line selection is active and [anchorIndex] falls inside it,
     * set every OTHER task line in the selection at the anchor's structural level
     * to [checked] (overriding a cancelled state). Same-level only. Returns the
     * indices changed (for fade tracking); empty when no propagation applies.
     */
    private fun applySameLevelCheckedToSelection(anchorIndex: Int, checked: Boolean): List<Int> {
        val targets = sameLevelTaskTargets(anchorIndex)
        val changed = mutableListOf<Int>()
        for (i in targets) {
            if (i == anchorIndex) continue
            state.lines.getOrNull(i)?.setCheckedState(checked)
            changed.add(i)
        }
        return changed
    }

    /**
     * The descendants of [parentIndex] that the parent-clear cascade governs: every line in
     * the parent's logical block EXCEPT the subtree of an explicitly-closed (`☑`/`⊘`) child —
     * a checked or cancelled child OWNS its own subtree, so the cascade neither implies-completes
     * INTO it (on check) nor reverts OUT of it (on uncheck; that's the bug this guards). Open
     * (`☐`), implied (`▣`), and non-task lines are transparent — the walk descends through them.
     * Applies [flip] to each governed line and collects the indices it reports as changed.
     */
    private fun cascadeOverGovernedDescendants(parentIndex: Int, flip: (LineState) -> Boolean): List<Int> {
        val last = state.getLogicalBlock(parentIndex).last
        val changed = mutableListOf<Int>()
        var i = parentIndex + 1
        while (i <= last) {
            val d = state.lines.getOrNull(i) ?: break
            if (isExplicitlyClosedLine(d.text)) {
                i = state.getLogicalBlock(i).last + 1 // skip this closed child's whole subtree
                continue
            }
            if (flip(d)) changed.add(i)
            i++
        }
        return changed
    }

    /** Parent-clear cascade: checking a parent implies-completes its still-`☐` governed descendants (`▣`). */
    private fun cascadeImpliedToDescendants(parentIndex: Int): List<Int> =
        cascadeOverGovernedDescendants(parentIndex) { d ->
            if (d.prefix.contains(LinePrefixes.CHECKBOX_UNCHECKED)) { d.setImplied(); true } else false
        }

    /** Inverse: un-checking a parent reverts its implied-complete (`▣`) governed descendants back to `☐`. */
    private fun cascadeRevertImpliedToDescendants(parentIndex: Int): List<Int> =
        cascadeOverGovernedDescendants(parentIndex) { d ->
            if (d.prefix.contains(LinePrefixes.CHECKBOX_IMPLIED)) { d.setCheckedState(false); true } else false
        }

    /**
     * #2/#4: cancel task lines. If a multi-line selection is active and [anchorId]
     * is inside it, cancels every task line in the selection at the anchor's level;
     * otherwise cancels just the anchor line. No-op if the anchor is not a task line.
     */
    fun cancelTasks(anchorId: String) {
        val anchorIndex = indexOf(anchorId) ?: return
        val targets = sameLevelTaskTargets(anchorIndex)
        if (targets.isEmpty()) return
        undoManager.recordCommand(state, CommandType.CHECKBOX)
        targets.forEach { state.lines.getOrNull(it)?.setCancelled() }
        // Cancelling a parent closes it, so it implies-completes its still-☐ governed
        // descendants (▣) — same cascade as checking. See docs/unified-schedule.md.
        val implied = targets.flatMap { cascadeImpliedToDescendants(it) }
        undoManager.commitAfterCommand(state, CommandType.CHECKBOX)
        // Silent: cancel from the long-press menu is not an edit intent. See
        // toggleCheckboxOnLine — a focus grab here scrolls to the stale cursor line.
        state.requestSilentUpdate()
        state.notifyChange()
        for (i in targets + implied) trackRecentlyClosed(i)
    }

    /** Set the clicked line's glyph, including the normal task descendant cascades. */
    fun setLineGlyph(lineId: String, prefix: String) {
        if (prefix.isNotEmpty() && prefix !in LinePrefixes.LINE_PREFIXES) return
        val index = indexOf(lineId) ?: return
        val line = state.lines[index]
        val previous = LinePrefixes.getPrefix(line.text).orEmpty()
        if (previous == prefix) return
        undoManager.recordCommand(state, CommandType.CHECKBOX)
        var text = LinePrefixes.addPrefix(line.text, prefix)
        line.updateFull(text, (line.cursorPosition + prefix.length - previous.length).coerceAtLeast(0))
        val closed = isClosedLine(line.text)
        val descendants = if (closed) cascadeImpliedToDescendants(index) else cascadeRevertImpliedToDescendants(index)
        undoManager.commitAfterCommand(state, CommandType.CHECKBOX)
        state.requestSilentUpdate()
        state.notifyChange()
        for (i in listOf(index) + descendants) {
            if (closed) trackRecentlyClosed(i) else untrackRecentlyClosed(i)
        }
    }

    /** Reactivate a single task line to unchecked. */
    fun uncancelLine(lineId: String) {
        val lineIndex = indexOf(lineId) ?: return
        val line = state.lines.getOrNull(lineIndex) ?: return
        if (!LinePrefixes.hasCheckbox(line.text)) return
        undoManager.recordCommand(state, CommandType.CHECKBOX)
        line.setCheckedState(false)
        // Un-cancelling opens the parent, so it reverts its implied-complete (▣) governed
        // descendants back to ☐ — same cascade as un-checking.
        val reverted = cascadeRevertImpliedToDescendants(lineIndex)
        undoManager.commitAfterCommand(state, CommandType.CHECKBOX)
        // Silent: uncancel from the long-press menu is not an edit intent (see above).
        state.requestSilentUpdate()
        state.notifyChange()
        for (i in reverted) untrackRecentlyClosed(i)
    }

    /**
     * The task-line indices a same-level bulk op targets, anchored at [anchorIndex]:
     * the same-level task lines within an active multi-line selection that contains
     * the anchor, or just [anchorIndex] alone. Empty if the anchor is not a task line.
     */
    private fun sameLevelTaskTargets(anchorIndex: Int): List<Int> {
        val anchor = state.lines.getOrNull(anchorIndex) ?: return emptyList()
        if (!LinePrefixes.hasCheckbox(anchor.text)) return emptyList()
        if (!state.hasSelection) return listOf(anchorIndex)
        val range = state.getSelectedLineRange()
        if (range.last <= range.first || anchorIndex < range.first || anchorIndex > range.last) {
            return listOf(anchorIndex)
        }
        // Compute structural levels once — getIndentLevel rebuilds the whole
        // array per call, so calling it per line would be O(lines * selection).
        val levels = structuralIndentLevels(state.lines)
        val anchorLevel = levels.getOrElse(anchorIndex) { 0 }
        val out = mutableListOf<Int>()
        for (i in range) {
            val l = state.lines.getOrNull(i) ?: continue
            if (LinePrefixes.hasCheckbox(l.text) && levels.getOrElse(i) { 0 } == anchorLevel) {
                out.add(i)
            }
        }
        return out
    }

    /** Mark a line recently-closed so it fades (like a just-checked line) before hiding. */
    private fun trackRecentlyClosed(lineIndex: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        recentlyCheckedLineIds.add(line.effectiveId)
    }

    /** Inverse of [trackRecentlyClosed]: a line reopened, so it should no longer fade. */
    private fun untrackRecentlyClosed(lineIndex: Int) {
        val line = state.lines.getOrNull(lineIndex) ?: return
        recentlyCheckedLineIds.remove(line.effectiveId)
    }

    // =========================================================================
    // Read Access
    // =========================================================================

    /**
     * Get the current text of a line.
     */
    fun getLineText(lineIndex: Int): String = state.lines.getOrNull(lineIndex)?.text ?: ""

    /**
     * Get the content (without prefix) of a line.
     */
    fun getLineContent(lineIndex: Int): String = state.lines.getOrNull(lineIndex)?.content ?: ""

    /**
     * Get the cursor position within a line's content.
     */
    fun getContentCursor(lineIndex: Int): Int = state.lines.getOrNull(lineIndex)?.contentCursorPosition ?: 0

    /**
     * Get the full cursor position within a line.
     */
    fun getLineCursor(lineIndex: Int): Int = state.lines.getOrNull(lineIndex)?.cursorPosition ?: 0

    /**
     * Check if a line index is valid.
     */
    fun isValidLine(lineIndex: Int): Boolean = lineIndex in state.lines.indices

    /**
     * Resolve a line's stable identity to its current lineIndex.
     *
     * Used by IME state ([LineImeState]) which binds to a stable id —
     * not a lineIndex — because structural mutations (split / merge /
     * reorder / paste) shift indices around. The id is the line's
     * [LineState.tempId] (stable for the lifetime of the LineState
     * instance). Returns null when the line has been removed; callers
     * should treat this as a no-op rather than an error.
     */
    fun indexOfTempId(lineId: String): Int? {
        val idx = state.lines.indexOfFirst { it.tempId == lineId }
        return if (idx >= 0) idx else null
    }

    /**
     * Resolve a line's stable [LineState.effectiveId] to its current
     * lineIndex, or null if no line carries that id. This is the id space
     * the public op APIs address (parity with web's `EditorController.indexOf`).
     *
     * Distinct from [indexOfTempId], which the IME uses: the IME binds to a
     * line's `tempId` (stable across saves on the same instance),
     * while op-API callers hold a [LineState] and pass its `effectiveId`
     * (= `branchIds[0]` once known, which is what survives a reorder).
     */
    fun indexOf(lineId: String): Int? {
        val idx = state.lines.indexOfFirst { it.effectiveId == lineId }
        return if (idx >= 0) idx else null
    }

    // Operation-based mutation API. replaceRange can split on newlines; deleteAroundCursor can
    // merge across line boundaries. Cursor and composition operations address stable line
    // tempIds. Calls are no-ops when the line is gone; CursorPos returns line identity plus
    // offset.

    /**
     * Cursor position pinned to a stable line identity. Returned by ops
     * that may move the cursor onto a different line (e.g., a split or a
     * cross-boundary delete).
     */
    data class CursorPos(val lineId: String, val contentOffset: Int)

    /**
     * Replace [range] within the content (post-prefix) of the line
     * identified by [lineId] with [text].
     *
     * If [text] contains `\n`s, the line is split — each `\n` produces a
     * new line. The cursor lands at the end of the inserted text, which
     * is on the post-final-newline line when newlines were inserted.
     * Returns [CursorPos] for the cursor's home; null if [lineId] is gone.
     */
    fun replaceRange(lineId: String, range: IntRange, text: String): CursorPos? {
        val lineIndex = indexOfTempId(lineId) ?: return null
        val line = state.lines.getOrNull(lineIndex) ?: return null
        val content = line.content
        val start = range.first.coerceIn(0, content.length)
        val end = (range.last + 1).coerceIn(start, content.length)
        if (!text.contains('\n')) {
            val newContent = content.substring(0, start) + text + content.substring(end)
            val cursorOffsetInNewContent = start + text.length
            updateLineContentAt(lineIndex, newContent, cursorOffsetInNewContent)
            return CursorPos(lineId, cursorOffsetInNewContent)
        }
        // Multi-line replacement: split the line at [start..end], then
        // insert each `\n`-separated chunk as its own line, with the
        // first chunk merged onto the original line's prefix portion
        // and the last chunk prepended to the original line's suffix.
        val replacementLines = text.split('\n')
        val prefixHalf = content.substring(0, start)
        val suffixHalf = content.substring(end)
        // First newline split: prefixHalf + first chunk on the original
        // line, last chunk + suffixHalf on the new line. Subsequent
        // newlines fold into the (now-focused) new line iteratively.
        val firstChunkContent = prefixHalf + replacementLines.first()
        val tailContent = replacementLines.drop(1).joinToString("\n") + suffixHalf
        updateLineContentAt(lineIndex, firstChunkContent + "\n" + tailContent, firstChunkContent.length + 1)
        // After the first split, the focused line holds tailContent.
        // If tailContent still contains `\n`, recurse on the focused line
        // until no newlines remain.
        var currentIdx = state.focusedLineIndex
        while (true) {
            val l = state.lines.getOrNull(currentIdx) ?: break
            if (!l.content.contains('\n')) break
            val nl = l.content.indexOf('\n')
            updateLineContentAt(currentIdx, l.content, nl + 1)
            currentIdx = state.focusedLineIndex
        }
        val focusedLine = state.lines.getOrNull(state.focusedLineIndex) ?: return null
        return CursorPos(
            lineId = focusedLine.tempId,
            contentOffset = focusedLine.contentCursorPosition,
        )
    }

    /**
     * Delete [before] characters left of the cursor and [after]
     * characters right of the cursor on the line identified by [lineId].
     * Crossing a line boundary triggers a merge with the previous /
     * next line, in which case the cursor lands on the surviving line.
     * Returns [CursorPos] for the cursor's new home; null if [lineId]
     * is gone.
     */
    fun deleteAroundCursor(lineId: String, before: Int, after: Int): CursorPos? {
        val lineIndex = indexOfTempId(lineId) ?: return null
        val line = state.lines.getOrNull(lineIndex) ?: return null
        val cursor = line.contentCursorPosition

        if (before > 0 && cursor == 0) {
            // Cross-boundary backspace: merge with previous line.
            deleteBackwardAt(lineIndex)
            val newIdx = state.focusedLineIndex
            val newLine = state.lines.getOrNull(newIdx) ?: return null
            return CursorPos(newLine.tempId, newLine.contentCursorPosition)
        }
        if (after > 0 && cursor >= line.content.length) {
            deleteForwardAt(lineIndex)
            val newIdx = state.focusedLineIndex
            val newLine = state.lines.getOrNull(newIdx) ?: return null
            return CursorPos(newLine.tempId, newLine.contentCursorPosition)
        }

        val deleteStart = (cursor - before).coerceAtLeast(0)
        val deleteEnd = (cursor + after).coerceAtMost(line.content.length)
        if (deleteStart >= deleteEnd) {
            return CursorPos(lineId, cursor)
        }
        val newContent = line.content.substring(0, deleteStart) +
            line.content.substring(deleteEnd)
        updateLineContentAt(lineIndex, newContent, deleteStart)
        return CursorPos(lineId, deleteStart)
    }

    /**
     * Set the cursor on the line identified by [lineId] to
     * [contentOffset] (offset within the line's content, post-prefix).
     * No-op if the line is gone.
     */
    fun setCursorByLineId(lineId: String, contentOffset: Int): CursorPos? {
        val lineIndex = indexOfTempId(lineId) ?: return null
        setContentCursorAt(lineIndex, contentOffset)
        return CursorPos(lineId, contentOffset)
    }

    /**
     * Set or clear the IME composing range on the line identified by
     * [lineId]. The range is in content (post-prefix) offsets. Pass
     * null to clear. No-op on a missing line.
     *
     * Composing state is metadata for the IME's underlining; it has no
     * effect on the line's text. The range is preserved across edits
     * to the line as long as it stays in bounds (callers are
     * responsible for clearing when the composition is invalidated by
     * structural changes).
     */
    fun setComposingRange(lineId: String, range: IntRange?) {
        val lineIndex = indexOfTempId(lineId) ?: return
        val line = state.lines.getOrNull(lineIndex) ?: return
        line.composingRange = range
    }

    /** Read the current composing range on a line, or null if none. */
    fun getComposingRange(lineId: String): IntRange? {
        val lineIndex = indexOfTempId(lineId) ?: return null
        return state.lines.getOrNull(lineIndex)?.composingRange
    }

}

/**
 * Remember an EditorController for the given EditorState.
 */
@Composable
fun rememberEditorController(state: EditorState): EditorController {
    return remember(state) { EditorController(state) }
}
