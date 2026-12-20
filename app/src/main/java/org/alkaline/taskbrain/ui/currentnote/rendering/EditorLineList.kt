package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay

/**
 * The SINGLE shared line loop for BOTH the main editor ([HangingIndentEditor]'s
 * `EditorContent`) and the embedded editor
 * ([org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor]). Emits its rows into the
 * enclosing layout — call it inside the editor's `Column`.
 *
 * It owns the move-sensitive machinery that MUST stay identical between the two surfaces,
 * because divergence here has already shipped a focus bug:
 *
 * The stale-line guard therefore lives INSIDE the `key {}` block (rendering nothing), never as a
 * `continue`/`return` around the `key()` call.
 *
 * Genuinely per-surface concerns are injected: focus/tap notifications, symbol overlays,
 * the focused-line [rowModifierFor] (the embedded editor attaches a scroll requester +
 * bounds probe there), the [hopper] placeholder flag, and — via the [lineExtras] slot —
 * the directive edit-rows rendered below a line (the two surfaces drive those from
 * different state: `directiveResults`/`shouldShowGenericEditRow` vs a session's expanded
 * set). [lineExtras] is emitted inside the same `key {}` block, right after the line.
 */
@Composable
internal fun EditorLineList(
    displayItems: List<CompletedLineUtils.DisplayItem>,
    state: EditorState,
    controller: EditorController,
    textStyle: TextStyle,
    cache: LineLayoutCache,
    fadedIndices: Set<Int>,
    onExpandBand: (Int, Int) -> Unit,
    directiveResults: Map<String, DirectiveResult>,
    directiveCallbacks: DirectiveCallbacks,
    buttonCallbacks: ButtonCallbacks,
    /** Placeholder rows render "(N more)" instead of "(N completed)" in a hopper view. */
    hopper: Boolean,
    /** The FocusRequester for a line — main resolves by index, embedded by id; both stable. */
    focusRequesterFor: (index: Int, lineState: LineState) -> FocusRequester,
    /** Fired when any line in this editor gains focus (surface-level; no index needed). */
    onLineFocused: () -> Unit,
    /** Fired when a line is about to be focused by a tap (embedded tracks it; main omits). */
    onTapStarting: ((index: Int) -> Unit)? = null,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlaysFor: (index: Int, lineState: LineState) -> List<SymbolOverlay> = { _, _ -> emptyList() },
    rowModifierFor: (lineState: LineState) -> Modifier = { Modifier },
    lineExtras: @Composable (index: Int, lineState: LineState) -> Unit = { _, _ -> },
    /** Gap → depth of the "+" buttons (see [org.alkaline.taskbrain.ui.currentnote.addLineGaps]); the main editor only. */
    addLineGaps: Map<Int, Int> = emptyMap(),
    addLineRows: AddLineRows? = null,
) {
    // The top row sits above every line; LineGutter insets its top to match (topInset).
    if (addLineRows != null) addLineGaps[0]?.let { depth -> AddLineRow(0, depth, addLineRows) }
    // One effectiveId→line map per render, reused by every row's bandAncestors call.
    val bandById = org.alkaline.taskbrain.ui.currentnote.bandAncestorsById(state.lines)
    val indentLevels = org.alkaline.taskbrain.ui.currentnote.structuralIndentLevels(state.lines)
    for ((itemIdx, item) in displayItems.withIndex()) {
        // Key by `tempId` (NOT effectiveId): the LineState instance survives a move AND the
        // save (same instance), changing only on a full reconcile;
        // effectiveId changes at that remap, which would recreate the row and drop focus/IME.
        val itemKey: Any = when (item) {
            is CompletedLineUtils.DisplayItem.CompletedPlaceholder ->
                "ph:" + (state.lines.getOrNull(item.blockStartIndex)?.tempId ?: item.blockStartIndex)
            is CompletedLineUtils.DisplayItem.VisibleLine ->
                state.lines.getOrNull(item.realIndex)?.tempId ?: "line:${item.realIndex}"
        }
        key(itemKey) {
            // Stale-line guard INSIDE key() (see the file header): render nothing for a line
            // whose backing LineState is gone. No non-local return — D8 can't represent one
            // out of an inline @Composable lambda, and it must not skip the key() call.
            val staleLine = item is CompletedLineUtils.DisplayItem.VisibleLine &&
                item.realIndex !in state.lines.indices
            if (!staleLine) when (item) {
                is CompletedLineUtils.DisplayItem.CompletedPlaceholder -> {
                    val blockStart = item.blockStartIndex
                    // Highlight the placeholder when any line in its collapsed block
                    // [blockStart, blockEnd) is gutter-selected — same range the gutter box uses.
                    val blockEnd = CompletedLineUtils.blockEndExclusive(displayItems, itemIdx, state.lines.size)
                    CompletedPlaceholderRow(
                        future = item.future, scheduled = item.scheduled,
                        onToggle = if (item.scheduled || !hopper) {
                            { onExpandBand(item.blockStartIndex, blockEnd - 1) }
                        } else null,
                        count = item.count,
                        indentLevel = item.indentLevel,
                        textStyle = textStyle,
                        hopper = hopper,
                        isSelected = (blockStart until blockEnd).any { isLineInSelection(it, state) },
                        onHeightMeasured = { height ->
                            state.lines.getOrNull(blockStart)?.let { line ->
                                if (cache.get(line.effectiveId)?.height != height) {
                                    cache.update(line.effectiveId) { it.copy(height = height) }
                                }
                            }
                        }
                    )
                }
                is CompletedLineUtils.DisplayItem.VisibleLine -> {
                    val index = item.realIndex
                    val lineState = state.lines[index] // in-bounds: staleLine guard above
                    androidx.compose.runtime.CompositionLocalProvider(org.alkaline.taskbrain.ui.currentnote.LocalDisplayAncestors provides
                        (listOf(lineState.effectiveId) + org.alkaline.taskbrain.ui.currentnote.bandAncestors(state.lines, index, state.parentId, state.displayAncestors, bandById))) {
                    EditorLineItem(
                        index = index,
                        lineState = lineState,
                        state = state,
                        controller = controller,
                        textStyle = textStyle,
                        focusRequester = focusRequesterFor(index, lineState),
                        cache = cache,
                        alpha = CompletedLineUtils.completedLineAlpha(index, fadedIndices, lineState.text),
                        onLineFocused = onLineFocused,
                        onTapStarting = onTapStarting?.let { cb -> { cb(index) } },
                        directiveResults = directiveResults,
                        directiveCallbacks = directiveCallbacks,
                        buttonCallbacks = buttonCallbacks,
                        onSymbolTap = onSymbolTap,
                        symbolOverlays = symbolOverlaysFor(index, lineState),
                        rowModifier = rowModifierFor(lineState),
                        bandById = bandById,
                        indentLevels = indentLevels,
                    )
                    lineExtras(index, lineState)
                    }
                }
            }
            val slotEnd = when (item) {
                is CompletedLineUtils.DisplayItem.VisibleLine -> item.realIndex
                is CompletedLineUtils.DisplayItem.CompletedPlaceholder -> CompletedLineUtils.blockEndExclusive(displayItems, itemIdx, state.lines.size) - 1
            }
            val slotId = state.lines.getOrNull(slotEnd)?.effectiveId
            androidx.compose.foundation.layout.Column(Modifier.onSizeChanged { size ->
                if (slotId != null && state.projectionHeights[slotId] != size.height.toFloat())
                    state.projectionHeights[slotId] = size.height.toFloat()
            }) {
            OccurrenceViews(controller, slotEnd,
                if (item is CompletedLineUtils.DisplayItem.CompletedPlaceholder && !item.scheduled) item.indentLevel else null,
                textStyle)
            // Everything else in the slot comes AFTER its occurrence rows: the gutter puts a slot's
            // unaccounted height after their boxes (projectionGutterSegments).
            if (item is CompletedLineUtils.DisplayItem.VisibleLine && item.realIndex == 0) state.occurrenceError?.let { androidx.compose.material3.Text(it) }
            // The gap below this item's last line and its occurrence rows.
            if (addLineRows != null) addLineGaps[slotEnd + 1]?.let { depth -> AddLineRow(slotEnd + 1, depth, addLineRows) }

            }
        }
    }
}
