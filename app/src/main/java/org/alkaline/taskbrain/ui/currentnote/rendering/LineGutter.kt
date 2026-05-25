package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.onceAwareKey
import org.alkaline.taskbrain.ui.currentnote.EditorConfig
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo

// Layout constants for directive edit row gaps
private val DirectiveEditRowGapHeightFallback = 40.dp  // Fallback if no measured height available
/** Y-movement threshold (px) for distinguishing tap from drag within a single parent line. */
private const val GUTTER_DRAG_THRESHOLD_PX = 20f

// =============================================================================
// Gutter Gesture Handling
// =============================================================================

/**
 * Callbacks for gutter gesture events.
 */
internal class GutterGestureCallbacks(
    val onLineSelected: (lineIndex: Int, yPosition: Float) -> Unit,
    val onLineDragStart: (lineIndex: Int, yPosition: Float) -> Unit,
    val onLineDragUpdate: (lineIndex: Int, yPosition: Float) -> Unit,
    val onLineDragEnd: () -> Unit
)

/**
 * Tracks state for a gutter drag gesture.
 */
private class GutterGestureTracker(
    private val startLineIndex: Int,
    private val startY: Float,
    private val callbacks: GutterGestureCallbacks
) {
    private var isDragging = false
    private var currentLineIndex = startLineIndex
    private var currentY = startY

    fun start() {
        callbacks.onLineDragStart(startLineIndex, startY)
    }

    fun onLineChanged(newLineIndex: Int, y: Float) {
        currentY = y
        if (newLineIndex != currentLineIndex) {
            isDragging = true
            currentLineIndex = newLineIndex
            callbacks.onLineDragUpdate(currentLineIndex, y)
        } else {
            // Same parent line — still fire update for view-line sub-resolution.
            // Only set isDragging if significant Y movement (preserves tap detection).
            val yDelta = kotlin.math.abs(y - startY)
            if (yDelta > GUTTER_DRAG_THRESHOLD_PX) isDragging = true
            callbacks.onLineDragUpdate(currentLineIndex, y)
        }
    }

    fun complete() {
        if (!isDragging) {
            callbacks.onLineSelected(startLineIndex, startY)
        }
        callbacks.onLineDragEnd()
    }
}

/**
 * Data needed to compute gutter layouts on-demand during gesture handling.
 */
private class GutterLayoutData(
    val lineCount: Int,
    val lineLayouts: List<LineLayoutInfo>,
    val state: EditorState,
    val hiddenIndices: Set<Int>,
    val directiveResults: Map<String, DirectiveResult>,
    val directiveEditHeights: Map<String, Int>,
    val defaultLineHeight: Float,
    val fallbackGapHeight: Float
) {
    fun computeLayouts(): List<GutterLineLayout> =
        computeGutterLineLayouts(lineCount, lineLayouts, state, hiddenIndices, directiveResults, directiveEditHeights, defaultLineHeight, fallbackGapHeight)
}

/**
 * Modifier that handles gutter tap and drag gestures using gutter-specific layout tracking.
 * Restarts when line count or directive heights change to ensure fresh layout data.
 * Layouts are computed on-demand during gesture handling.
 */
private fun Modifier.gutterPointerInputWithLayouts(
    layoutData: GutterLayoutData,
    directiveEditHeights: Map<String, Int>,
    callbacks: GutterGestureCallbacks
): Modifier = this.pointerInput(layoutData.lineCount, directiveEditHeights.keys.toSet(), directiveEditHeights.values.toList()) {
    awaitEachGesture {
        // Compute layouts at gesture start to get current state
        val layouts = layoutData.computeLayouts()
        val tracker = awaitGutterGestureStartWithLayouts(layouts, layoutData.lineCount, layoutData.defaultLineHeight, callbacks)
            ?: return@awaitEachGesture

        tracker.start()
        // Use the same layouts throughout the gesture for consistency
        trackGutterDragWithLayouts(tracker, layouts, layoutData.lineCount, layoutData.defaultLineHeight)
        tracker.complete()
    }
}

/**
 * Finds which line index contains the given Y position in the gutter's coordinate space.
 */
private fun findLineIndexAtYInGutter(
    y: Float,
    gutterLineLayouts: List<GutterLineLayout>,
    maxLineIndex: Int,
    defaultLineHeight: Float
): Int {
    if (maxLineIndex < 0) return 0

    // First pass: find exact match
    for (layout in gutterLineLayouts) {
        if (layout.height <= 0f) continue
        val layoutEnd = layout.yOffset + layout.height
        if (y >= layout.yOffset && y < layoutEnd) {
            return layout.lineIndex.coerceIn(0, maxLineIndex)
        }
    }

    // Second pass: find closest line above the position (line whose top is <= y)
    var closestLine = 0
    var closestOffset = -1f
    for (layout in gutterLineLayouts) {
        if (layout.height <= 0f) continue
        if (y >= layout.yOffset && layout.yOffset > closestOffset) {
            closestOffset = layout.yOffset
            closestLine = layout.lineIndex
        }
    }

    // Check if position is beyond all lines
    val lastValidLayout = gutterLineLayouts.lastOrNull { it.height > 0f }
    if (lastValidLayout != null && y >= lastValidLayout.yOffset + lastValidLayout.height) {
        return lastValidLayout.lineIndex.coerceIn(0, maxLineIndex)
    }

    // Fallback: estimate based on default height
    if (defaultLineHeight > 0f && closestOffset < 0f) {
        return (y / defaultLineHeight).toInt().coerceIn(0, maxLineIndex)
    }

    return closestLine.coerceIn(0, maxLineIndex)
}

private suspend fun AwaitPointerEventScope.awaitGutterGestureStartWithLayouts(
    gutterLineLayouts: List<GutterLineLayout>,
    lineCount: Int,
    defaultLineHeight: Float,
    callbacks: GutterGestureCallbacks
): GutterGestureTracker? {
    val down = awaitFirstDown()
    val y = down.position.y
    val maxLineIndex = (lineCount - 1).coerceAtLeast(0)
    val startLineIndex = findLineIndexAtYInGutter(y, gutterLineLayouts, maxLineIndex, defaultLineHeight)

    if (startLineIndex !in 0 until lineCount) {
        return null
    }

    return GutterGestureTracker(startLineIndex, y, callbacks)
}

private suspend fun AwaitPointerEventScope.trackGutterDragWithLayouts(
    tracker: GutterGestureTracker,
    gutterLineLayouts: List<GutterLineLayout>,
    lineCount: Int,
    defaultLineHeight: Float
) {
    val maxLineIndex = (lineCount - 1).coerceAtLeast(0)

    do {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull() ?: break

        if (change.pressed) {
            val y = change.position.y
            val newLineIndex = findLineIndexAtYInGutter(
                y,
                gutterLineLayouts,
                maxLineIndex,
                defaultLineHeight
            )
            tracker.onLineChanged(newLineIndex, y)
            change.consume()
        }
    } while (event.changes.any { it.pressed })
}

// =============================================================================
// Selection Detection
// =============================================================================

/**
 * Checks if a line is within the current selection.
 */
internal fun isLineInSelection(lineIndex: Int, state: EditorState): Boolean {
    if (!state.hasSelection) return false

    val lineStart = state.getLineStartOffset(lineIndex)
    val lineEnd = lineStart + (state.lines.getOrNull(lineIndex)?.text?.length ?: 0)

    val selMin = state.selection.min
    val selMax = state.selection.max

    // Line is selected if any part of it overlaps with the selection
    return if (lineStart == lineEnd) {
        // Empty line: selected if selection spans across this position
        lineStart >= selMin && lineStart < selMax
    } else {
        // Non-empty line: selected if any part overlaps
        lineEnd > selMin && lineStart < selMax
    }
}

// =============================================================================
// Display Composables
// =============================================================================

/**
 * Computed layout info for a gutter line box.
 */
private data class GutterLineLayout(
    val lineIndex: Int,
    val yOffset: Float,
    val height: Float
)

/**
 * Height of the placeholder rendered for a contiguous hidden block.
 * CompletedPlaceholderRow writes its measured height into lineLayouts[blockStart] so the
 * gutter stays aligned with the editor — fall back to defaultLineHeight before that fires.
 */
private fun placeholderHeightAt(
    lineLayouts: List<LineLayoutInfo>,
    blockStart: Int,
    fallback: Float
): Float = lineLayouts.getOrNull(blockStart)?.height?.takeIf { it > 0f } ?: fallback

/**
 * Computes gutter line layouts based on line heights and expanded directive gaps.
 * This provides deterministic positions for hit testing.
 */
private fun computeGutterLineLayouts(
    lineCount: Int,
    lineLayouts: List<LineLayoutInfo>,
    state: EditorState,
    hiddenIndices: Set<Int>,
    directiveResults: Map<String, DirectiveResult>,
    directiveEditHeights: Map<String, Int>,
    defaultLineHeight: Float,
    fallbackGapHeight: Float
): List<GutterLineLayout> {
    val result = mutableListOf<GutterLineLayout>()
    var currentY = 0f
    var index = 0

    while (index < lineCount) {
        if (index in hiddenIndices) {
            val blockStart = index
            while (index < lineCount && index in hiddenIndices) {
                index++
            }
            val placeholderHeight = placeholderHeightAt(lineLayouts, blockStart, defaultLineHeight)
            result.add(GutterLineLayout(blockStart, currentY, placeholderHeight))
            currentY += placeholderHeight
            continue
        }

        val layoutInfo = lineLayouts.getOrNull(index)
        val lineHeight = layoutInfo?.height?.takeIf { it > 0f } ?: defaultLineHeight

        result.add(GutterLineLayout(index, currentY, lineHeight))
        currentY += lineHeight

        // Add gap height for each expanded directive on this line
        val lineState = state.lines.getOrNull(index)
        val lineContent = lineState?.content ?: ""
        val lineNoteId = lineState?.branchIds?.firstOrNull()
        for (found in DirectiveFinder.findDirectives(lineContent)) {
            val hashKey = onceAwareKey(found.sourceText, lineNoteId)
            val directiveResult = directiveResults[hashKey]
            if (directiveResult != null && !directiveResult.collapsed) {
                val measuredHeight = directiveEditHeights[hashKey]
                currentY += measuredHeight?.toFloat() ?: fallbackGapHeight
            }
        }
        index++
    }

    return result
}

/**
 * A composable gutter that appears to the left of the editor.
 * Allows line selection by tapping or dragging on line boxes.
 * Each box height matches the corresponding line's height (including wrapped lines).
 */
@Composable
internal fun LineGutter(
    lineLayouts: List<LineLayoutInfo>,
    state: EditorState,
    hiddenIndices: Set<Int> = emptySet(),
    directiveResults: Map<String, DirectiveResult> = emptyMap(),
    directiveEditHeights: Map<String, Int> = emptyMap(),
    /** Lines whose gutter is rendered using the inline session's per-line data. */
    inlineEditLineIndices: Set<Int> = emptySet(),
    onLineSelected: (lineIndex: Int, yPosition: Float) -> Unit,
    onLineDragStart: (lineIndex: Int, yPosition: Float) -> Unit,
    onLineDragUpdate: (lineIndex: Int, yPosition: Float) -> Unit,
    onLineDragEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val gutterWidthPx = with(density) { EditorConfig.GutterWidth.toPx() }
    val defaultLineHeight = with(density) { EditorConfig.DefaultLineHeight.toPx() }
    val fallbackGapHeightPx = with(density) { DirectiveEditRowGapHeightFallback.toPx() }

    // Data needed to compute layouts on-demand during gesture handling
    val layoutData = GutterLayoutData(
        lineCount = state.lines.size,
        lineLayouts = lineLayouts,
        state = state,
        hiddenIndices = hiddenIndices,
        directiveResults = directiveResults,
        directiveEditHeights = directiveEditHeights,
        defaultLineHeight = defaultLineHeight,
        fallbackGapHeight = fallbackGapHeightPx
    )

    val callbacks = GutterGestureCallbacks(
        onLineSelected = onLineSelected,
        onLineDragStart = onLineDragStart,
        onLineDragUpdate = onLineDragUpdate,
        onLineDragEnd = onLineDragEnd
    )

    Column(
        modifier = modifier
            .width(EditorConfig.GutterWidth)
            .gutterPointerInputWithLayouts(layoutData, directiveEditHeights, callbacks)
            // Test-only handle. UI tests address the gutter as a whole and
            // tap at relative offsets to select specific lines (the gutter
            // has no per-line semantics or content descriptions to grab).
            .testTag("editor-gutter")
    ) {
        GutterContent(
            lineCount = state.lines.size,
            lineLayouts = lineLayouts,
            state = state,
            hiddenIndices = hiddenIndices,
            directiveResults = directiveResults,
            directiveEditHeights = directiveEditHeights,
            inlineEditLineIndices = inlineEditLineIndices,
            defaultLineHeight = defaultLineHeight,
            fallbackGapHeight = fallbackGapHeightPx,
            gutterWidthPx = gutterWidthPx,
            density = density
        )
    }
}

@Composable
private fun GutterContent(
    lineCount: Int,
    lineLayouts: List<LineLayoutInfo>,
    state: EditorState,
    hiddenIndices: Set<Int>,
    directiveResults: Map<String, DirectiveResult>,
    directiveEditHeights: Map<String, Int>,
    inlineEditLineIndices: Set<Int>,
    defaultLineHeight: Float,
    fallbackGapHeight: Float,
    gutterWidthPx: Float,
    density: androidx.compose.ui.unit.Density
) {
    var index = 0
    while (index < lineCount) {
        if (index in hiddenIndices) {
            val blockStart = index
            while (index < lineCount && index in hiddenIndices) {
                index++
            }
            val placeholderHeight = placeholderHeightAt(lineLayouts, blockStart, defaultLineHeight)
            // Block is selected if any hidden line in it overlaps the selection
            val blockSelected = (blockStart until index).any { isLineInSelection(it, state) }
            GutterBox(
                height = with(density) { placeholderHeight.toDp() },
                width = EditorConfig.GutterWidth,
                isSelected = blockSelected,
                gutterWidthPx = gutterWidthPx
            )
            continue
        }

        val layoutInfo = lineLayouts.getOrNull(index)
        val lineHeight = layoutInfo?.height?.takeIf { it > 0f } ?: defaultLineHeight

        if (index in inlineEditLineIndices) {
            // Look up view notes from InlineEditState — render gutter for ALL notes in the view
            val inlineEditStateLocal = org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState.current
            val viewNotes = findViewNotesForLine(index, state, directiveResults)

            if (viewNotes != null && viewNotes.isNotEmpty() && inlineEditStateLocal != null) {
                val separatorHeightPx = with(density) { EditorConfig.NoteSeparatorHeight.toPx() }
                val metrics = computeViewLayoutMetrics(viewNotes, inlineEditStateLocal, lineHeight, separatorHeightPx, defaultLineHeight)
                if (metrics.topGap > 1f) {
                    GutterGap(height = with(density) { metrics.topGap.toDp() }, width = EditorConfig.GutterWidth)
                }

                viewNotes.forEachIndexed { noteIdx, note ->
                    if (noteIdx > 0) {
                        GutterGap(height = EditorConfig.NoteSeparatorHeight, width = EditorConfig.GutterWidth)
                    }

                    val layouts = inlineEditStateLocal.viewLineLayouts[note.id]
                    val noteState = inlineEditStateLocal.viewSessions[note.id]?.editorState

                    if (layouts != null && layouts.isNotEmpty() && noteState != null) {
                        val viewHidden = inlineEditStateLocal.viewSessions[note.id]?.controller?.hiddenIndices ?: emptySet()
                        var viewLineIdx = 0
                        while (viewLineIdx < noteState.lines.size) {
                            if (viewLineIdx in viewHidden) {
                                val blockStart = viewLineIdx
                                while (viewLineIdx < noteState.lines.size && viewLineIdx in viewHidden) {
                                    viewLineIdx++
                                }
                                val placeholderHeight = placeholderHeightAt(layouts, blockStart, defaultLineHeight)
                                val blockSelected = (blockStart until viewLineIdx).any { isLineInSelection(it, noteState) }
                                GutterBox(
                                    height = with(density) { placeholderHeight.toDp() },
                                    width = EditorConfig.GutterWidth,
                                    isSelected = blockSelected,
                                    gutterWidthPx = gutterWidthPx
                                )
                                continue
                            }
                            val viewLayout = layouts.getOrNull(viewLineIdx)
                            val viewLineHeight = viewLayout?.height?.takeIf { it > 0f } ?: defaultLineHeight
                            val viewSelected = isLineInSelection(viewLineIdx, noteState)
                            GutterBox(
                                height = with(density) { viewLineHeight.toDp() },
                                width = EditorConfig.GutterWidth,
                                isSelected = viewSelected,
                                gutterWidthPx = gutterWidthPx
                            )
                            viewLineIdx++
                        }
                    } else {
                        val lineCountForNote = note.content.count { it == '\n' } + 1
                        val perLineHeight = metrics.noteHeights[noteIdx] / lineCountForNote
                        for (viewLineIdx in 0 until lineCountForNote) {
                            GutterBox(
                                height = with(density) { perLineHeight.toDp() },
                                width = EditorConfig.GutterWidth,
                                isSelected = false,
                                gutterWidthPx = gutterWidthPx
                            )
                        }
                    }
                }
            } else {
                // No view notes found — render single gutter box
                GutterBox(
                    height = with(density) { lineHeight.toDp() },
                    width = EditorConfig.GutterWidth,
                    isSelected = false,
                    gutterWidthPx = gutterWidthPx
                )
            }
        } else {
            val isSelected = isLineInSelection(index, state)
            GutterBox(
                height = with(density) { lineHeight.toDp() },
                width = EditorConfig.GutterWidth,
                isSelected = isSelected,
                gutterWidthPx = gutterWidthPx
            )
        }

        // Add gaps for expanded directive edit rows on this line
        val gutterLineState = state.lines.getOrNull(index)
        val lineContent = gutterLineState?.content ?: ""
        val gutterLineNoteId = gutterLineState?.branchIds?.firstOrNull()
        for (found in DirectiveFinder.findDirectives(lineContent)) {
            val hashKey = onceAwareKey(found.sourceText, gutterLineNoteId)
            val result = directiveResults[hashKey]
            if (result != null && !result.collapsed) {
                val measuredHeight = directiveEditHeights[hashKey]
                val gapHeight = with(density) {
                    (measuredHeight?.toFloat() ?: fallbackGapHeight).toDp()
                }
                GutterGap(height = gapHeight, width = EditorConfig.GutterWidth)
            }
        }
        index++
    }
}

/**
 * Computes the total pixel height of a single note's view lines.
 * Uses measured layouts when available, falls back to line-count estimate.
 */
internal fun computeNoteViewHeight(
    note: org.alkaline.taskbrain.data.NoteBranch,
    inlineEditState: org.alkaline.taskbrain.ui.currentnote.InlineEditState,
    defaultLineHeight: Float
): Float {
    val layouts = inlineEditState.viewLineLayouts[note.id]
    val session = inlineEditState.viewSessions[note.id]
    val noteState = session?.editorState
    return if (layouts != null && layouts.isNotEmpty() && noteState != null) {
        val hidden = session.controller.hiddenIndices
        var sum = 0f
        var i = 0
        while (i < layouts.size) {
            if (i in hidden) {
                val blockStart = i
                while (i < layouts.size && i in hidden) i++
                sum += placeholderHeightAt(layouts, blockStart, defaultLineHeight)
                continue
            }
            sum += layouts[i].height.takeIf { it > 0f } ?: defaultLineHeight
            i++
        }
        sum
    } else {
        val lineCountForNote = note.content.count { it == '\n' } + 1
        lineCountForNote * defaultLineHeight
    }
}

/**
 * Precomputed layout metrics for a multi-note view.
 */
internal data class ViewLayoutMetrics(
    val noteHeights: List<Float>,
    val totalViewHeight: Float,
    val topGap: Float
)

/**
 * Computes layout metrics (per-note heights, total height, centering gap) for a multi-note view.
 */
internal fun computeViewLayoutMetrics(
    viewNotes: List<org.alkaline.taskbrain.data.NoteBranch>,
    inlineEditState: org.alkaline.taskbrain.ui.currentnote.InlineEditState,
    parentLineHeight: Float,
    separatorHeightPx: Float,
    defaultLineHeight: Float
): ViewLayoutMetrics {
    val noteHeights = viewNotes.map { computeNoteViewHeight(it, inlineEditState, defaultLineHeight) }
    val totalSeparatorHeight = if (viewNotes.size > 1) separatorHeightPx * (viewNotes.size - 1) else 0f
    val totalViewHeight = noteHeights.sum() + totalSeparatorHeight
    val topGap = (parentLineHeight - totalViewHeight).coerceAtLeast(0f) / 2f
    return ViewLayoutMetrics(noteHeights, totalViewHeight, topGap)
}

/** Find all notes for a view-directive line. */
internal fun findViewNotesForLine(
    lineIndex: Int,
    state: EditorState,
    directiveResults: Map<String, DirectiveResult>
): List<org.alkaline.taskbrain.data.NoteBranch>? {
    val lineState = state.lines.getOrNull(lineIndex) ?: return null
    val lineContent = lineState.content
    val lineNoteId = lineState.branchIds.firstOrNull()
    for (found in DirectiveFinder.findDirectives(lineContent)) {
        val key = onceAwareKey(found.sourceText, lineNoteId)
        val result = directiveResults[key]
        val viewVal = result?.toValue()
        if (viewVal is org.alkaline.taskbrain.dsl.runtime.values.ViewVal && viewVal.notes.isNotEmpty()) {
            return viewVal.notes
        }
    }
    return null
}

/** Find the noteId for a view-directive line's first note. */
internal fun findViewNoteIdForLine(
    lineIndex: Int,
    state: EditorState,
    directiveResults: Map<String, DirectiveResult>
): String? {
    return findViewNotesForLine(lineIndex, state, directiveResults)?.firstOrNull()?.id
}

/**
 * An empty gap in the gutter for directive edit rows.
 */
@Composable
private fun GutterGap(
    height: Dp,
    width: Dp
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
    )
}

/**
 * A single gutter box for one logical line.
 */
@Composable
private fun GutterBox(
    height: Dp,
    width: Dp,
    isSelected: Boolean,
    gutterWidthPx: Float
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .drawGutterBox(isSelected, gutterWidthPx)
    )
}


private fun Modifier.drawGutterBox(isSelected: Boolean, gutterWidthPx: Float): Modifier =
    this.drawBehind {
        drawRect(
            color = if (isSelected) EditorConfig.GutterSelectionColor else EditorConfig.GutterBackgroundColor,
            size = Size(gutterWidthPx, size.height)
        )
        drawLine(
            color = EditorConfig.GutterLineColor,
            start = Offset(0f, size.height),
            end = Offset(gutterWidthPx, size.height),
            strokeWidth = 1f
        )
    }
