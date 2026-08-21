package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.DirectiveSegmenter
import org.alkaline.taskbrain.dsl.directives.mapSourceToDisplayOffset
import org.alkaline.taskbrain.dsl.runtime.values.ButtonVal
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.alkaline.taskbrain.dsl.ui.ButtonExecutionState
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.rendering.ButtonCallbacks
import org.alkaline.taskbrain.ui.currentnote.rendering.DirectiveCallbacks
import org.alkaline.taskbrain.ui.currentnote.selection.LocalContextMenuTapHandler
import org.alkaline.taskbrain.ui.currentnote.util.LinkDetection
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay
import org.alkaline.taskbrain.ui.currentnote.util.TappableSymbol
import org.alkaline.taskbrain.ui.currentnote.util.buildLinkedText
import org.alkaline.taskbrain.ui.currentnote.util.drawSymbolOverlays
import org.alkaline.taskbrain.ui.currentnote.util.hasVisibleBadges
import org.alkaline.taskbrain.ui.currentnote.util.openUrlInBrowser

/**
 * A directive-aware text input that allows editing around directives.
 *
 * Key features:
 * - Shows computed directive results inline (replacing source text visually)
 * - Directive results are displayed in dashed boxes and are tappable
 * - Non-directive text is fully editable
 * - Cursor position maps correctly between source and display
 * - View directives show note content with inline editing support
 *
 * Splits the rendering into three branches based on directive content:
 *  - No directives: a plain BasicText with cursor + symbol overlays.
 *  - View directive: [ViewDirectiveInlineContent] in [ViewDirectiveContent.kt].
 *  - Button directive: [ButtonDirectiveInlineContent] in [ButtonDirective.kt].
 *  - Otherwise (other directives): [DirectiveOverlayText] in [DirectiveOverlayText.kt],
 *    which handles the dashed boxes and invisible tap targets.
 */
@Composable
internal fun DirectiveAwareLineInput(
    lineIndex: Int,
    lineId: String,
    content: String,
    contentCursor: Int,
    controller: EditorController,
    isFocused: Boolean,
    hasExternalSelection: Boolean,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    directiveResults: Map<String, DirectiveResult>,
    onFocusChanged: (Boolean) -> Unit,
    onTextLayoutResult: (TextLayoutResult) -> Unit,
    directiveCallbacks: DirectiveCallbacks = DirectiveCallbacks.None,
    buttonCallbacks: ButtonCallbacks = ButtonCallbacks.None,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlays: List<SymbolOverlay> = emptyList(),
    /** Called before a tap changes cursor/focus — used by inline editors to track pending focus. */
    onTapStarting: (() -> Unit)? = null,
    lineBranchId: String? = null,
    modifier: Modifier = Modifier
) {
    val onDirectiveTap = directiveCallbacks.onDirectiveTap
    val onViewNoteTap = directiveCallbacks.onViewNoteTap
    val onViewEditDirective = directiveCallbacks.onViewEditDirective
    val onViewDirectiveRefresh = directiveCallbacks.onViewDirectiveRefresh
    val onViewDirectiveConfirm = directiveCallbacks.onViewDirectiveConfirm
    val onViewDirectiveCancel = directiveCallbacks.onViewDirectiveCancel
    val onNavigateToNote = directiveCallbacks.onNavigateToNote
    val onButtonClick = buttonCallbacks.onClick
    val buttonExecutionStates = buttonCallbacks.executionStates
    val buttonErrors = buttonCallbacks.errors

    val hostView = LocalView.current
    val context = LocalContext.current
    // Key on lineId so the LineImeState survives structural mutations
    // that shift line indices but preserve the underlying LineState
    // (split, merge, indent, reorder).
    val imeState = remember(lineId, controller) {
        LineImeState(lineId, controller)
    }

    LaunchedEffect(content, contentCursor) {
        if (!imeState.isInBatchEdit) {
            imeState.syncFromController()
        }
    }

    val displayResult = remember(content, directiveResults, lineBranchId) {
        DirectiveSegmenter.buildDisplayText(content, directiveResults, lineBranchId)
    }

    val displayCursor = remember(contentCursor, displayResult) {
        mapSourceToDisplayOffset(contentCursor, displayResult)
    }

    val interactionSource = remember { MutableInteractionSource() }
    var textLayoutResultState: TextLayoutResult? by remember { mutableStateOf(null) }

    // Blink the cursor with a delay-toggle, ONLY while this line is focused. A
    // rememberInfiniteTransition (the previous approach) requests a frame EVERY frame to
    // advance its clock, so with one per line a 191-line note rendered continuously (~120fps
    // idle, ~13ms/frame) — the baseline that made typing feel laggy. delay() suspends without
    // requesting frames, so between the ~2 toggles/sec the editor is genuinely idle, and only
    // the focused line ever runs the loop. Snap (not fade) blink, which is standard for a
    // text caret anyway.
    var cursorVisible by remember { mutableStateOf(true) }
    LaunchedEffect(isFocused) {
        cursorVisible = true
        while (isFocused) {
            kotlinx.coroutines.delay(500)
            cursorVisible = !cursorVisible
        }
    }
    val cursorAlpha = if (cursorVisible) 1f else 0f

    // True when the cursor is STRICTLY inside a directive's collapsed source. This only
    // HIDES the caret (see DirectiveOverlayText) — it does NOT prevent the cursor from
    // being there. Touch can't reach these positions (taps snap to rangeEnd), but a
    // hardware keyboard's arrow keys can (they aren't directive-atomic on Android). ⚠️ See
    // docs/cross-platform-non-parity.md "Directive-cursor atomicity" + ImeConnection.handleKeyEvent.
    val cursorInDirective = remember(contentCursor, displayResult) {
        displayResult.directiveDisplayRanges.any { range ->
            contentCursor > range.sourceRange.first && contentCursor < range.sourceRange.last + 1
        }
    }

    val viewDirectiveRange = remember(displayResult, directiveResults) {
        displayResult.directiveDisplayRanges.find { range -> range.isView }
    }

    val viewVal = remember(viewDirectiveRange, directiveResults) {
        if (viewDirectiveRange != null) {
            val result = directiveResults[viewDirectiveRange.key]
            result?.toValue() as? ViewVal
        } else null
    }

    val buttonDirectiveRange = remember(displayResult, directiveResults) {
        displayResult.directiveDisplayRanges.find { range -> range.isButton }
    }

    val buttonVal = remember(buttonDirectiveRange, directiveResults) {
        if (buttonDirectiveRange != null) {
            val result = directiveResults[buttonDirectiveRange.key]
            result?.toValue() as? ButtonVal
        } else null
    }

    val onTapInsideSelection = LocalContextMenuTapHandler.current

    // Drop-cursor position during a selection move-drag, resolved per
    // line. Conditional read: lines that aren't the destination only
    // subscribe to dropCursorLineIndex (1 recompose when destination
    // changes); only the destination line subscribes to localOffset.
    val dropCursorOnThisLine: Int? = if (controller.state.dropCursorLineIndex == lineIndex) {
        val line = controller.state.lines.getOrNull(lineIndex)
        if (line != null) {
            (controller.state.dropCursorLocalOffset - line.prefix.length)
                .coerceIn(0, line.content.length)
        } else null
    } else null
    // Same drop offset mapped into display space for the directive path (its layout is
    // over the chip-display text). A drop offset is atomic (at a directive boundary), so
    // this lands on a chip edge, never inside it.
    val dropDisplayCursor: Int? = dropCursorOnThisLine?.let {
        mapSourceToDisplayOffset(it, displayResult, mapInsideDirective = false)
            .coerceIn(0, displayResult.displayText.length)
    }

    Box(
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { focusState -> onFocusChanged(focusState.isFocused) }
            .lineImeConnection(imeState, contentCursor, hostView)
            .focusable(interactionSource = interactionSource)
    ) {
        if (displayResult.directiveDisplayRanges.isEmpty()) {
            val hasTappableSymbol = onSymbolTap != null && TappableSymbol.containsAny(content)
            val hasOverlays = symbolOverlays.hasVisibleBadges()
            val textMeasurer = if (hasOverlays) rememberTextMeasurer() else null
            // Detect http(s) URLs and render them as blue/underlined links. They
            // open the browser on tap only while the line is NOT being edited
            // (a focused line places the cursor instead — decision: open only when
            // not editing). No directives on this line, so display offset == content
            // offset, and the URL spans double as tap targets.
            val urlSpans = remember(content) { LinkDetection.findUrls(content) }
            // Only style URLs as links while the line is NOT focused — matching when
            // a tap actually opens them. While editing, they render as plain text so
            // it's visually clear a tap places the cursor rather than opening.
            val annotatedContent = remember(content, urlSpans, isFocused) {
                buildLinkedText(content, if (isFocused) emptyList() else urlSpans)
            }
            BasicText(
                text = annotatedContent,
                style = textStyle,
                onTextLayout = { layoutResult ->
                    textLayoutResultState = layoutResult
                    onTextLayoutResult(layoutResult)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(content, urlSpans, isFocused, onSymbolTap, onTapStarting, controller, onTapInsideSelection) {
                        detectTapGestures { offset ->
                            val layout = textLayoutResultState ?: return@detectTapGestures
                            val position = layout.getOffsetForPosition(offset)
                            if (hasTappableSymbol) {
                                val symbolIndex = findTappedSymbol(
                                    content, position, layout::getBoundingBox, offset.x
                                )
                                if (symbolIndex != null) {
                                    onSymbolTap?.invoke(lineIndex, symbolIndex)
                                    return@detectTapGestures
                                }
                            }
                            if (!isFocused && urlSpans.isNotEmpty()) {
                                val url = LinkDetection.urlAt(urlSpans, position)
                                if (url != null) {
                                    openUrlInBrowser(context, url)
                                    return@detectTapGestures
                                }
                            }
                            if (onTapInsideSelection != null
                                && controller.isContentOffsetInSelection(lineIndex, position)) {
                                onTapInsideSelection(offset)
                                return@detectTapGestures
                            }
                            onTapStarting?.invoke()
                            controller.setContentCursorAt(lineIndex, position)
                        }
                    }
                    .drawCursor(
                        isFocused = isFocused,
                        hasExternalSelection = hasExternalSelection,
                        cursorPosition = contentCursor,
                        textLength = content.length,
                        textLayoutResultProvider = { textLayoutResultState },
                        cursorAlpha = cursorAlpha
                    )
                    .drawDropCursor(
                        // This branch has no directives, so the source content offset IS
                        // the display offset — pass it straight through. (The directive
                        // path below pre-maps to display space via dropDisplayCursor.)
                        shouldDraw = dropCursorOnThisLine != null,
                        cursorPosition = dropCursorOnThisLine ?: 0,
                        textLength = content.length,
                        textLayoutResultProvider = { textLayoutResultState },
                    )
                    .then(
                        if (hasOverlays && textMeasurer != null) {
                            Modifier.drawSymbolOverlays(
                                content = content,
                                textLayoutResult = textLayoutResultState,
                                overlays = symbolOverlays,
                                textMeasurer = textMeasurer
                            )
                        } else {
                            Modifier
                        }
                    )
            )
        } else if (viewDirectiveRange != null && viewVal != null && viewDirectiveRange.hasError.not()) {
            val viewResult = directiveResults[viewDirectiveRange.key]
            val isExpanded = viewResult?.collapsed == false
            ViewDirectiveInlineContent(
                viewVal = viewVal,
                displayText = viewDirectiveRange.displayText,
                directiveKey = viewDirectiveRange.key,
                sourceText = viewDirectiveRange.sourceText,
                textStyle = textStyle,
                isDirectiveExpanded = isExpanded,
                directiveError = viewResult?.displayError,
                directiveWarning = viewResult?.warning?.displayMessage,
                onNoteTap = { noteId, noteContent ->
                    onViewNoteTap?.invoke(viewDirectiveRange.key, noteId, noteContent)
                },
                onEditDirective = {
                    onViewEditDirective?.invoke(viewDirectiveRange.key, viewDirectiveRange.sourceText)
                        ?: onDirectiveTap?.invoke(viewDirectiveRange.key, viewDirectiveRange.sourceText)
                },
                onOpenNote = onNavigateToNote,
                onDirectiveRefresh = { newText ->
                    onViewDirectiveRefresh?.invoke(lineIndex, viewDirectiveRange.key, viewDirectiveRange.sourceText, newText)
                },
                onDirectiveConfirm = { newText ->
                    onViewDirectiveConfirm?.invoke(lineIndex, viewDirectiveRange.key, viewDirectiveRange.sourceText, newText)
                },
                onDirectiveCancel = {
                    onViewDirectiveCancel?.invoke(lineIndex, viewDirectiveRange.key, viewDirectiveRange.sourceText)
                }
            )
        } else if (buttonDirectiveRange != null && buttonVal != null && buttonDirectiveRange.hasError.not()) {
            ButtonDirectiveInlineContent(
                buttonVal = buttonVal,
                directiveKey = buttonDirectiveRange.key,
                sourceText = buttonDirectiveRange.sourceText,
                executionState = buttonExecutionStates[buttonDirectiveRange.key] ?: ButtonExecutionState.IDLE,
                errorMessage = buttonErrors[buttonDirectiveRange.key],
                onButtonClick = {
                    onButtonClick?.invoke(buttonDirectiveRange.key, buttonVal, buttonDirectiveRange.sourceText)
                },
                onEditDirective = {
                    onDirectiveTap?.invoke(buttonDirectiveRange.key, buttonDirectiveRange.sourceText)
                }
            )
        } else {
            DirectiveOverlayText(
                displayResult = displayResult,
                content = content,
                lineIndex = lineIndex,
                textStyle = textStyle,
                isFocused = isFocused,
                hasExternalSelection = hasExternalSelection,
                displayCursor = displayCursor,
                cursorInDirective = cursorInDirective,
                cursorAlpha = cursorAlpha,
                dropDisplayCursor = dropDisplayCursor,
                onDirectiveTap = onDirectiveTap,
                onLinkTap = onNavigateToNote,
                onTextLayout = { layoutResult ->
                    textLayoutResultState = layoutResult
                    onTextLayoutResult(layoutResult)
                },
                onTapAtSourcePosition = { sourcePosition, tapOffset ->
                    if (onTapInsideSelection != null
                        && controller.isContentOffsetInSelection(lineIndex, sourcePosition)) {
                        onTapInsideSelection(tapOffset)
                    } else {
                        onTapStarting?.invoke()
                        controller.setContentCursorAt(lineIndex, sourcePosition)
                    }
                },
                onSymbolTap = onSymbolTap,
                symbolOverlays = symbolOverlays
            )
        }
    }
}
