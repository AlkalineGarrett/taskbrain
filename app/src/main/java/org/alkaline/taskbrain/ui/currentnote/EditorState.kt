package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.resolvedParentBranchIds
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.alkaline.taskbrain.data.BranchId
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.ui.currentnote.move.MoveExecutor
import org.alkaline.taskbrain.ui.currentnote.move.MoveTargetFinder
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelection
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionCoordinates
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils

/**
 * State holder for the entire editor.
 */
class EditorState {
    internal val lines: SnapshotStateList<LineState> = mutableStateListOf(LineState(""))

    /**
     * The head (primary) branch id of each line, in order — the per-line id
     * projection that directive execution keys once{}/render results by. The
     * single source for this mapping ([EditSession.getEditorBranchIds] delegates
     * here); render/compute sites must not hand-roll `lines.map { branchIds… }`.
     */
    internal fun headBranchIds(): List<String?> = lines.map { it.branchIds.firstOrNull() }

    /**
     * Branch ids the editor knows have a Firestore doc — the ids it loaded, plus
     * the ids it has saved. A branch id NOT in this set is freshly allocated and
     * not yet persisted. This is the store-independent "is this line/id saved?"
     * signal ([isSavedBranchId]): identity logic (merge head-selection, hopper
     * visibility) consults it without a NoteStore lookup, so it works under unit
     * tests that only call [initFromNoteLines]. Populated at load and on save;
     * every id created by an edit is simply absent until its next save.
     */
    internal val savedBranchIds: MutableSet<String> = mutableSetOf()
    val historyChanges = mutableMapOf<String, org.alkaline.taskbrain.data.HistoryChange>()
    val occurrenceReversals = androidx.compose.runtime.mutableStateMapOf<String, org.alkaline.taskbrain.data.LineHistoryEntry>()
    var displayContextId = ""
    var displayAncestors: List<String> = emptyList()
    var bandHeaders: Map<Int, BandHeader> = emptyMap()
    var setBandCollapsed: (Int, Boolean, org.alkaline.taskbrain.data.CollapsibleBand?) -> Unit = { _, _, _ -> }
    var isBandCollapsed: (Int, org.alkaline.taskbrain.data.CollapsibleBand) -> Boolean = { _, _ -> false }
    var futureLineIds: Set<String> by mutableStateOf(emptySet())
    /** Lines rendered faded (recently checked, kept visible until save); the gutter dims them too. */
    var fadedLineIds: Set<String> by mutableStateOf(emptySet())
    var recentlyActivatedIds: Set<String> by mutableStateOf(emptySet())
    val projectionHeights = androidx.compose.runtime.mutableStateMapOf<String, Float>()
    /** Per slot (line id), the rows rendered below it in order; the gutter draws one box per row. */
    val projectionRowOrder = androidx.compose.runtime.mutableStateMapOf<String, List<org.alkaline.taskbrain.ui.currentnote.rendering.ProjectionRow>>()
    /** Each such row's measured height, by [org.alkaline.taskbrain.ui.currentnote.rendering.ProjectionRow.key]. */
    val projectionRowHeights = androidx.compose.runtime.mutableStateMapOf<String, Float>()
    val displayExtraHeights: Map<Int, Float>
        get() = lines.mapIndexedNotNull { i, line -> projectionHeights[line.effectiveId]?.let { i to it } }.toMap()
    var onBandDisplayOrderChanged: ((Long, String) -> Unit)? = null
    var occurrenceEntries: Map<String, org.alkaline.taskbrain.data.LineHistoryEntry> by mutableStateOf(emptyMap())
    var occurrenceError: String? by mutableStateOf(null)
    var occurrenceSlots: Map<Int, List<String>> by mutableStateOf(emptyMap())
    var taskMarkers: Map<String, String> by mutableStateOf(emptyMap())
    internal var savedAttentionTexts: Map<String, String> = emptyMap()
    internal var attentionSaveVersion by mutableIntStateOf(0)
    internal var futureHiddenIndices: Set<Int> = emptySet()
    internal var scheduledHiddenLineIds: Set<String> = emptySet()
    internal val scheduledHiddenIndices: Set<Int>
        get() = lines.indices.filter { lines[it].effectiveId in scheduledHiddenLineIds }.toSet()

    /**
     * Stable identity of the focused line ([LineState.effectiveId]). Source of
     * truth for focus so it survives reorders. [focusedLineIndex] below is a
     * position shim over this — internal callers that produce an index (move,
     * paste, surgical) set the shim, which stores the line's id. Observable so
     * Compose recomposes on focus changes.
     */
    var focusedLineId by mutableStateOf("")
        internal set

    /**
     * Position shim over [focusedLineId]. Reads resolve the id to its current
     * index (0 if absent); writes store that line's [LineState.effectiveId]. Kept
     * so the many internal sites that compute a focus *position* work unchanged
     * while identity is the stored truth.
     */
    var focusedLineIndex: Int
        get() = lines.indexOfFirst { it.effectiveId == focusedLineId }.let { if (it >= 0) it else 0 }
        internal set(i) {
            // Clamp out-of-range writes to the last line rather than silently
            // landing on line 0 (a focus jump to the top). Internal callers that
            // compute a focus position from a mutating `lines` can momentarily
            // overshoot the end.
            val clamped = i.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            focusedLineId = lines.getOrNull(clamped)?.effectiveId ?: ""
        }

    var parentId: String = ""
        internal set

    var selection by mutableStateOf(EditorSelection.None)
        internal set

    /**
     * Active drop-cursor target during a selection move-drag. Stored as
     * resolved (lineIndex, localOffset) — not a global offset — so each
     * line can read [dropCursorLineIndex] first and only subscribe to
     * [dropCursorLocalOffset] if it's the destination. Without that
     * split, every drag tick recomposed every line at O(N²).
     * Null when no move-drag is in progress.
     */
    var dropCursorLineIndex: Int? by mutableStateOf<Int?>(null)
        internal set
    var dropCursorLocalOffset: Int by mutableIntStateOf(0)
        internal set

    internal var onTextChange: ((String) -> Unit)? = null

    /** Timestamp of the last space-triggered indent (for double-space → unindent) */
    private var lastSpaceIndentTime: Long = 0L

    companion object {
        /** Maximum time between space presses for double-space unindent (in milliseconds) */
        const val DOUBLE_SPACE_THRESHOLD_MS = 250L
    }

    /**
     * Version counter that increments on any state change requiring re-render.
     */
    var stateVersion by mutableIntStateOf(0)
        private set

    /**
     * Version counter that increments only on changes that should grab focus
     * (tap, navigation, split). Distinct from stateVersion so passive updates
     * — e.g. toolbar moves that shouldn't pop the IME — don't refocus.
     */
    var focusVersion by mutableIntStateOf(0)
        private set

    /**
     * Version counter that increments when the focused line should be scrolled
     * into view (e.g. after a move-line operation pushed it off-screen).
     */
    var scrollIntoViewVersion by mutableIntStateOf(0)
        private set

    /**
     * Bumps stateVersion + focusVersion: signals that the focused line should
     * acquire IME focus. Use for tap, arrow-key navigation, split, etc.
     */
    internal fun requestFocusUpdate() {
        stateVersion++
        focusVersion++
    }

    /**
     * Bumps stateVersion only: re-render without focus side-effects. Use for
     * structural changes like move-line where the user didn't ask to start
     * editing.
     */
    internal fun requestSilentUpdate() {
        stateVersion++
    }

    /**
     * Increments scroll-into-view version to signal that the focused line
     * should be brought into the viewport on next layout.
     */
    internal fun requestScrollIntoView() {
        scrollIntoViewVersion++
    }

    val text: String get() = lines.joinToString("\n") { it.text }

    /**
     * The editor's structural signature — per line (tab-free text, parentBranchId).
     * The editor side of the change-detection compare; pairs with the identically
     * shaped [NoteLine] `structuralSignature()` so a store-vs-editor equality check
     * goes through one abstraction on both sides. See docs/note-types.md Anti-pattern 5.
     */
    fun structuralSignature(): List<Pair<String, String?>> =
        lines.map { it.text to it.parentBranchId }

    val currentLine: LineState? get() = lines.getOrNull(focusedLineIndex)

    val hasSelection: Boolean get() = selection.hasSelection

    /**
     * Gets the character offset where a line starts in the full text.
     */
    fun getLineStartOffset(lineIndex: Int): Int =
        SelectionCoordinates.getLineStartOffset(lines, lineIndex)

    /**
     * Gets the line index and local offset for a global character offset.
     */
    fun getLineAndLocalOffset(globalOffset: Int): Pair<Int, Int> =
        SelectionCoordinates.getLineAndLocalOffset(lines, globalOffset)

    /**
     * Gets the selection range for a specific line (in local line offsets).
     * Returns null if the line has no selection.
     */
    fun getLineSelection(lineIndex: Int): IntRange? =
        SelectionCoordinates.getLineSelection(lines, lineIndex, selection)

    fun setSelection(start: Int, end: Int) {
        selection = EditorSelection(start, end)

        // Move cursor to the start of the selection (invisibly, since cursor is hidden during selection)
        // This ensures that when selection is cleared, cursor is already at the right position
        val cursorPos = selection.min
        val (lineIndex, localOffset) = getLineAndLocalOffset(cursorPos)
        focusedLineIndex = lineIndex
        lines.getOrNull(lineIndex)?.updateFull(lines[lineIndex].text, localOffset)
    }

    fun clearSelection() {
        selection = EditorSelection.None
    }

    /**
     * The single primitive for reordering lines: moves the line OBJECTS atomically (each keeps its
     * own text, ids, cursor and merge history, so anything holding a line still means that line)
     * and keeps the selection on the same lines. Cleared if the selected lines are no longer
     * contiguous and in order. Mirror: web EditorState.permuteLines.
     */
    fun permuteLines(order: List<Int>) {
        require(order.size == lines.size) { "permuteLines: order has ${order.size} entries for ${lines.size} lines" }
        preservingSelection {
            val original = lines.toList()
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                lines.clear()
                lines.addAll(order.map { original[it] })
            }
        }
    }

    /**
     * Run [block] (which may rewrite or reorder lines) and keep the selection on the same lines and
     * local offsets afterwards; global offsets otherwise shift onto other text whenever a line above
     * changes length (save-time stamps) or moves.
     */
    fun <T> preservingSelection(block: () -> T): T {
        if (!hasSelection) return block()
        fun at(offset: Int): Pair<LineState, Int> = getLineAndLocalOffset(offset).let { (i, local) -> lines[i] to local }
        val start = at(selection.start)
        val end = at(selection.end)
        val covered = lines.subList(lines.indexOf(start.first), lines.indexOf(end.first) + 1).toList()
        val result = block()
        val indices = covered.map { lines.indexOf(it) }
        if (indices.any { it < 0 } || indices.zipWithNext().any { (a, b) -> b != a + 1 }) {
            clearSelection()
        } else {
            fun back(p: Pair<LineState, Int>) = getLineStartOffset(lines.indexOf(p.first)) + p.second.coerceAtMost(p.first.text.length)
            selection = EditorSelection(back(start), back(end))
        }
        return result
    }

    /**
     * Returns the effective selection range, possibly extended to include a trailing newline.
     *
     * When full lines are selected (selection starts at beginning of a line and ends at
     * end of a line), the trailing newline is included. This ensures that:
     * - Copying full lines includes the newline for proper pasting
     * - Deleting full lines removes the newline to avoid empty lines
     *
     * The extension only applies when the FIRST line is fully selected (selection starts
     * at line beginning). Partial selections starting mid-line are not extended.
     */
    private fun getEffectiveSelectionRange(fullText: String): Pair<Int, Int> =
        SelectionCoordinates.getEffectiveSelectionRange(fullText, selection)

    fun getSelectedText(): String {
        if (!hasSelection) return ""
        val fullText = text
        val (selStart, selEnd) = getEffectiveSelectionRange(fullText)
        return fullText.substring(selStart, selEnd)
    }

    /**
     * Internal: Use EditorController.deleteSelectionWithUndo() for proper undo handling.
     *
     * Surgical implementation: only the lines actually touched by the selection are
     * modified. Lines fully outside the selection keep their LineState (and branchIds)
     * untouched — no lossy text matching needed. See [removeSelectedRange] for details.
     */
    internal fun deleteSelectionInternal(): Int {
        if (!hasSelection) return -1

        val fullText = text
        var (selStart, selEnd) = getEffectiveSelectionRange(fullText)
        // A full-line selection reaching the document end has no trailing newline for
        // getEffectiveSelectionRange to swallow, so a plain removal would collapse the
        // last line(s) to an empty line. Swallow the LEADING newline instead so the
        // line(s) vanish outright. Skipped for a whole-document selection (selStart == 0):
        // no preceding line, so one empty line is correctly retained.
        if (selEnd == fullText.length && selStart > 0 && fullText[selStart - 1] == '\n') {
            selStart -= 1
        }
        val (startLineIdx, startLocalOffset) = getLineAndLocalOffset(selStart)
        val (endLineIdx, endLocalOffset) = getLineAndLocalOffset(selEnd)

        val (structuralByLine, anchorDepth) = captureStructuralDepthsExcluding(startLineIdx, endLineIdx)
        removeSelectedRange(startLineIdx, startLocalOffset, endLineIdx, endLocalOffset)
        reassignParentsAfterBoundaryEdit(structuralByLine, anchorDepth)

        clearSelection()
        focusedLineIndex = startLineIdx.coerceIn(0, lines.lastIndex.coerceAtLeast(0))
        lines.getOrNull(focusedLineIndex)?.let { line ->
            line.updateFull(line.text, startLocalOffset.coerceIn(0, line.text.length))
        }

        requestFocusUpdate()
        notifyChange()
        return selStart
    }

    /**
     * Replaces the current selection with new text.
     * If no selection, inserts at the current cursor position.
     * Returns the new cursor position (at the end of inserted text).
     * Internal: Use EditorController.paste() for proper undo handling.
     *
     * Surgical implementation: same as [deleteSelectionInternal] for the deletion phase,
     * then inserts the replacement at the cursor. Lines outside the selection are not
     * touched and keep their branchIds. The inserted lines (between any newlines in the
     * replacement) get empty branchIds, since they are new content. See [removeSelectedRange]
     * and [insertTextAt] for details.
     */
    internal fun replaceSelectionInternal(replacement: String): Int {
        // 1. Resolve the deletion range, then delete it (no-op if no selection).
        // snapshot untouched lines' structural depth before mutating; the
        // affected range (deletion span, or the split line when there's no
        // selection) is excluded so its resulting lines take their tab depth.
        val anchorLineIdx: Int
        val anchorLocalOffset: Int
        val structuralByLine: java.util.IdentityHashMap<LineState, Int>
        val anchorDepth: Int
        if (hasSelection) {
            val fullText = text
            val (selStart, selEnd) = getEffectiveSelectionRange(fullText)
            val (startLineIdx, startLocalOffset) = getLineAndLocalOffset(selStart)
            val (endLineIdx, endLocalOffset) = getLineAndLocalOffset(selEnd)
            val captured = captureStructuralDepthsExcluding(startLineIdx, endLineIdx)
            structuralByLine = captured.first
            anchorDepth = captured.second
            removeSelectedRange(startLineIdx, startLocalOffset, endLineIdx, endLocalOffset)
            anchorLineIdx = startLineIdx.coerceIn(0, lines.lastIndex.coerceAtLeast(0))
            anchorLocalOffset = startLocalOffset.coerceIn(
                0,
                lines.getOrNull(anchorLineIdx)?.text?.length ?: 0,
            )
            clearSelection()
        } else {
            val currentLine = lines.getOrNull(focusedLineIndex) ?: return 0
            anchorLineIdx = focusedLineIndex
            anchorLocalOffset = currentLine.cursorPosition
            val captured = captureStructuralDepthsExcluding(anchorLineIdx, anchorLineIdx)
            structuralByLine = captured.first
            anchorDepth = captured.second
        }

        // 2. Insert the replacement at (anchorLineIdx, anchorLocalOffset).
        val (cursorLineIdx, cursorLocalOffset) = insertTextAt(
            anchorLineIdx,
            anchorLocalOffset,
            replacement,
        )

        focusedLineIndex = cursorLineIdx
        lines.getOrNull(cursorLineIdx)?.let { line ->
            line.updateFull(line.text, cursorLocalOffset.coerceIn(0, line.text.length))
        }

        // Compute the global cursor offset to return.
        val newCursorPos = getLineStartOffset(cursorLineIdx) + cursorLocalOffset
        removeEmptyLineAtCursor(newCursorPos)

        reassignParentsAfterBoundaryEdit(structuralByLine, anchorDepth)
        requestFocusUpdate()
        notifyChange()
        return newCursorPos
    }

    /**
     * Removes the text in `[startLineIdx@startLocalOffset, endLineIdx@endLocalOffset)`
     * from the line list, mutating only the affected lines.
     *
     * Lines fully outside the range are not touched (their `LineState`s — including
     * `branchIds` — are preserved by reference). The start line is shrunk to its prefix
     * portion (and merged with the end line's suffix portion, if any), and lines in
     * `(startLineIdx..endLineIdx]` are removed.
     *
     * NoteId policy after merge:
     * - If the surviving content comes entirely from the start line, keep its branchIds.
     * - If the surviving content comes entirely from the end line (start prefix is empty
     *   and end suffix is non-empty), inherit the end line's branchIds.
     * - If the surviving content is empty, keep the start line's branchIds.
     * - Mixed (both prefixes have content), keep the start line's branchIds — the end
     *   line's noteId is dropped because the surviving line "is" the start line.
     */
    private fun removeSelectedRange(
        startLineIdx: Int,
        startLocalOffset: Int,
        endLineIdx: Int,
        endLocalOffset: Int,
    ) {
        if (startLineIdx == endLineIdx) {
            val line = lines.getOrNull(startLineIdx) ?: return
            val newText = line.text.substring(0, startLocalOffset) +
                line.text.substring(endLocalOffset.coerceAtMost(line.text.length))
            line.updateFull(newText, startLocalOffset)
            return
        }

        val startLine = lines.getOrNull(startLineIdx) ?: return
        val endLine = lines.getOrNull(endLineIdx) ?: return
        val startPart = startLine.text.substring(0, startLocalOffset.coerceAtMost(startLine.text.length))
        val endPart = endLine.text.substring(endLocalOffset.coerceAtMost(endLine.text.length))
        val newStartText = startPart + endPart
        val newBranchIds = when {
            startPart.isEmpty() && endPart.isNotEmpty() -> endLine.branchIds
            else -> startLine.branchIds
        }
        startLine.updateFull(newStartText, startLocalOffset)
        startLine.branchIds = newBranchIds

        // Remove lines (startLineIdx, endLineIdx] in reverse so indices stay valid.
        for (i in endLineIdx downTo startLineIdx + 1) {
            lines.removeAt(i)
        }
    }

    /**
     * Inserts [replacement] into the line list at `lineIdx@localOffset`. Returns the
     * `(lineIdx, localOffset)` of the cursor after insertion (the end of the inserted text).
     *
     * Single-line replacements modify only the target line in place. Multi-line
     * replacements split the target line at the cursor, with the first replacement
     * line appended to the prefix portion and the last replacement line prepended to
     * the suffix portion. Newly created lines (everything between the first and last
     * replacement line) get empty `branchIds` — they are new content. The original line's
     * `branchIds` are preserved on the line containing its prefix portion.
     */
    private fun insertTextAt(
        lineIdx: Int,
        localOffset: Int,
        replacement: String,
    ): Pair<Int, Int> {
        val line = lines.getOrNull(lineIdx) ?: return lineIdx to localOffset
        val replacementLines = replacement.split("\n")

        if (replacementLines.size == 1) {
            val newText = line.text.substring(0, localOffset) +
                replacement +
                line.text.substring(localOffset)
            line.updateFull(newText, localOffset + replacement.length)
            return lineIdx to localOffset + replacement.length
        }

        // Multi-line: split the target line at the cursor.
        val prefix = line.text.substring(0, localOffset)
        val suffix = line.text.substring(localOffset)

        // Original line keeps its branchIds and gets `prefix + first replacement line`.
        val firstNewText = prefix + replacementLines.first()
        line.updateFull(firstNewText, firstNewText.length)
        // line.branchIds intentionally unchanged.

        // Middle replacement lines are new content and receive real branch IDs
        // at creation; save persists those IDs without remapping them.
        var insertAt = lineIdx + 1
        for (i in 1 until replacementLines.size - 1) {
            lines.add(insertAt, LineState(
                replacementLines[i], replacementLines[i].length,
                listOf(BranchId.allocate()),
            ))
            insertAt++
        }

        // The last replacement line + the original suffix becomes the cursor line.
        val lastReplacement = replacementLines.last()
        val lastLineText = lastReplacement + suffix
        // Fresh doc for the tail: the original line's id went with its prefix half
        // (we mutated it in place above), so the tail here is new content.
        lines.add(insertAt, LineState(
            lastLineText, lastReplacement.length,
            listOf(BranchId.allocate()),
        ))

        return insertAt to lastReplacement.length
    }

    /**
     * Selects all text in the editor.
     */
    fun selectAll() {
        val fullText = text
        if (fullText.isNotEmpty()) {
            setSelection(0, fullText.length)
        }
    }

    /**
     * Handles space key when there's a selection.
     *
     * - Single space: indent all selected lines
     * - Double space (within 250ms): undo the indent and unindent instead
     *
     * Uses the same indent/unindent methods as the command buttons.
     * Called via EditorController which handles undo tracking.
     *
     * @return true if the space was handled (there was a selection), false otherwise
     */
    internal fun handleSpaceWithSelectionInternal(): Boolean {
        if (!hasSelection) return false

        val now = System.currentTimeMillis()
        val timeSinceLastIndent = now - lastSpaceIndentTime

        if (timeSinceLastIndent <= DOUBLE_SPACE_THRESHOLD_MS && lastSpaceIndentTime > 0) {
            // Double-space: undo the indent and unindent
            // First undo the indent we just did by unindenting twice
            unindentInternal()
            unindentInternal()
            lastSpaceIndentTime = 0L // Reset so triple-space doesn't re-trigger
        } else {
            // Single space: indent
            indentInternal()
            lastSpaceIndentTime = now
        }

        return true
    }

    /**
     * Tab-convention depth per line (root and top-level both 0), derived from the
     * structural `parentBranchId` chain rather than the tabs -- so this stays
     * correct after tabs are retired. `structuralDepths` counts the root as an
     * ancestor; tab-depth doesn't, hence the -1 for non-root lines.
     */
    internal fun tabDepthsFromStructure(): List<Int> = structuralIndentLevels(lines)

    /**
     * after a structural edit has mutated [lines], reassign every line's
     * `parentBranchId` positionally from [newDepths] -- the post-edit tab-convention
     * depth of each line, aligned index-for-index to the new [lines]. The caller
     * computes [newDepths] from the pre-edit structural depths
     * ([tabDepthsFromStructure]) +/- the op's splice/permutation, so no site reads
     * tabs. [deriveParentsFromDepths] is the single shared positional arbiter for
     * pointer maintenance, so every structural op maintains `parentBranchId` the
     * same way.
     *
     * Cross-platform mirror: web/src/editor/EditorState.ts.
     */
    internal fun reassignParentsFromDepths(newDepths: List<Int>, coverageLabel: String? = null) {
        val before = if (onParentsReassigned != null) lines.map { it.parentBranchId } else null
        val parents = deriveParentsFromDepths(lines, newDepths)
        lines.forEachIndexed { i, l ->
            if (l.parentBranchId != parents[i]) l.parentBranchId = parents[i]
        }
        if (before != null) onParentsReassigned?.invoke(before, parents)
    }

    /**
     * Optional hook invoked after a structural op reassigns line parents, with the
     * per-line parentBranchId list BEFORE and AFTER. The flatten guard uses it to
     * catch a live editor op (indent/unindent/paste) that collapses a nested note to
     * the top level — before any save. Set by the surface that knows the noteId (the
     * main editor screen / each embedded session).
     */
    var onParentsReassigned: ((before: List<String?>, after: List<String?>) -> Unit)? = null

    /**
     * snapshot each UNTOUCHED line's structural depth (keyed by instance identity), for lines outside the
     * affected range `[excludeFrom, excludeTo]` of a text-boundary edit. Capture BEFORE mutating.
     */
    private fun captureStructuralDepthsExcluding(
        excludeFrom: Int,
        excludeTo: Int,
    ): Pair<java.util.IdentityHashMap<LineState, Int>, Int> {
        val preDepths = tabDepthsFromStructure()
        val map = java.util.IdentityHashMap<LineState, Int>()
        lines.forEachIndexed { i, l -> if (i < excludeFrom || i > excludeTo) map[l] = preDepths[i] }
        return map to preDepths.getOrElse(excludeFrom) { 0 }
    }

    /**
     * after a text-boundary edit, reassign parents — untouched survivors
     * keep structural depth (from [structuralByLine]); boundary/new lines take the
     * anchor line's depth ([anchorDepth]). Re-derives positionally so any line
     * below the edited range reattaches to its new nearest-shallower neighbour.
     */
    private fun reassignParentsAfterBoundaryEdit(
        structuralByLine: java.util.IdentityHashMap<LineState, Int>,
        anchorDepth: Int,
    ) {
        reassignParentsFromDepths(
            lines.map { l -> structuralByLine[l] ?: anchorDepth },
            "surgical-edit",
        )
    }

    internal fun indentInternal(hiddenIndices: Set<Int> = emptySet()) {
        val linesToIndent = getSelectedLineIndices(hiddenIndices)
        if (!canIndentLines(linesToIndent)) return

        // Structural reparent: bump each selected line's depth and re-derive parents
        // positionally from the pointer chain. Depth lives in `parentBranchId`, not
        // tabs, so indent changes no text — cursor and selection offsets are
        // unaffected and need no adjustment.
        val newDepths = tabDepthsFromStructure().toMutableList()
        linesToIndent.forEach { newDepths[it] = newDepths[it] + 1 }
        reassignParentsFromDepths(newDepths, "indent")

        // Silent: indent is a structural reparent that leaves the caret put (see
        // comment above — offsets unaffected). A focusVersion bump would fire the
        // focus effect and scroll the viewport to the caret; if the caret is
        // off-screen (indent hit from the command bar while scrolled away) that
        // yanks the view. Like move-line, structural ops don't scroll.
        requestSilentUpdate()
        notifyChange()
    }

    internal fun unindentInternal(hiddenIndices: Set<Int> = emptySet()) {
        val linesToUnindent = getSelectedLineIndices(hiddenIndices)

        // Structural reparent: drop each selected line's depth by one. A line already
        // at depth 0 (root or top-level) has nothing to unindent — if none of the
        // selected lines change, the op is a no-op. Depth lives in `parentBranchId`,
        // not tabs, so unindent changes no text; cursor/selection offsets are
        // unaffected and need no adjustment.
        val newDepths = tabDepthsFromStructure().toMutableList()
        var changed = false
        linesToUnindent.forEach { i ->
            if (newDepths[i] > 0) {
                newDepths[i] = newDepths[i] - 1
                changed = true
            }
        }
        if (!changed) return

        reassignParentsFromDepths(newDepths, "unindent")
        // Silent (structural reparent, caret unaffected — see indentInternal).
        requestSilentUpdate()
        notifyChange()
    }

    /**
     * Whether [indentInternal] would change anything for [linesToIndent].
     *
     * Decision #1 : a line indents only under an existing CONTENT-BEARING
     * previous sibling with the same parent. If the block's first line has none,
     * indent is a no-op (no reparent).
     *
     * Shared by [indentInternal] and the command-bar enablement so they can't drift.
     */
    private fun canIndentLines(linesToIndent: List<Int>): Boolean {
        if (linesToIndent.isEmpty()) return false
        val top = linesToIndent.first()
        val parents = lines.map { it.parentBranchId }
        val topParent = parents[top]
        return (0 until top).any { i ->
            parents[i] == topParent && lines[i].text.isNotEmpty()
        }
    }

    /** Whether the indent command would change indentation (for command-bar enablement). */
    internal fun canIndent(hiddenIndices: Set<Int> = emptySet()): Boolean =
        canIndentLines(getSelectedLineIndices(hiddenIndices))

    /** Whether the unindent command would reduce depth on any selected line. */
    internal fun canUnindent(hiddenIndices: Set<Int> = emptySet()): Boolean {
        val depths = tabDepthsFromStructure()
        return getSelectedLineIndices(hiddenIndices).any { (depths.getOrNull(it) ?: 0) > 0 }
    }

    /**
     * Gets the indices of all lines that are part of the current selection.
     * If no selection, returns just the focused line index.
     */
    private fun getSelectedLineIndices(hiddenIndices: Set<Int> = emptySet()): List<Int> {
        if (!hasSelection) {
            return listOf(focusedLineIndex)
        }
        // Delegate to getSelectedLineRange so the trailing-newline boundary is
        // handled consistently: a whole-line selection spans [lineStart,
        // nextLineStart], so selection.max sits at the next line's offset 0 —
        // that line is NOT part of the selection and must be excluded (else
        // indent/unindent leaks onto the following line).
        return getSelectedLineRange().filter { it !in hiddenIndices }
    }

    internal fun toggleBulletInternal() {
        togglePrefixOnSelectedLines { it.toggleBullet() }
    }

    internal fun toggleCheckboxInternal() {
        togglePrefixOnSelectedLines { it.toggleCheckbox() }
    }

    private fun togglePrefixOnSelectedLines(toggle: (LineState) -> Unit) {
        val lineIndices = getSelectedLineIndices()
        val hadSelection = hasSelection
        val oldSelStart = selection.start
        val oldSelEnd = selection.end

        val (startLine, startLocal) = getLineAndLocalOffset(oldSelStart)
        val (endLine, _) = getLineAndLocalOffset(oldSelEnd)

        data class LineDelta(val lineIndex: Int, val delta: Int)
        val deltas = mutableListOf<LineDelta>()
        for (lineIndex in lineIndices) {
            val line = lines.getOrNull(lineIndex) ?: continue
            val lenBefore = line.text.length
            toggle(line)
            deltas.add(LineDelta(lineIndex, line.text.length - lenBefore))
        }

        if (hadSelection) {
            var startAdjust = 0
            var endAdjust = 0
            for ((lineIndex, delta) in deltas) {
                // A prefix change happens at the line's start. It only shifts the
                // selection START when the start is AFTER the line's beginning
                // (startLocal > 0). When the start sits at the line boundary
                // (whole-line / gutter selection) the new/removed prefix falls
                // inside the selection, so the start must stay put — otherwise it
                // slides onto the previous line.
                if (lineIndex < startLine || (lineIndex == startLine && startLocal > 0)) startAdjust += delta
                if (lineIndex <= endLine) endAdjust += delta
            }
            selection = EditorSelection(
                maxOf(0, oldSelStart + startAdjust),
                maxOf(0, oldSelEnd + endAdjust)
            )
        }

        // Silent: a command-bar checkbox/bullet toggle is a prefix mutation, not a
        // caret move — the twin of the gutter toggle (toggleCheckboxOnLine). A
        // focusVersion bump scrolls the viewport to the (possibly off-screen) caret.
        requestSilentUpdate()
        notifyChange()
    }

    // =========================================================================
    // Move Lines Operations
    // =========================================================================

    /**
     * Gets the indentation level of a line (number of leading tabs).
     * Empty lines have indent level 0.
     */
    fun getIndentLevel(lineIndex: Int): Int =
        IndentationUtils.getIndentLevel(lines, lineIndex)

    /**
     * Gets the logical block for a line: the line itself plus all deeper-indented children below it.
     */
    fun getLogicalBlock(startIndex: Int): IntRange =
        IndentationUtils.getLogicalBlock(lines, startIndex)

    /**
     * Gets the line indices covered by the current selection.
     * Returns the focused line if there's no selection.
     *
     * If the selection ends exactly at position 0 of a line (e.g., gutter selection
     * that includes the trailing newline), the previous line is used as the end.
     */
    fun getSelectedLineRange(): IntRange =
        SelectionCoordinates.getSelectedLineRange(lines, selection, focusedLineIndex)

    /**
     * Finds the target position for moving a range up.
     * Returns null if at document boundary.
     */
    fun findMoveUpTarget(lineRange: IntRange): Int? =
        MoveTargetFinder.findMoveUpTarget(lines, lineRange)

    /**
     * Finds the target position for moving a range down.
     * Returns null if at document boundary.
     */
    fun findMoveDownTarget(lineRange: IntRange): Int? =
        MoveTargetFinder.findMoveDownTarget(lines, lineRange)

    /**
     * Gets the move target for the current state.
     * Handles both selection and no-selection cases, including the special case
     * where selected lines span different indent levels.
     */
    fun getMoveTarget(moveUp: Boolean, hiddenIndices: Set<Int> = emptySet()): Int? =
        MoveTargetFinder.getMoveTarget(lines, hasSelection, selection, focusedLineIndex, moveUp, hiddenIndices)

    /**
     * Checks if moving with the current selection would break parent-child relationships.
     * Returns true when:
     * 1. Selection excludes children of the first selected line (orphaning children below)
     * 2. First selected line isn't the shallowest in selection (selecting children without parent)
     */
    fun wouldOrphanChildren(): Boolean =
        MoveTargetFinder.wouldOrphanChildren(lines, hasSelection, selection, focusedLineIndex)

    /**
     * Gets the recycle plan (source range + insertion target) for the current
     * state, or null when recycle is disabled. See [MoveTargetFinder.getRecyclePlan].
     */
    fun getRecyclePlan(): MoveTargetFinder.RecyclePlan? =
        MoveTargetFinder.getRecyclePlan(lines, hasSelection, selection, focusedLineIndex)

    /**
     * Sets a full-line selection from the start of [range].first through the
     * end of [range].last (including the trailing newline if present), matching
     * what a gutter drag produces. No-op if [range] is out of bounds.
     */
    fun selectLineRange(range: IntRange) {
        if (range.first !in lines.indices || range.last !in lines.indices) return
        val selStart = getLineStartOffset(range.first)
        val selEnd = if (range.last < lines.lastIndex) {
            getLineStartOffset(range.last + 1)
        } else {
            getLineStartOffset(range.last) + lines[range.last].text.length
        }
        if (selEnd > selStart) {
            setSelection(selStart, selEnd)
        }
    }

    /**
     * Moves lines from sourceRange to targetIndex.
     * Adjusts focused line and selection to follow the moved lines.
     * Returns the new range of the moved lines, or null if move failed.
     */
    internal fun moveLinesInternal(
        sourceRange: IntRange,
        targetIndex: Int,
        coverageLabel: String = "move",
    ): IntRange? {
        // Calculate the move result using pure function
        val selectionForCalc = if (hasSelection) selection else null
        val result = MoveExecutor.calculateMove(
            lines = lines,
            sourceRange = sourceRange,
            targetIndex = targetIndex,
            focusedLineIndex = focusedLineIndex,
            selection = selectionForCalc
        ) ?: return null

        // Capture each line's pre-move structural depth by instance identity. The
        // reorder below permutes the SAME LineState instances (no rebuild), so the
        // depth travels with the line and can be looked up in the new order.
        val oldDepthByLine = java.util.IdentityHashMap<LineState, Int>()
        tabDepthsFromStructure().forEachIndexed { i, d -> oldDepthByLine[lines[i]] = d }

        // Rearrange the existing LineState instances (one atomic permuteLines swap) rather than
        // rebuilding them: each line keeps its ids, cursor and merge history.
        val moveCount = sourceRange.last - sourceRange.first + 1
        val order = lines.indices.toMutableList()
        val moved = (0 until moveCount).map { order.removeAt(sourceRange.first) }
        val adjustedTarget = if (targetIndex > sourceRange.first) targetIndex - moveCount else targetIndex
        order.addAll(adjustedTarget, moved)
        permuteLines(order)

        // Re-derive parentBranchId from the destination (decision F: recompute
        // parent from destination). Depth travels with each instance via the
        // identity map, so seed from the permuted pre-move structural depths — with
        // no tabs in text, that IS the new structure.
        reassignParentsFromDepths(lines.map { oldDepthByLine[it] ?: 0 }, coverageLabel)

        focusedLineIndex = result.newFocusedLineIndex
        if (result.newSelection != null) {
            selection = result.newSelection
        }

        // Silent: don't refocus the textfield — Compose can't preserve focus
        // across the composable reorder anyway. The caller (move-line) sets a
        // gutter selection over the moved range to give a visual indicator.
        requestSilentUpdate()
        notifyChange()
        return result.newRange
    }

    /**
     * Inserts text at the end of the current line.
     * Adds a space before the text if the line doesn't end with whitespace.
     * Internal: Use EditorController.insertAtEndOfCurrentLine() for proper undo handling.
     */
    internal fun insertAtEndOfCurrentLineInternal(textToInsert: String) {
        val line = currentLine ?: return
        val lineText = line.text

        // Add space before if line doesn't end with whitespace and isn't empty
        val prefix = if (lineText.isNotEmpty() && !lineText.last().isWhitespace()) " " else ""
        val newLineText = lineText + prefix + textToInsert

        line.updateFull(newLineText, line.cursorPosition)
        notifyChange()
    }

    // =========================================================================
    // Surgical mutations for directive-driven content rewrites
    //
    // Each helper modifies only the lines that actually change and preserves branchIds on every other line.
    // =========================================================================

    /**
     * Replaces the first line's full text with [newContent], preserving its branchIds.
     *
     * If [newContent] contains newlines, the additional lines are inserted as new
     * `LineState`s right after the first line, pushing existing content down. The newly
     * inserted lines get empty branchIds — they will be allocated fresh ids on save.
     *
     * Use for directive `CONTENT_CHANGED` mutations that update the host note's title /
     * first line from a directive runtime.
     */
    internal fun replaceFirstLineContent(newContent: String) {
        val newLines = newContent.split("\n")
        if (lines.isEmpty()) {
            // Defensive: shouldn't happen because EditorState always starts with a single
            // empty LineState, but seed the editor with the new content if it does.
            // The first new line gets parentId (if known) so save still attaches the
            // parent doc; subsequent lines receive new real branch IDs at creation.
            // the payload is an external tab-bearing representation — parse each
            // line's depth from its leading tabs, strip them (text is tab-free), and
            // re-derive parentBranchId positionally from the parsed depths.
            val firstIds = if (parentId.isNotEmpty()) listOf(parentId) else emptyList()
            val d0 = tabDepth(newLines[0])
            lines.add(LineState(newLines[0].substring(d0), newLines[0].length - d0, firstIds))
            for (i in 1 until newLines.size) {
                val d = tabDepth(newLines[i])
                lines.add(LineState(newLines[i].substring(d), newLines[i].length - d, listOf(
                    BranchId.allocate()
                )))
            }
            reassignParentsFromDepths(newLines.map { tabDepth(it) }, "directive-append")
            notifyChange()
            return
        }
        // Capture existing lines' structural depth BEFORE inserting.
        val preDepths = tabDepthsFromStructure()
        // Mutate line 0 in place — branchIds preserved. Strip any leading tabs.
        val d0 = tabDepth(newLines[0])
        lines[0].updateFull(newLines[0].substring(d0), newLines[0].length - d0)
        // Insert any additional lines from the new content right after line 0.
        val insertedDepths = mutableListOf<Int>()
        for (i in 1 until newLines.size) {
            val d = tabDepth(newLines[i])
            insertedDepths.add(d)
            lines.add(i, LineState(newLines[i].substring(d), newLines[i].length - d, listOf(
                BranchId.allocate()
            )))
        }
        // New depth array: line 0 keeps its depth; the inserted lines (positions 1..n)
        // take their parsed tab depth; original lines 1.. shift after them.
        val newDepths = listOf(preDepths.getOrElse(0) { 0 }) + insertedDepths + preDepths.drop(1)
        reassignParentsFromDepths(newDepths, "directive-append")
        notifyChange()
    }

    /**
     * Appends [content] to the editor as one or more new lines.
     *
     * If [content] contains newlines, each segment becomes its own `LineState`. All
     * appended lines get empty branchIds — they are new content and will be allocated
     * fresh ids on save. Existing lines are not touched.
     *
     * Mirrors the behavior of `userContent + "\n" + content` followed by reload, but
     * without going through the lossy text-matching path.
     */
    internal fun appendContent(content: String) {
        // the appended text is an external tab-bearing payload — parse each
        // line's depth from its leading tabs, strip them (text is tab-free), and
        // attach the pushed lines positionally. Existing lines keep their depth.
        val preDepths = tabDepthsFromStructure()
        val appendedDepths = mutableListOf<Int>()
        val newLines = content.split("\n")
        for (line in newLines) {
            val d = tabDepth(line)
            appendedDepths.add(d)
            lines.add(LineState(line.substring(d), line.length - d, listOf(
                BranchId.allocate()
            )))
        }
        reassignParentsFromDepths(preDepths + appendedDepths, "directive-append")
        notifyChange()
    }

    /**
     * Replaces every occurrence of [oldDirective] with [newDirective] across all lines,
     * modifying each affected line in place. Lines that don't contain [oldDirective] are
     * not touched and keep their `LineState` (and `branchIds`) untouched.
     *
     * Use for directive type-switches (e.g. `{alarm("id")} → {recurringAlarm("recId")}`)
     * and for the redo-of-alarm-create id patch path.
     */
    internal fun replaceDirectiveText(oldDirective: String, newDirective: String) {
        if (oldDirective.isEmpty() || oldDirective == newDirective) return
        var changed = false
        for (line in lines) {
            if (!line.content.contains(oldDirective)) continue
            val newLineContent = line.content.replace(oldDirective, newDirective)
            line.updateContent(newLineContent, line.contentCursorPosition.coerceAtMost(newLineContent.length))
            changed = true
        }
        if (changed) notifyChange()
    }

    /**
     * Initializes the editor from note lines with their associated branchIds.
     * Used when loading a note from Firestore.
     *
     * @param preserveCursor If true, attempts to restore the cursor to the same
     *   line (by noteId) and position. Used for external change reloads where
     *   the user's cursor should stay in place.
     */
    /**
     * Convenience overload that accepts the [NoteLine] list directly.
     *
     * (the flip): reconstruction re-prefixes tabs into `NoteLine.content`
     * for the joined `Note.text`; the editor is tab-free (depth lives in
     * `parentBranchId`), so strip them here and seed each line's structural parent
     * directly from the reconstructed tree's `parentBranchId`.
     */
    @JvmName("initFromNoteLineList")
    internal fun initFromNoteLines(
        noteLines: List<NoteLine>,
        preserveCursor: Boolean,
    ) = initFromNoteLines(
        noteLines.map { nl -> nl.content.trimStart('\t') to (nl.branchId?.let { listOf(it) } ?: emptyList()) },
        preserveCursor,
        parentBranchIds = noteLines.resolvedParentBranchIds(),
    )

    internal fun initFromNoteLines(
        noteLines: List<Pair<String, List<String>>>,
        preserveCursor: Boolean = false,
        parentBranchIds: List<String?>? = null,
    ) {
        // Capture cursor state before clearing
        val prevLineIndex = focusedLineIndex
        val prevBranchId = lines.getOrNull(prevLineIndex)?.branchIds?.firstOrNull()
        val prevCursorPos = lines.getOrNull(prevLineIndex)?.cursorPosition ?: 0

        parentId = noteLines.firstOrNull()?.second?.firstOrNull() ?: ""
        lines.clear()
        // (the flip): text is tab-free; depth comes from `parentBranchId`,
        // seeded directly from the reconstructed tree (the stored `parentId`) when
        // the caller supplies it, rather than round-tripping through tabs. A caller
        // that supplies no parents (plain-text seeds, tests) gets a flat structure.
        noteLines.forEachIndexed { i, (text, branchIds) ->
            lines.add(LineState(text, text.length, branchIds).also {
                it.parentBranchId = parentBranchIds?.getOrNull(i)
            })
        }
        // These lines came from the store, so every id they carry is persisted.
        historyChanges.clear()
        occurrenceReversals.clear()
        savedAttentionTexts = lines.associate { it.effectiveId to it.text }
        attentionSaveVersion++
        savedBranchIds.clear()
        noteLines.forEach { (_, branchIds) -> savedBranchIds.addAll(branchIds) }

        if (preserveCursor && prevBranchId != null) {
            // Find the line with the same noteId
            val restoredIndex = lines.indexOfFirst { it.branchIds.firstOrNull() == prevBranchId }
            if (restoredIndex >= 0) {
                focusedLineIndex = restoredIndex
                lines[restoredIndex].moveCursor(prevCursorPos)
            } else {
                // Line disappeared — find the closest surviving line
                focusedLineIndex = prevLineIndex.coerceAtMost(lines.lastIndex).coerceAtLeast(0)
            }
        } else {
            focusedLineIndex = 0
        }
    }


    internal fun isSavedBranchId(id: String?): Boolean = id != null && savedBranchIds.contains(id)

    /**
     * Mark every id currently on a line as persisted — called after a successful
     * save, when all current lines have just been written. (A line inserted during
     * the async save window is also marked; it re-saves harmlessly next time.)
     */
    internal fun markCurrentLinesSaved() = markLinesSaved(
        lines.associate { it.effectiveId to it.text }, lines.flatMap { it.branchIds },
        historyChanges.toMap(), occurrenceReversals.toMap(),
    )

    /**
     * Record what a save persisted (captured before its await, see EditSession.beginSave): only
     * the history changes and reversals that were in it are consumed, so ones staged while the
     * save was in flight survive for the next save.
     */
    internal fun markLinesSaved(
        lineTexts: Map<String, String>,
        branchIds: List<String>,
        savedHistory: Map<String, org.alkaline.taskbrain.data.HistoryChange>,
        savedReversals: Map<String, org.alkaline.taskbrain.data.LineHistoryEntry>,
    ) {
        savedHistory.forEach { (id, change) -> if (historyChanges[id] === change) historyChanges.remove(id) }
        savedReversals.forEach { (id, entry) -> if (occurrenceReversals[id] === entry) occurrenceReversals.remove(id) }
        savedAttentionTexts = lineTexts
        attentionSaveVersion++
        savedBranchIds.addAll(branchIds)
    }

    /**
     * Removes the empty line at the cursor position if it exists.
     * This cleans up empty lines created by deletion without affecting
     * pre-existing empty lines elsewhere in the document.
     *
     * @param cursorPosition The global character offset where the cursor is after deletion
     */
    private fun removeEmptyLineAtCursor(cursorPosition: Int) {
        if (lines.size <= 1) return

        val (lineIndex, _) = getLineAndLocalOffset(cursorPosition)

        // Don't remove the last line (keep for typing convenience)
        if (lineIndex >= lines.lastIndex) return

        // Only remove if the line at cursor is empty
        if (lines[lineIndex].text.isEmpty()) {
            lines.removeAt(lineIndex)
        }
    }

    internal fun notifyChange() {
        onTextChange?.invoke(text)
    }

    /**
     * Converts the current editor lines to a list of [NoteLine]s ready for save.
     *
     * This is the canonical "build save shape from the editor" function. Save callers
     * should always go through here rather than zipping `text` and
     * `lines.map { it.branchIds }` separately, which is fragile when content and branchIds
     * drift apart.
     *
     * Behavior:
     * - Resolves duplicate branchIds via [resolveBranchIds] (longest-content wins)
     * - Enforces [parentId] as the primary id of line 0
     * - Logs a warning if [parentId] is empty (line 0 will not get its parent id)
     *   or if many non-empty lines have no noteId (likely indicates corruption)
     */
    /**
     * The single save-payload builder for BOTH the main editor and embedded
     * (inline) sessions — do not fork this. [rootIdOverride] lets an inline
     * session pin line 0 to its own note id; the main editor passes null and
     * uses [parentId]. (For an inline session `parentId` already equals the note
     * id, so the override is belt-and-suspenders, but it keeps the session's
     * authoritative id as the source of truth.)
     */
    fun toNoteLines(rootIdOverride: String? = null): List<NoteLine> {
        val rootId = rootIdOverride ?: parentId
        val contentLines = lines.map { it.text }
        val lineBranchIds = lines.map { it.branchIds }
        // (the flip): thread the structural parent (positional index) from
        // the live pointer chain so planSave writes each doc's parent from it.
        val tracked = resolveBranchIds(contentLines, lineBranchIds, structuralParentIndices(lines)).toMutableList()

        if (rootId.isNotEmpty() && tracked.isNotEmpty() && tracked[0].branchId != rootId) {
            tracked[0] = tracked[0].copy(branchId = rootId)
        }

        if (rootId.isEmpty() && tracked.any { it.content.isNotEmpty() }) {
            android.util.Log.w(
                "LineReconciliation",
                "EditorState.toNoteLines: rootId is empty — line[0] will save with no parent id. " +
                    "lines.size=${lines.size}"
            )
        }

        return tracked.map { line -> historyChanges[line.branchId]?.let { line.copy(historyChange = it) } ?: line }
    }

    /**
     * The editor's lines as TAB-BEARING [NoteLine]s (content depth-encoded like
     * reconstruction), for the optimistic post-save push into the store
     * ([NoteStore.pushSavedLines]) so readers see the final `.lines` without the
     * Firestore-echo round-trip. Line 0 is pinned to [rootId] (its own doc id),
     * mirroring [toNoteLines]. Every line carries a real doc id from creation
     * (see [BranchId]), so this normally returns a full list; the null path is a
     * bug safety-net for a line that somehow lost its id.
     *
     * Cross-platform mirror: web EditorState.toSavedLines.
     */
    fun toSavedLines(rootId: String): List<NoteLine>? {
        if (lines.any { it.branchIds.firstOrNull().isNullOrEmpty() }) return null
        val levels = tabDepthsFromStructure()
        return lines.mapIndexed { i, l ->
            NoteLine(
                "\t".repeat(levels[i]) + l.text,
                if (i == 0) rootId else l.branchIds.first(),
                parentBranchId = l.parentBranchId,
            )
        }
    }
}

/**
 * Creates and remembers an EditorState.
 */
@Composable
fun rememberEditorState(): EditorState {
    return remember { EditorState() }
}
