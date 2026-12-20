package org.alkaline.taskbrain.ui.currentnote.move

import org.alkaline.taskbrain.ui.currentnote.structuralIndentLevels
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.move.MoveTargetFinder.findMoveDownTarget
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelection
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionCoordinates
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.alkaline.taskbrain.data.LinePrefixes

/**
 * Utility functions for finding move targets when reordering lines.
 * These are pure functions that determine where lines can be moved to.
 */
object MoveTargetFinder {

    /**
     * Finds the target position for moving a range up.
     * Returns null if at document boundary.
     */
    fun findMoveUpTarget(
        lines: List<LineState>,
        lineRange: IntRange,
        hiddenIndices: Set<Int> = emptySet()
    ): Int? {
        val levels = structuralIndentLevels(lines)
        if (lineRange.first <= 0) return null
        val firstIndent = levels.getOrElse(lineRange.first) { 0 }
        var target = lineRange.first - 1

        // Skip hidden lines and deeper lines (children of a previous group)
        while (target > 0 && (hiddenIndices.contains(target) || levels.getOrElse(target) { 0 } > firstIndent)) {
            target--
        }
        // If target itself is hidden, no valid move
        if (hiddenIndices.contains(target)) return null

        // Also skip past any contiguous hidden block immediately above the target.
        // Completed items are sorted to the bottom of their section, so they sit
        // between the visible lines and the section separator. The hidden block
        // and the separator should be treated as one unit for move purposes.
        // Only skip if the block's shallowest indent <= the target's indent
        // (don't jump across indent boundaries).
        val targetIndent = levels.getOrElse(target) { 0 }
        var probe = target
        var shallowest = Int.MAX_VALUE
        while (probe > 0 && hiddenIndices.contains(probe - 1)) {
            probe--
            shallowest = minOf(shallowest, levels.getOrElse(probe) { 0 })
        }
        if (shallowest <= targetIndent || shallowest <= firstIndent) {
            target = probe
        }

        return target
    }

    /**
     * Finds the target position for moving a range down.
     * Returns null if at document boundary.
     */
    fun findMoveDownTarget(
        lines: List<LineState>,
        lineRange: IntRange,
        hiddenIndices: Set<Int> = emptySet()
    ): Int? {
        val levels = structuralIndentLevels(lines)
        // Find first non-hidden line after the range
        var target = lineRange.last + 1
        while (target <= lines.lastIndex && hiddenIndices.contains(target)) {
            target++
        }
        if (target > lines.lastIndex) return null

        val firstIndent = levels.getOrElse(lineRange.first) { 0 }
        val targetIndent = levels.getOrElse(target) { 0 }

        // Expand through the target's logical block (deeper-indented children) only
        // when the target is a sibling (same indent) or deeper. When the target is
        // shallower than the mover, the mover slots in right after the target —
        // symmetric with move-up, which doesn't expand blocks either.
        if (targetIndent >= firstIndent) {
            while (target < lines.lastIndex) {
                val next = target + 1
                if (levels.getOrElse(next) { 0 } > targetIndent) {
                    target++
                } else {
                    break
                }
            }
        }
        // Target position is after the block
        return target + 1
    }

    /**
     * Gets the move target for the current state.
     * Handles both selection and no-selection cases, including the special case
     * where selected lines span different indent levels.
     */
    fun getMoveTarget(
        lines: List<LineState>,
        hasSelection: Boolean,
        selection: EditorSelection,
        focusedLineIndex: Int,
        moveUp: Boolean,
        hiddenIndices: Set<Int> = emptySet()
    ): Int? {
        val levels = structuralIndentLevels(lines)
        val range = if (hasSelection) {
            SelectionCoordinates.getSelectedLineRange(lines, selection, focusedLineIndex)
        } else {
            IndentationUtils.getLogicalBlock(lines, focusedLineIndex)
        }

        if (hasSelection) {
            // Check if first selected line is the shallowest
            val shallowest = range.minOfOrNull { levels.getOrElse(it) { 0 } } ?: 0
            val firstIndent = levels.getOrElse(range.first) { 0 }
            if (firstIndent > shallowest) {
                // First line isn't shallowest - move one line only
                return if (moveUp) {
                    if (range.first > 0) range.first - 1 else null
                } else {
                    if (range.last < lines.lastIndex) range.last + 2 else null
                }
            }
        }
        return if (moveUp) findMoveUpTarget(lines, range, hiddenIndices) else findMoveDownTarget(lines, range, hiddenIndices)
    }

    /**
     * Checks if moving with the current selection would break parent-child relationships.
     * Returns true when:
     * 1. Selection excludes children of the first selected line (orphaning children below)
     * 2. First selected line isn't the shallowest in selection (selecting children without parent)
     */
    fun wouldOrphanChildren(
        lines: List<LineState>,
        hasSelection: Boolean,
        selection: EditorSelection,
        focusedLineIndex: Int
    ): Boolean {
        val levels = structuralIndentLevels(lines)
        if (!hasSelection) return false
        val selectedRange = SelectionCoordinates.getSelectedLineRange(lines, selection, focusedLineIndex)

        // Check if first line isn't the shallowest (selecting children without their context)
        val shallowest = selectedRange.minOfOrNull { levels.getOrElse(it) { 0 } } ?: 0
        val firstIndent = levels.getOrElse(selectedRange.first) { 0 }
        if (firstIndent > shallowest) {
            return true
        }

        // Check if selection excludes children of the first line
        val logicalBlock = IndentationUtils.getLogicalBlock(lines, selectedRange.first)
        return selectedRange.last < logicalBlock.last
    }

    /**
     * Recycle line classification — mirrors the web `lineRecycleState`.
     * - CHECKED / CANCELLED / IMPLIED: ☑ / ⊘ / ▣ prefix; all closed states, so
     *   recycle is disabled (sortCompletedToBottom handles closed lines).
     * - UNCHECKED: ☐ prefix; primary recycle target.
     * - EMPTY: zero-length text; terminates any same-state run.
     * - PLAIN: anything else; still recyclable among other plain siblings.
     */
    enum class RecycleState { UNCHECKED, CHECKED, CANCELLED, IMPLIED, PLAIN, EMPTY }

    fun lineRecycleState(text: String): RecycleState {
        if (text.isEmpty()) return RecycleState.EMPTY
        val afterTabs = text.trimStart('\t')
        if (afterTabs.startsWith(LinePrefixes.CHECKBOX_UNCHECKED)) return RecycleState.UNCHECKED
        if (afterTabs.startsWith(LinePrefixes.CHECKBOX_CHECKED)) return RecycleState.CHECKED
        if (afterTabs.startsWith(LinePrefixes.CHECKBOX_CANCELLED)) return RecycleState.CANCELLED
        if (afterTabs.startsWith(LinePrefixes.CHECKBOX_IMPLIED)) return RecycleState.IMPLIED
        return RecycleState.PLAIN
    }

    /** Closed source states are non-recyclable (sortCompletedToBottom owns them). */
    private fun RecycleState.isNonRecyclableSource(): Boolean =
        this == RecycleState.CHECKED || this == RecycleState.CANCELLED ||
            this == RecycleState.IMPLIED || this == RecycleState.EMPTY

    /**
     * Finds the insertion target for recycling [sourceRange] — walks forward past
     * each contiguous same-indent, same-state sibling (skipping that sibling's
     * full subtree, mirroring [findMoveDownTarget]'s block expansion). Stops at
     * the first sibling with a different state, different indent, empty, or
     * end-of-document. Returns null when nothing to leapfrog.
     *
     * Caller must have validated that the source range itself is eligible. See
     * [getRecycleTarget].
     */
    fun findRecycleTarget(
        lines: List<LineState>,
        sourceRange: IntRange
    ): Int? {
        val levels = structuralIndentLevels(lines)
        if (sourceRange.first < 0 || sourceRange.last >= lines.size || sourceRange.first > sourceRange.last) return null
        val sourceIndent = levels.getOrElse(sourceRange.first) { 0 }
        val sourceState = lineRecycleState(lines[sourceRange.first].text)
        if (sourceState.isNonRecyclableSource()) return null

        var target = sourceRange.last + 1
        while (target < lines.size) {
            val indent = levels.getOrElse(target) { 0 }
            if (indent != sourceIndent) break
            val state = lineRecycleState(lines[target].text)
            if (state != sourceState) break
            // Eligible sibling — leapfrog its full subtree.
            target++
            while (target < lines.size && levels.getOrElse(target) { 0 } > sourceIndent) {
                target++
            }
        }

        if (target == sourceRange.last + 1) return null
        return target
    }

    data class RecyclePlan(val sourceRange: IntRange, val target: Int)

    /**
     * Validates the current focus/selection and returns the recycle plan
     * (source range + insertion target), or null when recycle should be
     * disabled. Single source of truth for both enablement and execution —
     * returning the range avoids the controller having to recompute it
     * before calling `moveLinesInternal`.
     */
    fun getRecyclePlan(
        lines: List<LineState>,
        hasSelection: Boolean,
        selection: EditorSelection,
        focusedLineIndex: Int
    ): RecyclePlan? {
        val levels = structuralIndentLevels(lines)
        val sourceRange: IntRange = if (hasSelection) {
            if (wouldOrphanChildren(lines, hasSelection, selection, focusedLineIndex)) return null
            SelectionCoordinates.getSelectedLineRange(lines, selection, focusedLineIndex)
        } else {
            IndentationUtils.getLogicalBlock(lines, focusedLineIndex)
        }
        if (sourceRange.first < 0 || sourceRange.last >= lines.size) return null

        val sourceIndent = levels.getOrElse(sourceRange.first) { 0 }
        val sourceState = lineRecycleState(lines[sourceRange.first].text)
        if (sourceState.isNonRecyclableSource()) return null

        for (i in sourceRange) {
            if (levels.getOrElse(i) { 0 } != sourceIndent) continue
            if (lineRecycleState(lines[i].text) != sourceState) return null
        }

        val target = findRecycleTarget(lines, sourceRange) ?: return null
        return RecyclePlan(sourceRange, target)
    }
}
