package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.MismatchSource
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.StoredParent
import org.alkaline.taskbrain.data.StructuralCoverageStore
import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.alkaline.taskbrain.data.compareStoredHierarchyToTabs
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
        val (selStart, selEnd) = getEffectiveSelectionRange(fullText)
        val (startLineIdx, startLocalOffset) = getLineAndLocalOffset(selStart)
        val (endLineIdx, endLocalOffset) = getLineAndLocalOffset(selEnd)

        val structuralByLine = captureStructuralDepthsExcluding(startLineIdx, endLineIdx)
        removeSelectedRange(startLineIdx, startLocalOffset, endLineIdx, endLocalOffset)
        reassignParentsAfterBoundaryEdit(structuralByLine)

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
        // Phase 6: snapshot untouched lines' structural depth before mutating; the
        // affected range (deletion span, or the split line when there's no
        // selection) is excluded so its resulting lines take their tab depth.
        val anchorLineIdx: Int
        val anchorLocalOffset: Int
        val structuralByLine: java.util.IdentityHashMap<LineState, Int>
        if (hasSelection) {
            val fullText = text
            val (selStart, selEnd) = getEffectiveSelectionRange(fullText)
            val (startLineIdx, startLocalOffset) = getLineAndLocalOffset(selStart)
            val (endLineIdx, endLocalOffset) = getLineAndLocalOffset(selEnd)
            structuralByLine = captureStructuralDepthsExcluding(startLineIdx, endLineIdx)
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
            structuralByLine = captureStructuralDepthsExcluding(anchorLineIdx, anchorLineIdx)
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

        reassignParentsAfterBoundaryEdit(structuralByLine)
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

        // Middle replacement lines are new content — stamp SURGICAL sentinels so
        // the save layer can attribute fresh-doc allocations to this path.
        var insertAt = lineIdx + 1
        for (i in 1 until replacementLines.size - 1) {
            lines.add(insertAt, LineState(
                replacementLines[i], replacementLines[i].length,
                listOf(BranchIdSentinel.new(BranchIdSentinel.Origin.SURGICAL)),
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
            listOf(BranchIdSentinel.new(BranchIdSentinel.Origin.SURGICAL)),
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
    internal fun tabDepthsFromStructure(): List<Int> =
        structuralDepths(lines).mapIndexed { i, d -> if (i == 0) 0 else (d - 1).coerceAtLeast(0) }

    /**
     * Phase 6: after a structural edit has mutated [lines], reassign every line's
     * `parentBranchId` positionally from [newDepths] -- the post-edit tab-convention
     * depth of each line, aligned index-for-index to the new [lines]. The caller
     * computes [newDepths] flip-safely from the pre-edit structural depths
     * ([tabDepthsFromStructure]) +/- the op's splice/permutation, so no site reads
     * tabs. [deriveParentsFromDepths] is the shared positional arbiter, so pointer
     * maintenance can never drift from the tab derivation the oracle checks.
     *
     * Cross-platform mirror: web/src/editor/EditorState.ts.
     */
    internal fun reassignParentsFromDepths(newDepths: List<Int>, coverageLabel: String? = null) {
        val parents = deriveParentsFromDepths(lines, newDepths)
        lines.forEachIndexed { i, l ->
            if (l.parentBranchId != parents[i]) l.parentBranchId = parents[i]
        }
        // Phase 6 coverage: single choke every pointer-op reparent flows through,
        // so labelling it here records which op ran without the callers needing
        // the store. Gated on the same flag as the oracle (debug only).
        if (coverageLabel != null && isStructuralParentOracleLoggingEnabled()) {
            StructuralCoverageStore.record(coverageLabel, parentId)
        }
    }

    /**
     * Phase 6: re-derive `parentBranchId` from the current tab layout. Reserved
     * for text→structure boundaries (paste, agent-rewrite, directive append,
     * undo-restore) where the payload carries its own indentation. Retained lines'
     * tab depth equals their structural depth during dual-write, so the result
     * stays oracle-consistent.
     *
     * Cross-platform mirror: web/src/editor/EditorState.ts.
     */
    internal fun reassignParentsFromTabs(coverageLabel: String? = null) {
        reassignParentsFromDepths(lines.map { tabDepth(it.text) }, coverageLabel)
    }

    /**
     * Phase 6: snapshot each UNTOUCHED line's structural depth (keyed by instance
     * identity), for lines outside the affected range `[excludeFrom, excludeTo]`
     * of a text-boundary edit. Capture BEFORE mutating. The boundary/new lines are
     * excluded so [reassignParentsAfterBoundaryEdit] falls back to their resulting
     * tab depth (paste/replace is a legitimate tab→structure boundary).
     */
    private fun captureStructuralDepthsExcluding(
        excludeFrom: Int,
        excludeTo: Int,
    ): java.util.IdentityHashMap<LineState, Int> {
        val preDepths = tabDepthsFromStructure()
        val map = java.util.IdentityHashMap<LineState, Int>()
        lines.forEachIndexed { i, l -> if (i < excludeFrom || i > excludeTo) map[l] = preDepths[i] }
        return map
    }

    /** Phase 6: after a text-boundary edit, reassign parents — untouched survivors
     *  keep structural depth (from [structuralByLine]); boundary/new lines take
     *  their resulting leading-tab depth. Re-derives positionally so any line
     *  below the edited range reattaches to its new nearest-shallower neighbour. */
    private fun reassignParentsAfterBoundaryEdit(
        structuralByLine: java.util.IdentityHashMap<LineState, Int>,
    ) {
        reassignParentsFromDepths(
            lines.map { l -> structuralByLine[l] ?: tabDepth(l.text) },
            "surgical-edit",
        )
    }

    internal fun indentInternal(hiddenIndices: Set<Int> = emptySet()) {
        val linesToIndent = getSelectedLineIndices(hiddenIndices)
        if (!canIndentLines(linesToIndent)) return

        val hadSelection = hasSelection
        val oldSelStart = selection.start
        val oldSelEnd = selection.end
        // Capture endpoint line/column on the ORIGINAL text (before the tabs are
        // added below) so the post-mutation selection adjustment maps correctly.
        val (startLine, startLocal) = getLineAndLocalOffset(oldSelStart)
        val (endLine, endLocal) = getLineAndLocalOffset(oldSelEnd)

        // Structural reparent: bump each selected line's depth and re-derive parents
        // positionally. Seed from the ACTUAL text tabs (not tabDepthsFromStructure):
        // the dual-write mutates text below, so basing depth on the pointer chain
        // drifts whenever the two diverge by a gap (a line's text carries more tabs
        // than its structural depth — e.g. a child left behind when its parent
        // unindents). Text-basis keeps the reassigned pointers matching what the
        // oracle reads. At the flip this switches back to the pointer chain (no tabs,
        // no gaps). deriveParentsFromDepths is the same algorithm the tabs feed.
        val newDepths = lines.map { tabDepth(it.text) }.toMutableList()
        linesToIndent.forEach { newDepths[it] = newDepths[it] + 1 }
        reassignParentsFromDepths(newDepths, "indent")

        // Dual-write the tab representation (retired at the flip).
        linesToIndent.forEach { lineIndex ->
            lines.getOrNull(lineIndex)?.indent()
        }

        // Adjust selection to account for added tabs. A tab added at a line's
        // start shifts an endpoint right only if it lands STRICTLY before it —
        // i.e. the line is before the endpoint's line, or it's the same line and
        // the endpoint is past column 0. A column-0 endpoint (a whole-line
        // selection boundary) keeps its position, so the selection neither leaks
        // onto the previous line nor drops the new tab.
        if (hadSelection) {
            val tabsBeforeStart = linesToIndent.count { it < startLine || (it == startLine && startLocal > 0) }
            val tabsBeforeEnd = linesToIndent.count { it < endLine || (it == endLine && endLocal > 0) }

            selection = EditorSelection(
                oldSelStart + tabsBeforeStart,
                oldSelEnd + tabsBeforeEnd
            )
        }

        requestFocusUpdate()
        notifyChange()
    }

    internal fun unindentInternal(hiddenIndices: Set<Int> = emptySet()) {
        val linesToUnindent = getSelectedLineIndices(hiddenIndices)
        val hadSelection = hasSelection
        val oldSelStart = selection.start
        val oldSelEnd = selection.end
        val (startLine, startLocal) = if (hadSelection) getLineAndLocalOffset(oldSelStart) else (0 to 0)
        val (endLine, endLocal) = if (hadSelection) getLineAndLocalOffset(oldSelEnd) else (0 to 0)

        // Structural reparent: drop each selected line's depth by one (lines already
        // at depth 0 are unaffected) and re-derive parents positionally, mirroring
        // the tab derivation the oracle checks against.
        // NOTE: do NOT skip this when every selected leading-tab depth is 0 -- the
        // root line is pinned to depth 0 even when its text carries a leading tab, so
        // `unindent()` below can still have real work to do.
        //
        // Seed from the ACTUAL text tabs (not tabDepthsFromStructure): the dual-write
        // mutates text below, so basing depth on the pointer chain drifts whenever a
        // gap makes the two diverge (see indentInternal). Text-basis keeps pointers
        // matching what the oracle reads; switches to the pointer chain at the flip.
        val newDepths = lines.map { tabDepth(it.text) }.toMutableList()
        linesToUnindent.forEach { newDepths[it] = (newDepths[it] - 1).coerceAtLeast(0) }
        reassignParentsFromDepths(newDepths, "unindent")

        // Track which lines actually unindented
        val unindentedLines = mutableListOf<Int>()
        linesToUnindent.forEach { lineIndex ->
            if (lines.getOrNull(lineIndex)?.unindent() == true) {
                unindentedLines.add(lineIndex)
            }
        }

        if (unindentedLines.isNotEmpty()) {
            // Adjust selection to account for removed tabs. A tab removed at a
            // line's start shifts an endpoint left only if it was STRICTLY before
            // it — the line is before the endpoint's line, or the same line with
            // the endpoint past column 0. A column-0 endpoint (a whole-line
            // selection boundary) keeps its position, so the selection doesn't
            // creep back over the previous line's newline.
            if (hadSelection) {
                val tabsRemovedBeforeStart = unindentedLines.count { it < startLine || (it == startLine && startLocal > 0) }
                val tabsRemovedBeforeEnd = unindentedLines.count { it < endLine || (it == endLine && endLocal > 0) }

                selection = EditorSelection(
                    (oldSelStart - tabsRemovedBeforeStart).coerceAtLeast(0),
                    (oldSelEnd - tabsRemovedBeforeEnd).coerceAtLeast(0)
                )
            }

            requestFocusUpdate()
            notifyChange()
        }
    }

    /**
     * Whether [indentInternal] would change anything for [linesToIndent].
     *
     * Decision #1 (Phase 6): a line indents only under an existing CONTENT-BEARING
     * previous sibling with the same parent. If the block's first line has none,
     * indent is a no-op (no tab, no reparent).
     *
     * SAFETY (dual-write): reads the AUTHORITATIVE tab derivation (not the stored
     * `parentBranchId`) so a drifted pointer can't silently drop a real indent or
     * fabricate a spurious one — pinned by StructuralScaffoldingInertnessTest.
     * Shared by [indentInternal] and the command-bar enablement so they can't drift.
     */
    private fun canIndentLines(linesToIndent: List<Int>): Boolean {
        if (linesToIndent.isEmpty()) return false
        val top = linesToIndent.first()
        val tabParents = deriveParentBranchIds(lines)
        val topParent = tabParents[top]
        return (0 until top).any { i ->
            tabParents[i] == topParent && tabDepth(lines[i].text) < lines[i].text.length
        }
    }

    /** Whether the indent command would change indentation (for command-bar enablement). */
    internal fun canIndent(hiddenIndices: Set<Int> = emptySet()): Boolean =
        canIndentLines(getSelectedLineIndices(hiddenIndices))

    /** Whether the unindent command would remove a tab from any selected line. */
    internal fun canUnindent(hiddenIndices: Set<Int> = emptySet()): Boolean =
        getSelectedLineIndices(hiddenIndices).any { lines.getOrNull(it)?.text?.startsWith("\t") == true }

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

        data class LineDelta(val lineIndex: Int, val delta: Int)
        val deltas = mutableListOf<LineDelta>()
        for (lineIndex in lineIndices) {
            val line = lines.getOrNull(lineIndex) ?: continue
            val lenBefore = line.text.length
            toggle(line)
            deltas.add(LineDelta(lineIndex, line.text.length - lenBefore))
        }

        if (hadSelection) {
            val (startLine, _) = getLineAndLocalOffset(oldSelStart)
            val (endLine, _) = getLineAndLocalOffset(oldSelEnd)
            var startAdjust = 0
            var endAdjust = 0
            for ((lineIndex, delta) in deltas) {
                if (lineIndex <= startLine) startAdjust += delta
                if (lineIndex <= endLine) endAdjust += delta
            }
            selection = EditorSelection(
                maxOf(0, oldSelStart + startAdjust),
                maxOf(0, oldSelEnd + endAdjust)
            )
        }

        requestFocusUpdate()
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

        // Rearrange the existing LineState instances rather than rebuilding the
        // list with new instances. Cheap, and avoids the noteId-bookkeeping
        // round-trip we'd otherwise need on every move.
        val moveCount = sourceRange.last - sourceRange.first + 1
        val movedItems = (0 until moveCount).map { lines[sourceRange.first + it] }
        repeat(moveCount) { lines.removeAt(sourceRange.first) }
        val adjustedTarget = if (targetIndex > sourceRange.first) targetIndex - moveCount else targetIndex
        movedItems.forEachIndexed { i, item ->
            lines.add(adjustedTarget + i, item)
        }

        // Re-derive parentBranchId from the destination text layout (decision F:
        // recompute parent from destination). Each instance carried its own tabs
        // through the reorder, so the resulting tab layout IS the new structure --
        // seed from it rather than pre-move structural depths, which diverge from
        // the text across a gap and drift the pointers (see indentInternal).
        reassignParentsFromTabs(coverageLabel)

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
    // These are the safe replacement for `editorState.text.replace(...) → updateFromText(...)`,
    // which used to round-trip the entire editor through lossy text matching. Each helper
    // modifies only the lines that actually change and preserves branchIds on every other line.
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
            // parent doc; subsequent lines get DIRECTIVE sentinels (allocated fresh on save).
            val firstIds = if (parentId.isNotEmpty()) listOf(parentId) else emptyList()
            lines.add(LineState(newLines[0], newLines[0].length, firstIds))
            for (i in 1 until newLines.size) {
                lines.add(LineState(newLines[i], newLines[i].length, listOf(
                    BranchIdSentinel.new(BranchIdSentinel.Origin.DIRECTIVE)
                )))
            }
            // Phase 6: directive rewrite is a text→structure boundary.
            reassignParentsFromTabs("directive-append")
            notifyChange()
            return
        }
        // Mutate line 0 in place — branchIds preserved.
        lines[0].updateFull(newLines[0], newLines[0].length)
        // Insert any additional lines from the new content right after line 0.
        for (i in 1 until newLines.size) {
            lines.add(i, LineState(newLines[i], newLines[i].length, listOf(
                BranchIdSentinel.new(BranchIdSentinel.Origin.DIRECTIVE)
            )))
        }
        // Phase 6: directive rewrite is a text→structure boundary.
        reassignParentsFromTabs("directive-append")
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
        val newLines = content.split("\n")
        for (line in newLines) {
            lines.add(LineState(line, line.length, listOf(
                BranchIdSentinel.new(BranchIdSentinel.Origin.DIRECTIVE)
            )))
        }
        // Phase 6: directive append is a text→structure boundary — the appended
        // text carries its own tabs; re-derive parentBranchId positionally.
        reassignParentsFromTabs("directive-append")
        notifyChange()
    }

    /**
     * Replaces every occurrence of [oldDirective] with [newDirective] across all lines,
     * modifying each affected line in place. Lines that don't contain [oldDirective] are
     * not touched and keep their `LineState` (and `branchIds`) untouched.
     *
     * Use for directive type-switches (e.g. `[alarm("id")] → [recurringAlarm("recId")]`)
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
    /** Convenience overload that accepts the [NoteLine] list directly. */
    @JvmName("initFromNoteLineList")
    internal fun initFromNoteLines(
        noteLines: List<NoteLine>,
        preserveCursor: Boolean,
    ) = initFromNoteLines(
        noteLines.map { nl -> nl.content to (nl.branchId?.let { listOf(it) } ?: emptyList()) },
        preserveCursor,
    )

    internal fun initFromNoteLines(
        noteLines: List<Pair<String, List<String>>>,
        preserveCursor: Boolean = false,
    ) {
        // Capture cursor state before clearing
        val prevLineIndex = focusedLineIndex
        val prevBranchId = lines.getOrNull(prevLineIndex)?.branchIds?.firstOrNull()
        val prevCursorPos = lines.getOrNull(prevLineIndex)?.cursorPosition ?: 0

        parentId = noteLines.firstOrNull()?.second?.firstOrNull() ?: ""
        lines.clear()
        noteLines.forEach { (text, branchIds) ->
            lines.add(LineState(text, text.length, branchIds))
        }
        // Phase 6: seed structural parent pointers from the loaded tab depth.
        // (Scaffold gate 1 — populated here but not yet read; tabs remain the
        // live representation until the render/save flip.)
        reassignParentsFromTabs("load-seed")
        verifyStoredHierarchyAgainstTabs()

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

    /**
     * Replaces sentinel head ids with their newly-allocated real ids, looked
     * up by sentinel id rather than by line index. Robust to mid-save edits
     * that insert / delete / reorder lines between save-prepare and apply.
     * See `docs/line-id-stability-catalog.md` Gap B (D6) and the web twin
     * `EditorState.replaceSentinelIds`.
     */
    internal fun replaceSentinelIds(sentinelToReal: Map<String, String>) {
        if (sentinelToReal.isEmpty()) return
        for (line in lines) {
            val head = line.branchIds.firstOrNull() ?: continue
            val realId = sentinelToReal[head] ?: continue
            line.branchIds = listOf(realId)
        }
        // Phase 6: a child's parentBranchId references its parent's head — remap
        // any that pointed at a now-renamed sentinel so pointers stay consistent.
        for (line in lines) {
            val parent = line.parentBranchId ?: continue
            val realId = sentinelToReal[parent] ?: continue
            line.parentBranchId = realId
        }
        // `focusedLineId` is long-lived; if it was a sentinel just allocated a real
        // id, follow it so focus doesn't silently jump after the first save.
        sentinelToReal[focusedLineId]?.let { focusedLineId = it }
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

    /**
     * Phase 6 verification (diagnostic only, read-only, never throws).
     *
     * Because the seed above derives pointers *from* tabs, the dual-write oracle
     * compares the tab derivation against itself here and can never fail. The one
     * genuinely independent source is the hierarchy stored in Firestore
     * (`NoteBranch.parentId`) -- which is also what the editor will read after the
     * flip. Comparing them on every note load answers the real question: *would
     * switching readers to the structural pointer change the tree we persist?*
     *
     * A hit means the stored tree and the rendered tabs disagree for this note --
     * e.g. a branch parented onto an empty line, which the tab derivation refuses
     * to reproduce. That is a flip blocker for that note, not a live-data bug:
     * tabs remain authoritative until the flip.
     */
    private fun verifyStoredHierarchyAgainstTabs() {
        if (!isStructuralParentOracleLoggingEnabled()) return
        try {
            // Coverage: count every run (not just hits) so the soak shows how many
            // distinct notes actually got the stored-vs-tab check — the breadth
            // that gates the flip.
            StructuralCoverageStore.record("stored-check", parentId)
            // Compare the two STORED representations of this note against each other:
            // the `children`-derived tree (reconstructLinesFromCache) vs each branch's
            // stored `parentId`. Both come from settled raw branches. Deliberately NOT
            // the editor's live `lines`, which can reflect an optimistic edit whose save
            // hasn't synced yet — that produced a ~1s transient false positive (stored
            // parentId lags the just-unindented editor). Gate on isLoaded so a mid-load
            // partial tree doesn't reconstruct a spuriously-healed result.
            if (!NoteStore.isLoaded()) return
            val cached = NoteStore.reconstructLinesFromCache(parentId) ?: return
            val cachedLines = cached.map { nl -> LineState(nl.content, nl.content.length, listOf(nl.branchId)) }
            val mismatches = compareStoredHierarchyToTabs(cachedLines) { branchId ->
                val branch = NoteStore.getBranch(branchId)
                if (branch == null) StoredParent.NotLoaded else StoredParent.Known(branch.parentId)
            }
            if (mismatches.isEmpty()) return
            StructuralMismatchStore.record(
                parentId,
                mismatches.map { m ->
                    org.alkaline.taskbrain.data.StructuralViolation(
                        index = m.index,
                        text = lines.getOrNull(m.index)?.text ?: "",
                        expected = m.tabParentId,
                        actual = m.storedParentId,
                    )
                },
                MismatchSource.STORED,
            )
        } catch (e: Exception) {
            android.util.Log.e(
                "structural-parent-oracle",
                "stored-hierarchy check failed (ignored)",
                e,
            )
        }
    }

    internal fun notifyChange() {
        // Phase 6 dual-write oracle. Tests enable the throwing variant (fail fast);
        // debug builds enable the log-only variant (real-data diagnostic that never
        // crashes an in-progress edit — tabs are still authoritative).
        // SAFETY: diagnostics must never prevent the app from learning about an
        // edit. `onTextChange` is what marks the note dirty and schedules the
        // save -- if a diagnostic threw before it, the user's edit would be
        // silently lost. The `finally` guarantees the notification always fires;
        // the throwing oracle (tests only) still propagates, just after the app
        // has been told.
        try {
            if (isStructuralParentOracleEnabled()) {
                assertParentBranchIdsConsistent(lines)
            } else if (isStructuralParentOracleLoggingEnabled()) {
                // The real-data diagnostic runs on live edits: contain it
                // completely so a bug in violation-finding or persistence can't
                // disturb the editor.
                try {
                    // Coverage: count every run so the soak shows the pointer
                    // check is live and how many distinct notes were edited.
                    StructuralCoverageStore.record("pointer-check", parentId)
                    val violations = findParentBranchIdViolations(lines)
                    if (violations.isNotEmpty()) {
                        StructuralMismatchStore.record(
                            parentId,
                            violations,
                            MismatchSource.POINTER,
                        )
                    }
                } catch (e: Exception) {
                    android.util.Log.e(
                        "structural-parent-oracle",
                        "diagnostic failed (ignored)",
                        e,
                    )
                }
            }
        } finally {
            onTextChange?.invoke(text)
        }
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
    fun toNoteLines(): List<NoteLine> {
        val contentLines = lines.map { it.text }
        val lineBranchIds = lines.map { it.branchIds }
        // Phase 6 flip plumbing: thread the structural parent (positional index)
        // from the live pointer chain so planSave can cross-check it against the
        // tab derivation and (for whitelisted notes) write from it.
        val tracked = resolveBranchIds(contentLines, lineBranchIds, structuralParentIndices(lines)).toMutableList()

        if (parentId.isNotEmpty() && tracked.isNotEmpty() && tracked[0].branchId != parentId) {
            tracked[0] = tracked[0].copy(branchId = parentId)
        }

        if (parentId.isEmpty() && tracked.any { it.content.isNotEmpty() }) {
            android.util.Log.w(
                "LineReconciliation",
                "EditorState.toNoteLines: parentId is empty — line[0] will save with no parent id. " +
                    "lines.size=${lines.size}"
            )
        }

        return tracked
    }
}

/**
 * Creates and remembers an EditorState.
 */
@Composable
fun rememberEditorState(): EditorState {
    return remember { EditorState() }
}
