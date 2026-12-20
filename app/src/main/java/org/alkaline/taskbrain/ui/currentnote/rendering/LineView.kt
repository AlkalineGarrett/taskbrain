package org.alkaline.taskbrain.ui.currentnote.rendering

import org.alkaline.taskbrain.ui.currentnote.EditorConfig
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withTimeout
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.isCancelledLine
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.DirectiveSegmenter
import org.alkaline.taskbrain.dsl.directives.DisplayTextResult
import org.alkaline.taskbrain.dsl.directives.mapSourceToDisplayOffset
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.ime.DirectiveAwareLineInput
import org.alkaline.taskbrain.ui.currentnote.selection.ContentSelectionOverlay
import org.alkaline.taskbrain.ui.currentnote.selection.PrefixSelectionOverlay
import org.alkaline.taskbrain.ui.currentnote.selection.lineSelectionToContentSelection
import org.alkaline.taskbrain.ui.currentnote.selection.lineSelectionToDisplayPrefixSelection
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay

/**
 * Consumes every event for [pointerId] until it releases (or leaves this node),
 * so an ancestor gesture handler can't re-arm on our un-consumed moves. Used by
 * the checkbox prefix Box to fully own its tap/long-press gesture.
 */
private suspend fun AwaitPointerEventScope.consumeUntilRelease(pointerId: PointerId) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId }
        change?.consume()
        if (change == null || !change.pressed) return
    }
}

/**
 * Measures the rendered width of a prefix string.
 * Returns both the Dp value for layout and the pixel value for coordinate calculations.
 * Shared across lines: a note has a handful of distinct prefixes (☐, ☑, ↺ …), so measuring
 * per line repeated the same text layout for every row on first composition.
 */
@Composable
internal fun measurePrefixWidth(prefix: String, textStyle: TextStyle): Pair<Dp, Float> {
    val density = LocalDensity.current
    if (prefix.isEmpty()) {
        return 0.dp to 0f
    }
    val fontFamilyResolver = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val widthPx = SharedPrefixWidths.get(prefix, textStyle, density, layoutDirection) {
        androidx.compose.ui.text.TextMeasurer(fontFamilyResolver, density, layoutDirection, cacheSize = 0)
            .measure(prefix, textStyle).size.width.toFloat()
    }
    return with(density) { widthPx.toDp() } to widthPx
}

/** Main-thread memo of prefix widths, keyed by everything that changes the measurement. */
private object SharedPrefixWidths {
    private data class Key(val prefix: String, val style: TextStyle, val density: Float, val fontScale: Float, val direction: androidx.compose.ui.unit.LayoutDirection)
    private const val MAX_ENTRIES = 256
    private val widths = HashMap<Key, Float>()
    fun get(prefix: String, style: TextStyle, density: androidx.compose.ui.unit.Density, direction: androidx.compose.ui.unit.LayoutDirection, measure: () -> Float): Float {
        val key = Key(prefix, style, density.density, density.fontScale, direction)
        widths[key]?.let { return it }
        if (widths.size >= MAX_ENTRIES) widths.clear()
        return measure().also { widths[key] = it }
    }
}

// =============================================================================
// Controller-based LineView (New Architecture)
// =============================================================================

/**
 * Renders a single line using EditorController for all state management.
 *
 * This is the NEW version that uses centralized state management:
 * - All text modifications go through EditorController
 * - No callback chains for text changes
 * - Single source of truth
 */
@Composable
internal fun ControlledLineView(
    lineIndex: Int,
    lineState: LineState,
    controller: EditorController,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    selectionRange: IntRange?,
    /**
     * outline depth of this line, from the structural `parentBranchId` chain (the editor's `LineState.text` is tab-free).
     */
    indentLevel: Int = 0,
    selectionIncludesNewline: Boolean = false,
    onFocusChanged: (Boolean) -> Unit,
    onTextLayoutResult: (TextLayoutResult) -> Unit,
    onPrefixWidthMeasured: (Float) -> Unit = {},
    directiveResults: Map<String, DirectiveResult> = emptyMap(),
    directiveCallbacks: DirectiveCallbacks = DirectiveCallbacks.None,
    buttonCallbacks: ButtonCallbacks = ButtonCallbacks.None,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlays: List<SymbolOverlay> = emptyList(),
    /** Called before a tap changes cursor/focus — used by inline editors to track pending focus. */
    onTapStarting: (() -> Unit)? = null,
    contentAlpha: Float = 1f,
    modifier: Modifier = Modifier
) {
    val prefix = lineState.prefix
    val content = lineState.content
    val displayPrefix = LinePrefixes.withMarkers(prefix, controller.state.taskMarkers[lineState.effectiveId] ?: "")
    val (prefixWidth, prefixWidthPx) = measurePrefixWidth(displayPrefix, textStyle)
    // leading structural indent, measured as the width `indentLevel` tabs
    // would occupy (the tabs no longer live in the text). Empty string → (0, 0).
    val (indentWidth, indentWidthPx) = measurePrefixWidth("\t".repeat(indentLevel), textStyle)
    val contentCursorPosition = lineState.contentCursorPosition
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val contentStartGapPx = with(density) { EditorConfig.ContentStartGap.toPx() }
    // Report total leading width (gap + indent + prefix) in pixels: taps and handles map x by it.
    LaunchedEffect(indentWidthPx, prefixWidthPx, contentStartGapPx) {
        onPrefixWidthMeasured(contentStartGapPx + indentWidthPx + prefixWidthPx)
    }

    // Measure space width for newline visualization
    val spaceWidth = remember(textStyle) {
        textMeasurer.measure(" ", textStyle).size.width.toFloat()
    }

    // Build display text info to map between source and display coordinates
    val lineBranchId = lineState.branchIds.firstOrNull()
    val displayResult = remember(content, directiveResults, lineBranchId) {
        DirectiveSegmenter.buildDisplayText(content, directiveResults, lineBranchId)
    }

    // Convert line selection to content selection range (in source coordinates)
    val sourceContentSelectionRange = selectionRange?.let {
        lineSelectionToContentSelection(it, prefix.length, content.length)
    }

    // Map source selection to display selection for rendering
    val displayContentSelectionRange = sourceContentSelectionRange?.let { sourceRange ->
        mapSourceRangeToDisplayRange(sourceRange, displayResult)
    }

    // On the DISPLAYED prefix (render-only markers + the line's prefix), which is what the
    // prefix box draws — a prefix-only range would sit over the markers, not the checkbox.
    val prefixSelectionRange = selectionRange?.let {
        lineSelectionToDisplayPrefixSelection(it, prefix, markerLength = displayPrefix.length - prefix.length)
    }

    // Hide cursor whenever there's ANY selection in the editor (not just on this line)
    val coordinatorForCursor = org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator.current
    val hasExternalSelection = coordinatorForCursor?.hasAnySelection() ?: controller.hasSelection()

    // Track content TextLayoutResult for drawing selection
    var contentTextLayout by remember { mutableStateOf<TextLayoutResult?>(null) }

    // Track focus state
    var isFocused by remember { mutableStateOf(false) }

    // Check if prefix contains a checkbox (for tap handling)
    val hasCheckbox = remember(prefix) {
        LinePrefixes.hasCheckbox(prefix)
    }

    // Long-press on a checkbox or bullet opens the glyph menu.
    var glyphMenuOpen by remember { mutableStateOf(false) }

    // Cancelled state drives the strikethrough style;
    // memoize so the regex runs once per text change, not twice per recompose.
    val isCancelled = remember(lineState.text) { isCancelledLine(lineState.text) }
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // The gap after the gutter, then the structural indent (rendered even with no bullet).
        Box(modifier = Modifier.width(EditorConfig.ContentStartGap + indentWidth))
        // Prefix area: tap a checkbox to toggle, long-press any glyph to choose its style.
        if (displayPrefix.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .width(prefixWidth)
                    .then(
                        if (LinePrefixes.hasAnyPrefix(prefix)) {
                            // Tap toggles the checkbox; long-press opens the
                            // glyph menu. We must OWN the whole
                            // gesture — consuming every event for this pointer, not
                            // just the down. The editor's global gesture handler (an
                            // ancestor) re-arms on any still-pressed, un-consumed move
                            // (that's how content cursor-drag / long-press work); if we
                            // left our moves un-consumed it would fire its
                            // long-press-to-select and highlight the first word while
                            // our menu opens. detectTapGestures can't be used here
                            // because it doesn't consume the down until it has
                            // classified the gesture, by which point the ancestor's
                            // long-press has already fired.
                            Modifier.pointerInput(lineState.effectiveId, hasCheckbox) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    val longPress = try {
                                        withTimeout(viewConfiguration.longPressTimeoutMillis) {
                                            consumeUntilRelease(down.id)
                                            false // released before timeout → tap
                                        }
                                    } catch (_: PointerEventTimeoutCancellationException) {
                                        true
                                    }
                                    if (longPress) {
                                        // Open the menu, keep consuming until release so
                                        // the ancestor stays disarmed for this gesture.
                                        glyphMenuOpen = true
                                        consumeUntilRelease(down.id)
                                    } else if (hasCheckbox) {
                                        controller.toggleCheckboxOnLine(lineState.effectiveId)
                                    }
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
            ) {
                if (prefixSelectionRange != null) {
                    PrefixSelectionOverlay(
                        prefix = displayPrefix,
                        selectionRange = prefixSelectionRange,
                        textStyle = textStyle
                    )
                }
                BasicText(
                    text = displayPrefix,
                    modifier = Modifier.alpha(contentAlpha),
                    style = textStyle
                )
                if (LinePrefixes.hasAnyPrefix(prefix)) {
                    DropdownMenu(
                        expanded = glyphMenuOpen,
                        onDismissRequest = { glyphMenuOpen = false }
                    ) {
                        val options = listOf(
                            LinePrefixes.CHECKBOX_UNCHECKED to R.string.glyph_unchecked,
                            LinePrefixes.CHECKBOX_CHECKED to R.string.glyph_checked,
                            LinePrefixes.CHECKBOX_IMPLIED to R.string.glyph_implied,
                            LinePrefixes.CHECKBOX_CANCELLED to R.string.glyph_canceled,
                            LinePrefixes.BULLET to R.string.glyph_bullet,
                            "" to R.string.glyph_plain
                        )
                        for ((glyph, label) in options) {
                            val current = LinePrefixes.getPrefix(lineState.text).orEmpty() == glyph
                            DropdownMenuItem(
                                text = { Text(stringResource(label)) },
                                leadingIcon = { Text(glyph.trim().ifEmpty { "—" }) },
                                trailingIcon = { if (current) Text("✓") },
                                modifier = Modifier.semantics { selected = current },
                                onClick = {
                                    glyphMenuOpen = false
                                    controller.setLineGlyph(lineState.effectiveId, glyph)
                                }
                            )
                        }
                    }
                }
            }
        }

        // Cancelled lines strike through the content text (not the prefix glyph,
        // which stays legible as the state marker — mirrors web).
        val contentTextStyle = if (isCancelled) {
            textStyle.copy(textDecoration = TextDecoration.LineThrough)
        } else {
            textStyle
        }

        // Content area - DirectiveAwareLineInput (directive-aware line editor)
        Box(modifier = Modifier.weight(1f).alpha(contentAlpha)) {
            // Selection overlay behind text (including newline visualization)
            // Use display coordinates since contentTextLayout is for display text
            if ((displayContentSelectionRange != null || selectionIncludesNewline) && contentTextLayout != null) {
                ContentSelectionOverlay(
                    selectionRange = displayContentSelectionRange,
                    contentLength = displayResult.displayText.length,
                    textLayout = contentTextLayout!!,
                    density = density,
                    includesNewline = selectionIncludesNewline,
                    spaceWidth = spaceWidth
                )
            }

            DirectiveAwareLineInput(
                lineIndex = lineIndex,
                lineId = lineState.tempId,
                content = content,
                contentCursor = contentCursorPosition,
                controller = controller,
                isFocused = isFocused,
                hasExternalSelection = hasExternalSelection,
                textStyle = contentTextStyle,
                focusRequester = focusRequester,
                directiveResults = directiveResults,
                onFocusChanged = { focused ->
                    isFocused = focused
                    onFocusChanged(focused)
                },
                onTextLayoutResult = { layout ->
                    contentTextLayout = layout
                    onTextLayoutResult(layout)
                },
                directiveCallbacks = directiveCallbacks,
                buttonCallbacks = buttonCallbacks,
                onSymbolTap = onSymbolTap,
                symbolOverlays = symbolOverlays,
                onTapStarting = onTapStarting,
                lineBranchId = lineBranchId,
                modifier = Modifier.fillMaxWidth()
            )
        }
        controller.state.bandHeaders[lineIndex]?.let { header ->
            BandCaret(header.band, expanded = true,
                onToggle = { controller.state.setBandCollapsed(lineIndex, true, header.band) },
                textStyle = textStyle,
                modifier = Modifier.align(androidx.compose.ui.Alignment.Top))
        }
    }
}

/**
 * Maps a source text range to display text range.
 * Handles directives that may have different lengths in source vs display.
 */
private fun mapSourceRangeToDisplayRange(
    sourceRange: IntRange,
    displayResult: DisplayTextResult
): IntRange {
    if (displayResult.directiveDisplayRanges.isEmpty()) {
        return sourceRange
    }

    val displayStart = mapSourceToDisplayOffset(sourceRange.first, displayResult)
    // For the end, we use last + 1 because ranges are [start, end) exclusive
    val displayEnd = mapSourceToDisplayOffset(sourceRange.last + 1, displayResult)

    return displayStart until displayEnd
}

/**
 * Maps a cursor position from source text to display text.
 */
