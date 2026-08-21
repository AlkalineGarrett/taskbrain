package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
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
 *  - iterating [displayItems] (placeholders + visible lines),
 *  - keying each row by a STABLE per-line identity (`tempId`) so a reorder makes Compose
 *    MOVE the row subtree (its TextField/FocusRequester/cached layout follow the line)
 *    rather than reuse the slot by position, and
 *  - **calling `key()` UNCONDITIONALLY.** A conditional `key()` call site (the embedded
 *    editor used to `continue` *before* `key()`) defeats Compose's movable-group matching:
 *    an adjacent move-swap is then applied as dispose+reinsert of the two rows instead of a
 *    MOVE, which tears down the focused line's TextField and drops the IME on every move
 *    (device-traced — the row's DisposableEffect fired even though the `tempId`s were
 *    stable). The stale-line guard therefore lives INSIDE the `key {}` block (rendering
 *    nothing), never as a `continue`/`return` around the `key()` call.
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
) {
    for ((itemIdx, item) in displayItems.withIndex()) {
        // Key by `tempId` (NOT effectiveId): the LineState instance survives a move AND the
        // post-save sentinel→real remap (same instance), changing only on a full reconcile;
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
                    )
                    lineExtras(index, lineState)
                }
            }
        }
    }
}
