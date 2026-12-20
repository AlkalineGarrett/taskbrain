package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.alkaline.taskbrain.ui.currentnote.LocalDisplayAncestors
import org.alkaline.taskbrain.ui.currentnote.bandAncestors
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay

/**
 * The single shared per-line editor item, rendered by BOTH the main editor
 * ([EditorContent] in HangingIndentEditor) and the embedded editor ([InlineNoteEditor]).
 * It owns the [ControlledLineView] call + the shared per-line concerns: selection
 * range, structural indent, completion [alpha] dimming, and the layout-cache wiring
 * (text layout / prefix width / y-offset+height). A new per-line render behaviour is
 * added here once and both surfaces inherit it — this is why the embedded editor can
 * no longer silently miss the recently-checked/closed-line dimming (see
 * docs/main-vs-inline-editor.md).
 *
 * The genuinely per-surface bits are passed in:
 * - [onLineFocused]: extra side-effect when this line gains focus (main activates the
 *   parent editor + notifies `onEditorFocusChanged`; embedded clears its pending-focus
 *   marker). `controller.markLineFocused` is shared and always runs.
 * - [onTapStarting]: embedded tracks pending focus before a tap; main passes null.
 * - [directiveCallbacks] / [alpha] / [onSymbolTap] / [symbolOverlays]: supplied by the caller.
 *
 * NOT owned here (stays in each caller's loop): the completed-collapse placeholder
 * rows and the directive-edit rows (main's generic multi-row vs embedded's single
 * expand — a documented open follow-up, intentionally not merged).
 */
@Composable
internal fun EditorLineItem(
    index: Int,
    lineState: LineState,
    state: EditorState,
    controller: EditorController,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    cache: LineLayoutCache,
    alpha: Float = 1f,
    onLineFocused: () -> Unit = {},
    onTapStarting: (() -> Unit)? = null,
    directiveResults: Map<String, DirectiveResult> = emptyMap(),
    directiveCallbacks: DirectiveCallbacks = DirectiveCallbacks.None,
    buttonCallbacks: ButtonCallbacks = ButtonCallbacks.None,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlays: List<SymbolOverlay> = emptyList(),
    /** Prepended to the row's root modifier. The embedded editor uses it to attach a
     *  BringIntoViewRequester to its focused line (it owns no scroll surface, so it
     *  bubbles scroll-into-view to the parent's verticalScroll); the main editor, which
     *  scrolls its own state, passes the default. */
    rowModifier: Modifier = Modifier,
    /** Per-render effectiveId→line map, built once by the caller and threaded into
     *  [bandAncestors] to avoid the O(n) `.find` walk. Null falls back to building it here. */
    bandById: Map<String, LineState>? = null,
    /** Per-render structural indent levels for every line, built once by the caller
     *  (each line deriving the whole note's structure is O(n²)). Null computes it here. */
    indentLevels: List<Int>? = null,
) {
    val lineSelection = state.getLineSelection(index)
    val lineEndOffset = state.getLineStartOffset(index) + lineState.text.length
    val selectionIncludesNewline = state.hasSelection &&
        state.selection.min <= lineEndOffset &&
        state.selection.max > lineEndOffset &&
        index < state.lines.lastIndex

    CompositionLocalProvider(LocalDisplayAncestors provides (listOf(lineState.effectiveId) + bandAncestors(state.lines, index, state.parentId, state.displayAncestors, bandById))) {
    ControlledLineView(
        lineIndex = index,
        contentAlpha = alpha,
        lineState = lineState,
        controller = controller,
        textStyle = if (lineState.effectiveId in state.futureLineIds) textStyle.copy(color = androidx.compose.ui.res.colorResource(org.alkaline.taskbrain.R.color.task_future)) else textStyle,
        focusRequester = focusRequester,
        selectionRange = lineSelection,
        indentLevel = indentLevels?.getOrNull(index) ?: IndentationUtils.getIndentLevel(state.lines, index),
        selectionIncludesNewline = selectionIncludesNewline,
        onFocusChanged = { isFocused ->
            if (isFocused) {
                controller.markLineFocused(lineState.effectiveId)
                onLineFocused()
            } else if (lineState.autoInsertedTrailingSpace) {
                // Clicking away from a line commits its IME auto-inserted trailing
                // space (both surfaces, via this shared row). Guarded on the flag here
                // so a plain focus change skips the id lookup entirely. Keyed by tempId
                // — the id the IME layer flags the line under (indexOfTempId), NOT
                // effectiveId. The trim bumps stateVersion, NOT focusVersion, so it
                // can't re-grab IME (intent-vs-notification).
                controller.finalizeAutoTrailingSpaceForLine(lineState.tempId)
            }
        },
        onTextLayoutResult = { layoutResult: TextLayoutResult ->
            cache.update(lineState.effectiveId) { it.copy(textLayoutResult = layoutResult) }
        },
        onPrefixWidthMeasured = { prefixWidthPx ->
            cache.update(lineState.effectiveId) { it.copy(prefixWidthPx = prefixWidthPx) }
        },
        directiveResults = directiveResults,
        directiveCallbacks = directiveCallbacks,
        buttonCallbacks = buttonCallbacks,
        onSymbolTap = onSymbolTap,
        symbolOverlays = symbolOverlays,
        onTapStarting = onTapStarting,
        modifier = rowModifier.then(if (lineState.effectiveId in state.recentlyActivatedIds)
            Modifier.background(androidx.compose.ui.res.colorResource(org.alkaline.taskbrain.R.color.recently_activated)) else Modifier)
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val pos = coordinates.positionInParent()
                cache.update(lineState.effectiveId) {
                    it.copy(yOffset = pos.y, height = coordinates.size.height.toFloat())
                }
            }
    )
    }
}
