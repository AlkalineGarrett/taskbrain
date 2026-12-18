package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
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
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils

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
    val fallbackGapHeight: Float,
    val topInset: Float,
) {
    fun computeLayouts(): List<GutterLineLayout> =
        computeGutterLineLayouts(lineCount, lineLayouts, state, hiddenIndices, directiveResults, directiveEditHeights, defaultLineHeight, fallbackGapHeight, topInset)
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
        val tracker = awaitGutterGestureStartWithLayouts(layouts, layoutData.lineCount, callbacks)
            ?: return@awaitEachGesture

        tracker.start()
        // Use the same layouts throughout the gesture for consistency
        trackGutterDragWithLayouts(tracker, layouts, layoutData.lineCount, layoutData.defaultLineHeight)
        tracker.complete()
    }
}

/**
 * The line whose gutter box contains [y], or null when [y] is in a gap between boxes — a ghost
 * (completed occurrence) row, a directive edit row, an add-line row. Those aren't lines, so a tap
 * there selects nothing.
 */
internal fun gutterLineAt(y: Float, gutterLineLayouts: List<GutterLineLayout>): Int? =
    gutterLineLayouts.firstOrNull { it.height > 0f && y >= it.yOffset && y < it.yOffset + it.height }?.lineIndex

/**
 * Finds which line index contains the given Y position in the gutter's coordinate space, falling
 * back to the nearest line above for a gap — for a drag already in progress, which keeps
 * extending across gaps. A gesture only STARTS on a box ([gutterLineAt]).
 */
private fun findLineIndexAtYInGutter(
    y: Float,
    gutterLineLayouts: List<GutterLineLayout>,
    maxLineIndex: Int,
    defaultLineHeight: Float
): Int {
    if (maxLineIndex < 0) return 0

    gutterLineAt(y, gutterLineLayouts)?.let { return it.coerceIn(0, maxLineIndex) }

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
    callbacks: GutterGestureCallbacks
): GutterGestureTracker? {
    val down = awaitFirstDown()
    val y = down.position.y
    val startLineIndex = gutterLineAt(y, gutterLineLayouts) ?: return null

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
internal data class GutterLineLayout(
    val lineIndex: Int,
    val yOffset: Float,
    val height: Float
)

/** One row a slot renders below its line (EditorLineList), keyed for its measured height. */
data class ProjectionRow(val key: String, val ghost: Boolean)

/** A gutter segment beside a slot's rows: [row] null is a plain gap. */
data class GutterSegment(val height: Float, val row: ProjectionRow?)

/**
 * The gutter beside a slot's rows, in render order: each row at its measured height, then a
 * trailing gap for whatever isn't a registered row (an error line, an add-line row — both render
 * after the occurrence rows in EditorLineList). Always sums to [total] (the
 * slot's measured height) so the gutter stays aligned with the content and with hit-testing.
 */
internal fun projectionGutterSegments(total: Float, rows: List<ProjectionRow>, heights: Map<String, Float>): List<GutterSegment> {
    val measured = rows.mapNotNull { row -> heights[row.key]?.let { GutterSegment(it, row) } }
    var budget = total
    val fitted = measured.map { seg -> GutterSegment(minOf(seg.height, budget).also { budget -= it }, seg.row) }.filter { it.height > 0f }
    val trailing = total - fitted.sumOf { it.height.toDouble() }.toFloat()
    return fitted + (if (trailing > 0.5f) listOf(GutterSegment(trailing, null)) else emptyList())
}

/**
 * One row in the gutter for a single editor's lines: either a visible line or a
 * collapsed run of hidden (completed) lines shown as one placeholder row.
 * [startIndex] is the real line index the row maps to; [startIndex, endExclusive)
 * bounds the block for selection. A hidden block's placeholder height is measured
 * into `lineLayouts[startIndex]`, so `lineLayouts[startIndex].height` is the right
 * height for both a visible line and a collapsed block — one formula covers both.
 */
internal data class GutterRow(
    val startIndex: Int,
    val endExclusive: Int,
    val height: Float,
    val isHidden: Boolean,
    val gapHeight: Float = 0f,
)

/**
 * THE canonical gutter row layout for one editor's lines — the single source of
 * truth shared by the main-note and embedded-note gutters, display and hit-test
 * alike (see [GutterLineBoxes], [GutterContent], [computeGutterLineLayouts], and
 * `HangingIndentEditor.resolveViewLineAtY`).
 *
 * It derives its rows from the SAME [CompletedLineUtils.computeDisplayItemsFromHidden]
 * the editor renders from — so a gutter row corresponds one-to-one with a rendered
 * row, including the indent-aware collapse where one contiguous hidden run yields
 * several "(N completed)" placeholders (one per sibling group). Re-deriving the
 * collapse independently is what made the gutter drift from the content; consuming
 * the content's own display items makes that drift structurally impossible.
 *
 * Each row's height is the measured height at its [GutterRow.startIndex] (the
 * placeholder's height is measured into `lineLayouts[blockStart]`), defaulting to
 * [defaultLineHeight] until measured. Directive edit-row gaps and multi-note-view
 * expansion are layered on top by callers.
 */
internal fun computeGutterRows(
    lineTexts: List<String>,
    lineLayouts: List<LineLayoutInfo>,
    hiddenIndices: Set<Int>,
    defaultLineHeight: Float,
    scheduledHidden: Set<Int> = emptySet(), futureHidden: Set<Int> = emptySet(), extraHeights: Map<Int, Float> = emptyMap(),
): List<GutterRow> {
    val band = scheduledHidden.associateWith { if (it in futureHidden) "future" else "scheduled" }
    val items = CompletedLineUtils.computeDisplayItemsFromHidden(lineTexts, hiddenIndices, band)
    fun startOf(item: CompletedLineUtils.DisplayItem): Int = when (item) {
        is CompletedLineUtils.DisplayItem.VisibleLine -> item.realIndex
        is CompletedLineUtils.DisplayItem.CompletedPlaceholder -> item.blockStartIndex
    }
    val rows = ArrayList<GutterRow>(items.size)
    for (idx in items.indices) {
        val item = items[idx]
        val start = startOf(item)
        val endExclusive = if (idx + 1 < items.size) startOf(items[idx + 1]) else lineTexts.size
        val height = lineLayouts.getOrNull(start)?.height?.takeIf { it > 0f } ?: defaultLineHeight
        rows.add(GutterRow(start, endExclusive, height, isHidden = item is CompletedLineUtils.DisplayItem.CompletedPlaceholder, gapHeight = extraHeights[if (item is CompletedLineUtils.DisplayItem.CompletedPlaceholder) endExclusive - 1 else start] ?: 0f))
    }
    return rows
}

/**
 * Total pixel height of the expanded directive edit-row gaps on [index]'s line.
 * Shared by the main gutter's display and hit-test so they never disagree on where
 * a directive edit row pushes subsequent gutter rows.
 */
private fun directiveGapHeight(
    state: EditorState,
    index: Int,
    directiveResults: Map<String, DirectiveResult>,
    directiveEditHeights: Map<String, Int>,
    fallbackGapHeight: Float,
): Float {
    val lineState = state.lines.getOrNull(index) ?: return 0f
    val branchId = lineState.branchIds.firstOrNull()
    var gap = 0f
    for (found in DirectiveFinder.findDirectives(lineState.content)) {
        val key = onceAwareKey(found.sourceText, branchId)
        val result = directiveResults[key]
        if (result != null && !result.collapsed) {
            gap += directiveEditHeights[key]?.toFloat() ?: fallbackGapHeight
        }
    }
    return gap
}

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
    fallbackGapHeight: Float,
    topInset: Float,
): List<GutterLineLayout> {
    val result = mutableListOf<GutterLineLayout>()
    var currentY = topInset
    for (row in computeGutterRows(CompletedLineUtils.toTabIndentedTexts(state.lines), lineLayouts, hiddenIndices, defaultLineHeight, state.scheduledHiddenIndices, state.futureHiddenIndices, state.displayExtraHeights)) {
        result.add(GutterLineLayout(row.startIndex, currentY, row.height))
        currentY += row.height + row.gapHeight +
            directiveGapHeight(state, row.startIndex, directiveResults, directiveEditHeights, fallbackGapHeight)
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
    /** Space above the first row, matching what the editor renders there (the top add-line button). */
    topInset: Dp = 0.dp,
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
        fallbackGapHeight = fallbackGapHeightPx,
        topInset = with(density) { topInset.toPx() },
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
        if (topInset > 0.dp) GutterGap(height = topInset, width = EditorConfig.GutterWidth)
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
    val lineTexts = CompletedLineUtils.toTabIndentedTexts(state.lines)
    for (row in computeGutterRows(lineTexts, lineLayouts, hiddenIndices, defaultLineHeight, state.scheduledHiddenIndices, state.futureHiddenIndices, state.displayExtraHeights)) {
        val index = row.startIndex
        val lineHeight = row.height

        if (!row.isHidden && index in inlineEditLineIndices) {
            // Look up view notes from InlineEditState — render gutter for ALL notes in the view
            val inlineEditStateLocal = org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState.current
            val viewNotes = findViewNotesForLine(index, state, directiveResults)

            if (viewNotes != null && viewNotes.isNotEmpty() && inlineEditStateLocal != null) {
                // The embedded editors populate their per-line layouts asynchronously
                // (session creation + measurement). Until every note in the view has
                // measured, drawing per-line boxes would paint them at fallback heights
                // that then visibly snap into place. Instead, show a "loading" hatch
                // spanning the view line's box until the real heights are in.
                val viewReady = viewNotes.all { note ->
                    val layouts = inlineEditStateLocal.viewLineLayouts[note.id]
                    inlineEditStateLocal.viewSessions[note.id]?.editorState != null &&
                        layouts != null && layouts.any { it.height > 0f }
                }
                if (!viewReady) {
                    GutterLoadingHatch(
                        height = with(density) { lineHeight.toDp() },
                        width = EditorConfig.GutterWidth,
                    )
                    continue
                }
                val separatorHeightPx = with(density) { EditorConfig.NoteSeparatorHeight.toPx() }
                val contentTopPaddingPx = with(density) { EditorConfig.ViewContentVerticalPadding.toPx() }
                val metrics = computeViewLayoutMetrics(
                    viewNotes, inlineEditStateLocal, lineHeight, separatorHeightPx, defaultLineHeight, contentTopPaddingPx
                )
                // Top-align: fixed top padding, matching the render (not a centering gap).
                if (metrics.topGap > 1f) {
                    GutterGap(height = with(density) { metrics.topGap.toDp() }, width = EditorConfig.GutterWidth)
                }

                viewNotes.forEachIndexed { noteIdx, note ->
                    // Separator BEFORE every note except the first (mirrors ViewDirectiveContent).
                    if (noteIdx > 0) {
                        GutterGap(height = EditorConfig.NoteSeparatorHeight, width = EditorConfig.GutterWidth)
                    }

                    val layouts = inlineEditStateLocal.viewLineLayouts[note.id]
                    val noteState = inlineEditStateLocal.viewSessions[note.id]?.editorState
                    val viewHidden = inlineEditStateLocal.viewSessions[note.id]?.controller?.hiddenIndices ?: emptySet()

                    if (noteState != null) {
                        // Identical rows to the note's own rendered content (shared
                        // computeGutterRows → computeDisplayItemsFromHidden), so the gutter
                        // for an embedded note matches it exactly — no per-note residual to
                        // anchor away.
                        GutterLineBoxes(
                            lineTexts = CompletedLineUtils.toTabIndentedTexts(noteState.lines),
                            lineLayouts = layouts ?: emptyList(),
                            state = noteState,
                            hiddenIndices = viewHidden,
                            defaultLineHeight = defaultLineHeight,
                            gutterWidthPx = gutterWidthPx,
                            density = density
                        )
                    } else {
                        // Session not populated yet: one default-height box per logical line
                        // (per-line default, NOT a uniform division of an estimate). Wrapping
                        // resolves once the session measures. Matches how the main gutter shows
                        // an as-yet-unmeasured line.
                        val logicalLines = note.text.count { ch -> ch == '\n' } + 1
                        repeat(logicalLines) {
                            GutterBox(
                                height = with(density) { defaultLineHeight.toDp() },
                                width = EditorConfig.GutterWidth,
                                isSelected = false,
                                gutterWidthPx = gutterWidthPx
                            )
                        }
                    }
                }

                // Bottom slack so the view's gutter section height equals the parent
                // line's measured height (keeps the following line's boxes aligned).
                if (metrics.bottomGap > 1f) {
                    GutterGap(height = with(density) { metrics.bottomGap.toDp() }, width = EditorConfig.GutterWidth)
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
            // Visible line OR a collapsed hidden block — both are one box at the
            // row's measured height; selection covers the row's line range.
            GutterBox(
                height = with(density) { lineHeight.toDp() },
                width = EditorConfig.GutterWidth,
                isSelected = (row.startIndex until row.endExclusive).any { isLineInSelection(it, state) },
                gutterWidthPx = gutterWidthPx,
                alpha = rowAlpha(row, state, lineTexts),
            )
        }

        // Gap for this line's expanded directive edit rows (same accounting the
        // hit-test uses via directiveGapHeight, so display and taps stay aligned)...
        val directiveGap = directiveGapHeight(state, index, directiveResults, directiveEditHeights, fallbackGapHeight)
        if (directiveGap > 1f) {
            GutterGap(height = with(density) { directiveGap.toDp() }, width = EditorConfig.GutterWidth)
        }
        // ...then the rows rendered below this line (completed occurrences): striped boxes.
        ProjectionGutter(row, state, gutterWidthPx, density)
    }
}

/**
 * Computes the total pixel height of a single note's view lines.
 * Uses measured layouts when available, falls back to line-count estimate.
 */
internal fun computeNoteViewHeight(
    note: org.alkaline.taskbrain.data.Note,
    inlineEditState: org.alkaline.taskbrain.ui.currentnote.InlineEditState,
    defaultLineHeight: Float
): Float {
    val layouts = inlineEditState.viewLineLayouts[note.id]
    val session = inlineEditState.viewSessions[note.id]
    val noteState = session?.editorState
    return if (layouts != null && layouts.isNotEmpty() && noteState != null) {
        // Exactly the rows the gutter draws for this note (shared [computeGutterRows],
        // which now matches the rendered content row-for-row).
        sumGutterBoxHeights(CompletedLineUtils.toTabIndentedTexts(noteState.lines), layouts, session.controller.hiddenIndices, defaultLineHeight, noteState.scheduledHiddenIndices, noteState.futureHiddenIndices, noteState.displayExtraHeights)
    } else {
        val lineCountForNote = note.text.count { ch -> ch == '\n' } + 1
        lineCountForNote * defaultLineHeight
    }
}

/**
 * Precomputed layout metrics for a multi-note view.
 */
internal data class ViewLayoutMetrics(
    val noteHeights: List<Float>,
    val totalViewHeight: Float,
    /** Gap above the first note — the view content's top padding (top-aligned, same
     *  as the render), NOT a centering offset. */
    val topGap: Float,
    /** Slack below the last note so the gutter section's total height equals the
     *  parent line's measured height (keeps following lines aligned). Absorbs any
     *  measurement lag at the bottom, where it's least visible, instead of splitting
     *  it top+bottom the way centering did. */
    val bottomGap: Float
)

/**
 * Computes layout metrics (per-note heights, total height, top/bottom gaps) for a
 * multi-note view. The embedded notes are **top-aligned** under the view content's
 * top padding — mirroring how `ViewDirectiveContent` renders them and how the main
 * gutter stacks lines — rather than vertically centered. Any difference between the
 * measured content height and the parent line's height is parked in [bottomGap].
 */
internal fun computeViewLayoutMetrics(
    viewNotes: List<org.alkaline.taskbrain.data.Note>,
    inlineEditState: org.alkaline.taskbrain.ui.currentnote.InlineEditState,
    parentLineHeight: Float,
    separatorHeightPx: Float,
    defaultLineHeight: Float,
    contentTopPaddingPx: Float
): ViewLayoutMetrics {
    val noteHeights = viewNotes.map { computeNoteViewHeight(it, inlineEditState, defaultLineHeight) }
    val totalSeparatorHeight = if (viewNotes.size > 1) separatorHeightPx * (viewNotes.size - 1) else 0f
    val totalViewHeight = noteHeights.sum() + totalSeparatorHeight
    val topGap = contentTopPaddingPx
    val bottomGap = (parentLineHeight - topGap - totalViewHeight).coerceAtLeast(0f)
    return ViewLayoutMetrics(noteHeights, totalViewHeight, topGap, bottomGap)
}

/** Find all notes for a view-directive line. */
internal fun findViewNotesForLine(
    lineIndex: Int,
    state: EditorState,
    directiveResults: Map<String, DirectiveResult>
): List<org.alkaline.taskbrain.data.Note>? {
    val lineState = state.lines.getOrNull(lineIndex) ?: return null
    val lineContent = lineState.content
    val lineBranchId = lineState.branchIds.firstOrNull()
    for (found in DirectiveFinder.findDirectives(lineContent)) {
        val key = onceAwareKey(found.sourceText, lineBranchId)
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

/** Total pixel height of the gutter boxes for one editor's lines — the same rows
 *  [GutterLineBoxes] draws, summed. */
private fun sumGutterBoxHeights(
    lineTexts: List<String>,
    lineLayouts: List<LineLayoutInfo>,
    hiddenIndices: Set<Int>,
    defaultLineHeight: Float,
    scheduledHidden: Set<Int>,
    futureHidden: Set<Int>,
    extraHeights: Map<Int, Float>,
): Float = computeGutterRows(lineTexts, lineLayouts, hiddenIndices, defaultLineHeight, scheduledHidden, futureHidden, extraHeights)
    .fold(0f) { acc, row -> acc + row.height + row.gapHeight }

/**
 * Renders one gutter box per [computeGutterRows] row for a single editor (main
 * note or an embedded view note): each visible line and each collapsed hidden
 * block, at its measured height. Sourcing the rows from [computeGutterRows] is
 * what keeps embedded and main gutters — and display vs hit-test — identical.
 */
@Composable
private fun GutterLineBoxes(
    lineTexts: List<String>,
    lineLayouts: List<LineLayoutInfo>,
    state: EditorState,
    hiddenIndices: Set<Int>,
    defaultLineHeight: Float,
    gutterWidthPx: Float,
    density: androidx.compose.ui.unit.Density
) {
    for (row in computeGutterRows(lineTexts, lineLayouts, hiddenIndices, defaultLineHeight, state.scheduledHiddenIndices, state.futureHiddenIndices, state.displayExtraHeights)) {
        GutterBox(
            height = with(density) { row.height.toDp() },
            width = EditorConfig.GutterWidth,
            isSelected = (row.startIndex until row.endExclusive).any { isLineInSelection(it, state) },
            gutterWidthPx = gutterWidthPx,
            alpha = rowAlpha(row, state, lineTexts),
        )
        ProjectionGutter(row, state, gutterWidthPx, density)
    }
}

/**
 * A "not loaded yet" placeholder for a view line's gutter: a diagonal light/dark
 * hatch spanning the line's height. Shown while the embedded editors are still
 * creating sessions / measuring, so the gutter never paints per-line boxes at
 * fallback heights that then visibly snap into place once measurement lands.
 */
@Composable
private fun GutterLoadingHatch(height: Dp, width: Dp) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .clipToBounds()
            .drawBehind {
                drawRect(EditorConfig.GutterBackgroundColor)
                val stripe = 5.dp.toPx()
                val h = size.height
                val w = size.width
                // 45° dark bands from bottom-left to top-right, light gaps between.
                var start = -h
                while (start < w) {
                    val path = Path().apply {
                        moveTo(start, h)
                        lineTo(start + h, 0f)
                        lineTo(start + h + stripe, 0f)
                        lineTo(start + stripe, h)
                        close()
                    }
                    drawPath(path, EditorConfig.GutterLoadingHatchColor)
                    start += stripe * 2
                }
            }
    )
}

/** The gutter beside the rows rendered below [row]'s slot (see [projectionGutterSegments]). */
@Composable
private fun ProjectionGutter(row: GutterRow, state: EditorState, gutterWidthPx: Float, density: androidx.compose.ui.unit.Density) {
    if (row.gapHeight <= 0f) return
    val slotIndex = if (row.isHidden) row.endExclusive - 1 else row.startIndex
    val slotId = state.lines.getOrNull(slotIndex)?.effectiveId
    val rows = slotId?.let { state.projectionRowOrder[it] } ?: emptyList()
    for (segment in projectionGutterSegments(row.gapHeight, rows, state.projectionRowHeights)) {
        val height = with(density) { segment.height.toDp() }
        when {
            segment.row == null -> GutterGap(height = height, width = EditorConfig.GutterWidth)
            segment.row.ghost -> StripedGutterBox(height = height, width = EditorConfig.GutterWidth, gutterWidthPx = gutterWidthPx)
            else -> GutterBox(height = height, width = EditorConfig.GutterWidth, isSelected = false, gutterWidthPx = gutterWidthPx)
        }
    }
}

/**
 * A completed occurrence's gutter box: diagonal stripes (spec: [EditorConfig.GhostStripeWidth]) —
 * the row isn't a document line. Distinct from a line's solid box and from [GutterLoadingHatch]
 * (darker, wider bands the other way on a filled box). Web: .ghostGutter.
 */
@Composable
private fun StripedGutterBox(height: Dp, width: Dp, gutterWidthPx: Float) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .clipToBounds()
            .drawBehind {
                // A stripe W wide across a 45° line spans W·√2 horizontally; light and dark alternate.
                val band = EditorConfig.GhostStripeWidth.toPx() * kotlin.math.sqrt(2f)
                val h = size.height
                var x = -h
                while (x < gutterWidthPx) {
                    val path = Path().apply {
                        moveTo(x, 0f)
                        lineTo(x + band, 0f)
                        lineTo(x + band + h, h)
                        lineTo(x + h, h)
                        close()
                    }
                    drawPath(path, EditorConfig.GutterBackgroundColor)
                    x += band * 2
                }
                drawGutterSeparator(gutterWidthPx)
            }
    )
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
    gutterWidthPx: Float,
    /** The row's opacity (CompletedLineUtils.lineAlpha), so a faded row's box fades with it. */
    alpha: Float = 1f,
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .drawGutterBox(isSelected, gutterWidthPx, alpha)
    )
}

/** How dim a row's gutter box looks (CompletedLineUtils.gutterAlpha). Collapsed summary rows stay opaque. */
private fun rowAlpha(row: GutterRow, state: EditorState, lineTexts: List<String>): Float =
    if (row.isHidden) 1f
    else state.lines.getOrNull(row.startIndex)?.let {
        CompletedLineUtils.gutterAlpha(it.effectiveId in state.fadedLineIds, lineTexts.getOrElse(row.startIndex) { "" }, it.effectiveId in state.futureLineIds)
    } ?: 1f


/**
 * A gutter box: its fill at [fillAlpha] (a dimmed row dims only the fill), then the separator line
 * at full strength so lines look the same between dimmed and normal boxes (web: the same rule).
 */
private fun Modifier.drawGutterBox(isSelected: Boolean, gutterWidthPx: Float, fillAlpha: Float = 1f): Modifier =
    this.drawBehind {
        drawRect(
            color = if (isSelected) EditorConfig.GutterSelectionColor else EditorConfig.GutterBackgroundColor,
            size = Size(gutterWidthPx, size.height),
            alpha = fillAlpha,
        )
        drawGutterSeparator(gutterWidthPx)
    }

/** The line at the bottom of a gutter box (and of a completed row's striped box). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGutterSeparator(gutterWidthPx: Float) {
    val stroke = EditorConfig.GutterLineWidth.toPx()
    val y = size.height - stroke / 2
    drawLine(color = EditorConfig.GutterLineColor, start = Offset(0f, y), end = Offset(gutterWidthPx, y), strokeWidth = stroke)
}
