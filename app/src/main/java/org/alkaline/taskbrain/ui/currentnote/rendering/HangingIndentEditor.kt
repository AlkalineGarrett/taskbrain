package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.TextStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import org.alkaline.taskbrain.data.isClosedLine
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.ui.DirectiveEditRow
import org.alkaline.taskbrain.ui.currentnote.EditorConfig
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorId
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.InlineEditState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState
import org.alkaline.taskbrain.ui.currentnote.LocalParentShowCompleted
import org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator
import org.alkaline.taskbrain.ui.currentnote.gestures.EMPTY_LINE_LAYOUT
import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberFocusRequestersById
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberLineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo
import org.alkaline.taskbrain.ui.currentnote.gestures.editorPointerInput
import org.alkaline.taskbrain.ui.currentnote.rememberEditorState
import org.alkaline.taskbrain.ui.currentnote.selection.ContextMenuState
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelectionLayer
import org.alkaline.taskbrain.ui.currentnote.selection.GutterSelectionState
import org.alkaline.taskbrain.ui.currentnote.selection.HandleDragState
import org.alkaline.taskbrain.ui.currentnote.selection.HandlePosition
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionBounds
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionContextMenu
import org.alkaline.taskbrain.ui.currentnote.selection.SelectionHandles
import org.alkaline.taskbrain.ui.currentnote.selection.calculateHandlePosition
import org.alkaline.taskbrain.ui.currentnote.selection.createMenuActions
import org.alkaline.taskbrain.ui.currentnote.selection.pickDragAnchor
import org.alkaline.taskbrain.ui.currentnote.selection.rememberGutterSelectionState
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay

// =============================================================================
// Handle Position Calculation
// =============================================================================

/**
 * Calculates and remembers selection handle positions.
 */
@Composable
internal fun rememberHandlePositions(
    state: EditorState,
    lineLayouts: List<LineLayoutInfo>,
    gutterOffsetPx: Float,
    directiveResults: Map<String, DirectiveResult>
): Pair<HandlePosition?, HandlePosition?> {
    fun handlePosition(isStartHandle: Boolean): HandlePosition? {
        if (!state.hasSelection) return null
        val anchor = pickDragAnchor(state.selection, isStartHandle)
        return calculateHandlePosition(
            anchor.anchorOffset, state, lineLayouts,
            forEndHandle = anchor.forEndHandle,
            directiveResults = directiveResults,
        )?.let { pos ->
            pos.copy(offset = Offset(pos.offset.x + gutterOffsetPx, pos.offset.y))
        }
    }

    val startHandlePosition by remember(state.selection, lineLayouts, gutterOffsetPx, directiveResults) {
        derivedStateOf { handlePosition(isStartHandle = true) }
    }
    val endHandlePosition by remember(state.selection, lineLayouts, gutterOffsetPx, directiveResults) {
        derivedStateOf { handlePosition(isStartHandle = false) }
    }

    return startHandlePosition to endHandlePosition
}

// =============================================================================
// Main Editor Composable
// =============================================================================

/**
 * Multi-line text editor with hanging indent support.
 * Each line is rendered with its prefix (tabs + bullet/checkbox) at fixed width,
 * and content that wraps within the remaining space.
 *
 * Features:
 * - Hanging indent: wrapped lines start at the same position as the first line's content
 * - Cross-line text selection via long-press and drag
 * - Bullet and checkbox prefix support
 * - Tab indentation
 */
@Composable
fun HangingIndentEditor(
    text: String,
    onTextChange: (String) -> Unit,
    textStyle: TextStyle = TextStyle(fontSize = EditorConfig.FontSize, color = Color.Black),
    state: EditorState = rememberEditorState(),
    controller: EditorController,
    externalFocusRequester: FocusRequester? = null,
    onEditorFocusChanged: ((Boolean) -> Unit)? = null,
    scrollState: ScrollState? = null,
    showGutter: Boolean = false,
    directiveResults: Map<String, DirectiveResult> = emptyMap(),
    directiveCallbacks: DirectiveCallbacks = DirectiveCallbacks(),
    buttonCallbacks: ButtonCallbacks = ButtonCallbacks(),
    showCompleted: Boolean = true,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlaysProvider: ((lineIndex: Int) -> List<SymbolOverlay>)? = null,
    isDirectiveExpanded: () -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    // NOTE: We intentionally do NOT sync `text` → `state` here via updateFromText.
    //
    // The earlier code had a `remember(text) { if (state.text != text) state.updateFromText(text) }`
    // trap. That trap fired on every recomposition where the parent's `text` prop differed
    // from `state.text`, calling the lossy `updateFromText`. When `state.lines` happened to be
    // empty or stale at that moment, every line was reconstructed with empty branchIds — the root
    // of the content-drop bug observed in production.
    //
    // The state-of-truth flows in one direction only: state → onTextChange → parent. Every place
    // that needs to mutate the editor from outside (loader, directive mutations, alarm redo, etc.)
    // calls `editorState.initFromNoteLines` or `editorState.updateFromText` explicitly with the
    // correct context. The Compose `text` parameter exists for the parent's bookkeeping, not as
    // a back-channel to mutate the editor.
    state.onTextChange = onTextChange

    // Use the provided EditorController - the SINGLE CHANNEL for all state modifications

    // Core state
    val lineCount = state.lines.size
    // Focus requesters keyed by line identity (effectiveId = first noteId or
    // tempId), not by position. Combined with key(effectiveId) on each line
    // composable, this lets Compose preserve focus across reorders — the
    // focused textfield physically moves with its line, so cursor visually
    // follows a move-line operation without an explicit refocus.
    val focusRequestersById = rememberFocusRequestersById(state.lines)
    // Positional view for the index-based render sites below.
    val focusRequesters = state.lines.map { focusRequestersById.getValue(it.effectiveId) }
    val lineLayoutCache = rememberLineLayoutCache(state)

    // UI state
    val gutterSelectionState = rememberGutterSelectionState()

    // Platform state
    val viewConfiguration = LocalViewConfiguration.current
    val density = LocalDensity.current

    // Focus management — hidden lines have no composable, so their FocusRequesters
    // are unattached. Guard here to avoid crashing on requestFocus().
    // Keys on focusVersion (not stateVersion) so passive state bumps — e.g. a
    // toolbar move that doesn't represent a focus intent — don't re-grab IME.
    LaunchedEffect(externalFocusRequester, state.focusVersion) {
        if (state.focusVersion > 0 && state.focusedLineIndex in focusRequesters.indices) {
            val lineTexts = CompletedLineUtils.toTabIndentedTexts(state.lines)
            val hidden = CompletedLineUtils.computeHiddenIndices(lineTexts, showCompleted)
            val effectiveHidden = CompletedLineUtils.computeEffectiveHidden(
                hidden, controller.recentlyCheckedIndices.toSet(), lineTexts
            )
            val targetLine = if (state.focusedLineIndex in effectiveHidden) {
                CompletedLineUtils.nearestVisibleLine(lineTexts, state.focusedLineIndex, effectiveHidden)
            } else {
                state.focusedLineIndex
            }
            if (targetLine in focusRequesters.indices && targetLine !in effectiveHidden) {
                focusRequesters[targetLine].requestFocus()
            }
        }
    }

    // Scroll the focused line into view on explicit request (e.g. after a
    // move-line operation pushed the line off-screen). Leaves one line of
    // context visible. Kept separate from the focus effect so typing/clicks
    // don't fight scroll position.
    val defaultLineContextPx = with(density) { (EditorConfig.FontSize.toDp() * 1.5f).toPx() }
    // NoteTextField wraps this composable with vertical padding, so line yOffsets
    // (positionInParent of EditorContent's Column) are offset from scrollState's
    // coord space by that constant. Without correcting for it, the scroll math
    // is off by VerticalPadding in both directions.
    val scrollOffsetPx = with(density) { EditorConfig.VerticalPadding.toPx() }
    LaunchedEffect(state.scrollIntoViewVersion) {
        if (state.scrollIntoViewVersion == 0 || scrollState == null) return@LaunchedEffect
        // Wait one frame so the move-induced relayout has populated lineLayouts
        // with fresh yOffset/height before we read them.
        withFrameNanos { }
        val idx = state.focusedLineIndex
        fun layoutAt(i: Int) = state.lines.getOrNull(i)?.let { lineLayoutCache.get(it.effectiveId) }
        val layout = layoutAt(idx) ?: return@LaunchedEffect
        if (layout.height <= 0f) return@LaunchedEffect
        val viewport = scrollState.viewportSize
        if (viewport <= 0) return@LaunchedEffect
        val lineTop = (layout.yOffset + scrollOffsetPx).toInt()
        val lineBottom = (layout.yOffset + scrollOffsetPx + layout.height).toInt()
        val viewTop = scrollState.value
        val viewBottom = viewTop + viewport
        // Fall back to a font-derived constant when the adjacent line has no
        // recorded height (it might be hidden — completed lines are zeroed out
        // — or at the document edge).
        val padAbove = (layoutAt(idx - 1)?.height?.takeIf { it > 0f } ?: defaultLineContextPx).toInt()
        val padBelow = (layoutAt(idx + 1)?.height?.takeIf { it > 0f } ?: defaultLineContextPx).toInt()
        when {
            lineTop < viewTop + padAbove -> scrollState.animateScrollTo((lineTop - padAbove).coerceAtLeast(0))
            lineBottom > viewBottom - padBelow -> scrollState.animateScrollTo(lineBottom + padBelow - viewport)
        }
    }

    // Blur the caret when it scrolls out of view. A focused line magnetizes the
    // verticalScroll: Compose auto-brings the focused child back into view on any
    // content resize (show-completed toggle, external reload, completed-line
    // collapse), yanking the viewport to an off-screen caret. Clearing focus the
    // moment the caret leaves the viewport removes that magnet — and dismisses the
    // soft keyboard, which is the intended behavior. The explicit scroll effects
    // above still work: they bring the line INTO view (visible), so they never
    // trip this. Re-emits on every scroll frame (scrollState.value is snapshot
    // state); distinctUntilChanged narrows to the visible↔hidden edges.
    //
    // Debounced (collectLatest + delay): tapping a line near the bottom pops the
    // keyboard, which SHRINKS the viewport and transiently pushes the just-focused
    // line below it before Compose scrolls it back up. Without the delay we'd blur
    // that line the instant the keyboard covered it (keyboard flickers up, then
    // retracts). The delay lets a transient hide resolve — a returning `true`
    // emission cancels the pending blur; a real scroll-away stays hidden and blurs.
    val focusManager = LocalFocusManager.current
    if (scrollState != null) {
        LaunchedEffect(scrollState) {
            snapshotFlow {
                val layout = state.lines.getOrNull(state.focusedLineIndex)
                    ?.let { lineLayoutCache.get(it.effectiveId) }
                val viewport = scrollState.viewportSize
                // Unknown geometry (line not yet measured / hidden) → treat as
                // visible so a stale/empty cache never triggers a spurious blur.
                if (layout == null || layout.height <= 0f || viewport <= 0) return@snapshotFlow true
                val lineTop = layout.yOffset + scrollOffsetPx
                val lineBottom = lineTop + layout.height
                val viewTop = scrollState.value.toFloat()
                val viewBottom = viewTop + viewport
                lineBottom > viewTop && lineTop < viewBottom
            }
                .distinctUntilChanged()
                .collectLatest { visible ->
                    if (!visible) {
                        delay(450) // let a keyboard-driven transient hide settle
                        // Don't blur while a directive is expanded for editing. Its
                        // source editor is a separately-focused field that scrolls
                        // ITSELF into view, which pushes `state.focusedLineIndex` (a
                        // different, stale line — often the title) off-screen. Blurring
                        // here would dismiss the directive editor's keyboard: the
                        // "tap directive → keyboard pops up then collapses" bug.
                        if (isDirectiveExpanded()) return@collectLatest
                        focusManager.clearFocus()
                    }
                }
        }
    }

    // Preserve reading position across a show-completed toggle. Toggling
    // adds/removes completed lines, so the total content height changes a lot; with
    // a plain verticalScroll the pixel offset then points at different content and a
    // long note visibly shifts. We anchor on the topmost visible line that survives
    // the toggle (a NON-completed line — completed lines are the ones that
    // appear/vanish) and, after the relayout, restore the scroll so that line keeps
    // the same on-screen position.
    //
    // The anchor MUST be captured pre-toggle: LaunchedEffect(showCompleted) runs
    // after the relayout, so we can't read the old layout there. Instead we track
    // the top anchor continuously WHILE THE USER SCROLLS (and once when it settles),
    // and freeze it during the toggle — a toggle's programmatic clamp/scrollTo
    // leaves isScrollInProgress=false, so it never overwrites the frozen anchor.
    fun topVisibleAnchor(viewTop: Float): Pair<String, Float>? =
        state.lines.firstNotNullOfOrNull { line ->
            val lay = lineLayoutCache.get(line.effectiveId) ?: return@firstNotNullOfOrNull null
            if (lay.height <= 0f || isClosedLine(line.text)) return@firstNotNullOfOrNull null
            val top = lay.yOffset + scrollOffsetPx
            if (top + lay.height > viewTop) line.effectiveId to (top - viewTop) else null
        }

    var scrollAnchor by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var suppressAnchorTracking by remember { mutableStateOf(false) }
    if (scrollState != null) {
        LaunchedEffect(scrollState) {
            var wasScrolling = false
            snapshotFlow { scrollState.value to scrollState.isScrollInProgress }
                .collect { (value, scrolling) ->
                    // Update while the user drags/flings, plus one final capture the
                    // frame scrolling stops (settled rest position).
                    if (!suppressAnchorTracking && (scrolling || wasScrolling)) {
                        scrollAnchor = topVisibleAnchor(value.toFloat())
                    }
                    wasScrolling = scrolling
                }
        }
    }

    var prevShowCompleted by remember { mutableStateOf(showCompleted) }
    LaunchedEffect(showCompleted) {
        val sc = scrollState
        if (sc == null || showCompleted == prevShowCompleted) {
            prevShowCompleted = showCompleted
            return@LaunchedEffect
        }
        prevShowCompleted = showCompleted
        val anchor = scrollAnchor ?: return@LaunchedEffect
        val anchorId = anchor.first
        val offsetWithinViewport = anchor.second
        // Re-pin continuously as the relayout settles. The cache is snapshot-backed,
        // so snapshotFlow emits the moment the anchor line's yOffset changes (the
        // toggle re-measures lines over several frames on a long note). Correcting on
        // each change keeps the anchor glued to its screen position — a single
        // post-hoc scrollTo would let the wrong position paint for those frames
        // (the jump-then-jump-back flash). Bounded window so we don't fight a
        // subsequent user scroll.
        suppressAnchorTracking = true
        withTimeoutOrNull(500) {
            snapshotFlow { lineLayoutCache.get(anchorId)?.yOffset }
                .collect { newTop ->
                    newTop ?: return@collect
                    val target = (newTop + scrollOffsetPx - offsetWithinViewport)
                        .roundToInt().coerceIn(0, sc.maxValue)
                    if (target != sc.value) sc.scrollTo(target)
                }
        }
        scrollAnchor = topVisibleAnchor(sc.value.toFloat())
        suppressAnchorTracking = false
    }

    val gutterOffsetPx = if (showGutter) with(density) { EditorConfig.GutterWidth.toPx() } else 0f

    CompositionLocalProvider(LocalParentShowCompleted provides showCompleted) {
        EditorSelectionLayer(
            state = state,
            controller = controller,
            lineLayouts = lineLayoutCache.ordered(state.lines),
            gutterOffsetPx = gutterOffsetPx,
            directiveResults = directiveResults,
            modifier = modifier
        ) { selectionConfig ->
            EditorRow(
                state = state,
                controller = controller,
                textStyle = textStyle,
                focusRequesters = focusRequesters,
                cache = lineLayoutCache,
                viewConfiguration = viewConfiguration,
                scrollState = scrollState,
                showGutter = showGutter,
                showCompleted = showCompleted,
                gutterSelectionState = gutterSelectionState,
                contextMenuState = selectionConfig.contextMenuState,
                onEditorFocusChanged = onEditorFocusChanged,
                onSelectionCompleted = selectionConfig.onSelectionCompleted,
                directiveResults = directiveResults,
                directiveCallbacks = directiveCallbacks,
                buttonCallbacks = buttonCallbacks,
                onSymbolTap = onSymbolTap,
                symbolOverlaysProvider = symbolOverlaysProvider
            )
        }
    }
}

@Composable
private fun EditorRow(
    state: EditorState,
    controller: EditorController,
    textStyle: TextStyle,
    focusRequesters: List<FocusRequester>,
    cache: LineLayoutCache,
    viewConfiguration: ViewConfiguration,
    scrollState: ScrollState?,
    showGutter: Boolean,
    showCompleted: Boolean,
    gutterSelectionState: GutterSelectionState,
    contextMenuState: ContextMenuState,
    onEditorFocusChanged: ((Boolean) -> Unit)?,
    onSelectionCompleted: () -> Unit,
    directiveResults: Map<String, DirectiveResult>,
    directiveCallbacks: DirectiveCallbacks,
    buttonCallbacks: ButtonCallbacks,
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlaysProvider: ((lineIndex: Int) -> List<SymbolOverlay>)? = null
) {
    // Track measured heights of directive edit rows (keyed by directive position key)
    val directiveEditHeights = remember { mutableStateMapOf<String, Int>() }

    // Compute hidden/effective-hidden once and pass to both gutter and content
    val lineTexts = CompletedLineUtils.toTabIndentedTexts(state.lines)
    val recentlyCheckedSnapshot = remember(controller.recentlyCheckedIndices.toSet()) {
        controller.recentlyCheckedIndices.toSet()
    }
    val hiddenIndices = remember(lineTexts, showCompleted) {
        CompletedLineUtils.computeHiddenIndices(lineTexts, showCompleted)
    }
    val effectiveHidden = remember(hiddenIndices, recentlyCheckedSnapshot) {
        CompletedLineUtils.computeEffectiveHidden(hiddenIndices, recentlyCheckedSnapshot, lineTexts)
    }

    // Find lines with view directives — parent gutter renders per-view-line boxes instead
    val inlineEditState = LocalInlineEditState.current
    val gutterCoordinator = LocalSelectionCoordinator.current
    val inlineEditLineIndices = remember(directiveResults, lineTexts) {
        state.lines.indices.filter { lineIdx ->
            findViewNoteIdForLine(lineIdx, state, directiveResults) != null
        }.toSet()
    }

    // Density-converted heights for view-line gutter hit testing. Must match
    // the values LineGutter uses for visual layout, or taps drift across notes.
    val density = LocalDensity.current
    val gutterDefaultLineHeight = with(density) { EditorConfig.DefaultLineHeight.toPx() }
    val gutterSeparatorHeight = with(density) { EditorConfig.NoteSeparatorHeight.toPx() }
    val gutterContentTopPadding = with(density) { EditorConfig.ViewContentVerticalPadding.toPx() }

    // Positional snapshot in current line order for the per-frame gutter readers
    // (gutter selection doesn't reorder lines, so a per-composition snapshot is fine).
    val orderedLayouts = cache.ordered(state.lines)

    Row(modifier = Modifier.fillMaxWidth()) {
        if (showGutter) {
            LineGutter(
                lineLayouts = orderedLayouts,
                state = state,
                hiddenIndices = effectiveHidden,
                directiveResults = directiveResults,
                directiveEditHeights = directiveEditHeights,
                inlineEditLineIndices = inlineEditLineIndices,
                onLineSelected = { lineIndex, yPosition ->
                    val coordinator = gutterCoordinator
                    if (lineIndex in inlineEditLineIndices) {
                        val res = resolveViewLineAtY(lineIndex, yPosition, orderedLayouts, inlineEditState, directiveResults, state, gutterDefaultLineHeight, gutterSeparatorHeight, gutterContentTopPadding)
                        if (res != null) {
                            coordinator?.activate(EditorId.View(res.noteId))
                            res.sessionGutter.selectLine(res.viewLineIndex, res.sessionState)
                        }
                    } else {
                        coordinator?.activate(EditorId.Parent)
                        if (lineIndex in effectiveHidden) {
                            selectHiddenBlock(lineIndex, effectiveHidden, gutterSelectionState, state)
                        } else {
                            gutterSelectionState.selectLine(lineIndex, state)
                        }
                    }
                    onSelectionCompleted()
                },
                onLineDragStart = { lineIndex, yPosition ->
                    val coordinator = gutterCoordinator
                    if (lineIndex in inlineEditLineIndices) {
                        val res = resolveViewLineAtY(lineIndex, yPosition, orderedLayouts, inlineEditState, directiveResults, state, gutterDefaultLineHeight, gutterSeparatorHeight, gutterContentTopPadding)
                        if (res != null) {
                            coordinator?.activate(EditorId.View(res.noteId))
                            res.sessionGutter.startDrag(res.viewLineIndex, res.sessionState)
                        }
                    } else {
                        coordinator?.activate(EditorId.Parent)
                        if (lineIndex in effectiveHidden) {
                            selectHiddenBlock(lineIndex, effectiveHidden, gutterSelectionState, state)
                        } else {
                            gutterSelectionState.startDrag(lineIndex, state)
                        }
                    }
                },
                onLineDragUpdate = { lineIndex, yPosition ->
                    if (lineIndex in inlineEditLineIndices) {
                        val res = resolveViewLineAtY(lineIndex, yPosition, orderedLayouts, inlineEditState, directiveResults, state, gutterDefaultLineHeight, gutterSeparatorHeight, gutterContentTopPadding)
                        if (res != null) {
                            res.sessionGutter.extendSelectionToLine(res.viewLineIndex, res.sessionState)
                        }
                    } else if (lineIndex in effectiveHidden) {
                        val blockEnd = findHiddenBlockEnd(lineIndex, effectiveHidden, state.lines.size)
                        gutterSelectionState.extendSelectionToLine(blockEnd, state)
                    } else {
                        gutterSelectionState.extendSelectionToLine(lineIndex, state)
                    }
                },
                onLineDragEnd = {
                    gutterSelectionState.endDrag()
                    inlineEditState?.viewGutterStates?.values?.forEach { it.endDrag() }
                    onSelectionCompleted()
                }
            )
        }

        EditorContent(
            state = state,
            controller = controller,
            textStyle = textStyle,
            focusRequesters = focusRequesters,
            cache = cache,
            viewConfiguration = viewConfiguration,
            scrollState = scrollState,
            lineTexts = lineTexts,
            hiddenIndices = hiddenIndices,
            effectiveHidden = effectiveHidden,
            onCursorPositioned = controller::setCursorFromGlobalOffset,
            onTapOnSelection = contextMenuState::handleTapOnSelection,
            onSelectionCompleted = { onSelectionCompleted() },
            onEditorFocusChanged = onEditorFocusChanged,
            directiveResults = directiveResults,
            directiveCallbacks = directiveCallbacks,
            buttonCallbacks = buttonCallbacks,
            inlineEditLineIndices = inlineEditLineIndices,
            onDirectiveEditHeightMeasured = { key, height -> directiveEditHeights[key] = height },
            onSymbolTap = onSymbolTap,
            symbolOverlaysProvider = symbolOverlaysProvider,
            modifier = Modifier.weight(1f)
        )
    }
}

// =============================================================================
// Hidden Block Selection Helpers
// =============================================================================

/**
 * Finds the end of a contiguous hidden block starting at (or containing) lineIndex.
 */
private fun findHiddenBlockEnd(lineIndex: Int, hiddenIndices: Set<Int>, lineCount: Int): Int {
    var end = lineIndex
    while (end + 1 < lineCount && (end + 1) in hiddenIndices) {
        end++
    }
    return end
}

/**
 * Selects an entire hidden block via gutter gesture.
 * Sets the drag anchor to the block start so dragging extends correctly,
 * and moves focus to the nearest visible line to avoid crashing on
 * unattached FocusRequesters.
 */
private fun selectHiddenBlock(
    lineIndex: Int,
    hiddenIndices: Set<Int>,
    gutterSelectionState: GutterSelectionState,
    state: EditorState
) {
    // Find full contiguous hidden block
    var blockStart = lineIndex
    while (blockStart - 1 >= 0 && (blockStart - 1) in hiddenIndices) {
        blockStart--
    }
    val blockEnd = findHiddenBlockEnd(lineIndex, hiddenIndices, state.lines.size)

    state.selectLineRange(blockStart..blockEnd)
    // Set drag anchor so extending works correctly
    gutterSelectionState.dragStartLine = blockStart

    // Move focus to nearest visible line to avoid crash on unattached FocusRequester
    val lineTexts = CompletedLineUtils.toTabIndentedTexts(state.lines)
    val visibleFocus = CompletedLineUtils.nearestVisibleLine(lineTexts, blockStart, hiddenIndices)
    state.focusedLineIndex = visibleFocus
}

// =============================================================================
// Selection Overlay
// =============================================================================

@Composable
internal fun SelectionOverlay(
    state: EditorState,
    controller: EditorController,
    lineLayouts: List<LineLayoutInfo>,
    handleDragState: HandleDragState,
    startHandlePosition: HandlePosition?,
    endHandlePosition: HandlePosition?,
    contextMenuState: ContextMenuState,
    clipboardManager: ClipboardManager,
    directiveResults: Map<String, DirectiveResult>
) {
    // Selection handles
    if (state.hasSelection) {
        SelectionHandles(
            startPosition = startHandlePosition,
            endPosition = endHandlePosition,
            onStartHandleDrag = { handleDragState.updateSelectionFromDrag(true, it, state, lineLayouts, directiveResults) },
            onEndHandleDrag = { handleDragState.updateSelectionFromDrag(false, it, state, lineLayouts, directiveResults) },
            onStartHandleDragEnd = { handleDragState.resetDragState(true) },
            onEndHandleDragEnd = { handleDragState.resetDragState(false) }
        )
    }

    // Context menu - compute selection bounds for optimal positioning
    val selectionBounds = if (state.hasSelection && startHandlePosition != null && endHandlePosition != null) {
        SelectionBounds(
            startOffset = startHandlePosition.offset,
            endOffset = endHandlePosition.offset,
            startLineHeight = startHandlePosition.lineHeight,
            endLineHeight = endHandlePosition.lineHeight
        )
    } else if (state.hasSelection) {
        // Fallback for selections on hidden lines: find nearest line with a valid layout
        computeFallbackSelectionBounds(state, lineLayouts)
    } else null

    // Route context menu actions to the active editor via SelectionCoordinator
    val coordinatorForOverlay = LocalSelectionCoordinator.current
    val menuState = coordinatorForOverlay?.activeState ?: state
    val menuController = coordinatorForOverlay?.activeController ?: controller

    SelectionContextMenu(
        expanded = contextMenuState.isVisible,
        onDismissRequest = contextMenuState::dismiss,
        menuOffset = contextMenuState.position,
        actions = createMenuActions(
            state = menuState,
            controller = menuController,
            clipboardManager = clipboardManager,
            onDismiss = { contextMenuState.isVisible = false }
        ),
        selectionBounds = selectionBounds
    )
}

/**
 * Computes fallback SelectionBounds when handle positions are null
 * (e.g. selection is entirely on hidden lines). Uses the nearest line
 * with a valid layout as the anchor position.
 */
private fun computeFallbackSelectionBounds(
    state: EditorState,
    lineLayouts: List<LineLayoutInfo>
): SelectionBounds? {
    val (selStartLine, _) = state.getLineAndLocalOffset(state.selection.min)
    // Search outward from selection start for a line with valid layout. The list
    // is positional (aligned to line order), so the index IS the line index.
    val nearestLayout = lineLayouts.withIndex()
        .filter { it.value.textLayoutResult != null }
        .minByOrNull { kotlin.math.abs(it.index - selStartLine) }
        ?.value
        ?: return null
    val y = nearestLayout.yOffset
    val h = nearestLayout.height
    return SelectionBounds(
        startOffset = Offset(0f, y),
        endOffset = Offset(0f, y),
        startLineHeight = h,
        endLineHeight = h
    )
}

// =============================================================================
// Line Layouts
// =============================================================================

// =============================================================================
// Editor Content
// =============================================================================

@Composable
private fun EditorContent(
    state: EditorState,
    controller: EditorController,
    textStyle: TextStyle,
    focusRequesters: List<FocusRequester>,
    cache: LineLayoutCache,
    viewConfiguration: ViewConfiguration,
    scrollState: ScrollState?,
    lineTexts: List<String>,
    hiddenIndices: Set<Int>,
    effectiveHidden: Set<Int>,
    onCursorPositioned: (Int) -> Unit,
    onTapOnSelection: (Offset) -> Unit,
    onSelectionCompleted: () -> Unit,
    onEditorFocusChanged: ((Boolean) -> Unit)?,
    directiveResults: Map<String, DirectiveResult>,
    directiveCallbacks: DirectiveCallbacks,
    buttonCallbacks: ButtonCallbacks,
    onDirectiveEditHeightMeasured: ((directiveKey: String, heightPx: Int) -> Unit)?,
    inlineEditLineIndices: Set<Int> = emptySet(),
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlaysProvider: ((lineIndex: Int) -> List<SymbolOverlay>)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .focusGroup()
            .editorPointerInput(
                state = state,
                layoutsProvider = { cache.ordered(state.lines) },
                longPressTimeoutMillis = viewConfiguration.longPressTimeoutMillis,
                touchSlop = viewConfiguration.touchSlop,
                density = LocalDensity.current.density,
                scrollState = scrollState,
                directiveResults = directiveResults,
                inlineEditLineIndices = inlineEditLineIndices,
                onCursorPositioned = onCursorPositioned,
                onTapOnSelection = onTapOnSelection,
                onSelectionCompleted = { _ -> onSelectionCompleted() },
                onMoveDragUpdate = controller::onMoveDragUpdate,
                onMoveDragCommit = controller::onMoveDragCommit,
                onMoveDragCancel = controller::cancelMoveDrag,
            )
    ) {
        // Observe stateVersion to trigger recomposition when state changes
        @Suppress("UNUSED_VARIABLE")
        val stateTrigger = state.stateVersion

        val displayItems = remember(lineTexts, effectiveHidden) {
            CompletedLineUtils.computeDisplayItemsFromHidden(lineTexts, effectiveHidden)
        }

        // Clear stale layout data for hidden lines so gesture hit-testing can't match them.
        // Without this, hidden lines retain yOffset/height from when they were last rendered,
        // causing taps to map to hidden line indices instead of visible ones.
        remember(effectiveHidden, state.lines.map { it.effectiveId }) {
            for (idx in effectiveHidden) {
                state.lines.getOrNull(idx)?.let { cache.update(it.effectiveId) { EMPTY_LINE_LAYOUT } }
            }
            effectiveHidden
        }
        val recentlyCheckedSnapshot = remember(controller.recentlyCheckedIndices.toSet()) {
            controller.recentlyCheckedIndices.toSet()
        }
        val fadedIndices = remember(hiddenIndices, recentlyCheckedSnapshot) {
            CompletedLineUtils.computeFadedIndices(hiddenIndices, recentlyCheckedSnapshot, lineTexts)
        }

        // Snap focus/selection when lines become newly hidden (e.g. toggling
        // showCompleted, or checking the focused line). Compare by line IDENTITY,
        // not index: a move/reorder shifts the completed (hidden) lines to new
        // indices WITHOUT changing which lines are hidden. An index-based diff
        // reads those relocations as "newly hidden" and wrongly clears the
        // selection you're moving past the completed block. By id, a pure reorder
        // yields an unchanged hidden set, so the effect doesn't fire at all.
        val hiddenIds = effectiveHidden.mapNotNull { state.lines.getOrNull(it)?.effectiveId }.toSet()
        var prevHiddenIds by remember { mutableStateOf<Set<String>>(emptySet()) }
        LaunchedEffect(hiddenIds) {
            val newlyHidden = hiddenIds - prevHiddenIds
            prevHiddenIds = hiddenIds
            if (newlyHidden.isEmpty()) return@LaunchedEffect

            val focusedId = state.lines.getOrNull(state.focusedLineIndex)?.effectiveId
            if (focusedId != null && focusedId in newlyHidden) {
                val newFocus = CompletedLineUtils.nearestVisibleLine(lineTexts, state.focusedLineIndex, effectiveHidden)
                val newFocusLine = state.lines.getOrNull(newFocus)
                if (newFocusLine != null) controller.setCursor(newFocusLine.effectiveId, newFocusLine.cursorPosition)
            }
            if (state.hasSelection) {
                state.clearSelection()
            }
        }

        for (item in displayItems) {
            // Key each row by a STABLE per-line identity so a move (which reorders
            // the list) makes Compose MOVE the row subtree — its TextField,
            // FocusRequester, and cached layout follow the line — rather than reuse
            // the slot by position and flash the previous occupant's indent for a
            // frame. This also makes the id-keyed focusRequestersById actually take
            // effect. Safe now that lineLayouts is id-keyed (Stage 2).
            // Key by `tempId` (NOT effectiveId): on Android the LineState instance
            // survives both a move (Stage 2 rearranges instances) and the post-save
            // sentinel→real remap (same instance), changing only on a full reconcile.
            // effectiveId changes at that remap, which would recreate the row and
            // drop focus/IME after a new line's first save.
            val itemKey: Any = when (item) {
                is CompletedLineUtils.DisplayItem.CompletedPlaceholder ->
                    "ph:" + (state.lines.getOrNull(item.blockStartIndex)?.tempId ?: item.blockStartIndex)
                is CompletedLineUtils.DisplayItem.VisibleLine ->
                    state.lines.getOrNull(item.realIndex)?.tempId ?: "line:${item.realIndex}"
            }
            key(itemKey) {
            when (item) {
                is CompletedLineUtils.DisplayItem.CompletedPlaceholder -> {
                    val blockStart = item.blockStartIndex
                    CompletedPlaceholderRow(
                        count = item.count,
                        indentLevel = item.indentLevel,
                        textStyle = textStyle,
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
                    val lineState = state.lines.getOrNull(index) ?: return@Column
                    // Closed (checked/cancelled) lines render persistently dimmed; the
                    // recently-checked fade (0.4) takes priority so a just-checked item
                    // is clearly the one on its way out.
                    val lineAlpha = when {
                        index in fadedIndices -> 0.4f
                        isClosedLine(lineState.text) -> 0.55f
                        else -> 1f
                    }
                    if (index < focusRequesters.size) {
                        ControlledLineViewWrapper(
                            index = index,
                            lineState = lineState,
                            state = state,
                            controller = controller,
                            textStyle = textStyle,
                            focusRequester = focusRequesters[index],
                            cache = cache,
                            onEditorFocusChanged = onEditorFocusChanged,
                            directiveResults = directiveResults,
                            directiveCallbacks = directiveCallbacks,
                            buttonCallbacks = buttonCallbacks,
                            onSymbolTap = onSymbolTap,
                            symbolOverlays = symbolOverlaysProvider?.invoke(index) ?: emptyList(),
                            alpha = lineAlpha
                        )

                        // Render edit rows for expanded directives on this line
                        val lineContent = lineState.content
                        val lineDirectives = DirectiveFinder.findDirectives(lineContent)
                        for (found in lineDirectives) {
                            val hashKey = DirectiveResult.hashDirective(found.sourceText)
                            val result = directiveResults[hashKey]
                            // Suppress the generic edit row only for a HEALTHY view
                            // (it hosts its own row in ViewDirectiveInlineContent). A
                            // broken view renders as the error overlay with no row, so
                            // it must fall through here — see
                            // DirectiveResult.shouldShowGenericEditRow.
                            if (result != null && result.shouldShowGenericEditRow()) {
                                key(hashKey) {
                                    DirectiveEditRow(
                                        initialText = found.sourceText,
                                        textStyle = textStyle,
                                        errorMessage = result.displayError,
                                        warningMessage = result.warning?.displayMessage,
                                        onRefresh = { newText ->
                                            directiveCallbacks.onViewDirectiveRefresh?.invoke(index, hashKey, found.sourceText, newText)
                                        },
                                        onConfirm = { newText ->
                                            directiveCallbacks.onViewDirectiveConfirm?.invoke(index, hashKey, found.sourceText, newText)
                                        },
                                        onCancel = {
                                            directiveCallbacks.onViewDirectiveCancel?.invoke(index, hashKey, found.sourceText)
                                        },
                                        onHeightMeasured = { height ->
                                            onDirectiveEditHeightMeasured?.invoke(hashKey, height)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * Wrapper that provides ControlledLineView with necessary computed values.
 */
@Composable
private fun ControlledLineViewWrapper(
    index: Int,
    lineState: LineState,
    state: EditorState,
    controller: EditorController,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    cache: LineLayoutCache,
    onEditorFocusChanged: ((Boolean) -> Unit)?,
    directiveResults: Map<String, DirectiveResult> = emptyMap(),
    directiveCallbacks: DirectiveCallbacks = DirectiveCallbacks(),
    buttonCallbacks: ButtonCallbacks = ButtonCallbacks(),
    onSymbolTap: ((lineIndex: Int, charOffsetInLine: Int) -> Unit)? = null,
    symbolOverlays: List<SymbolOverlay> = emptyList(),
    alpha: Float = 1f
) {
    val wrapperCoordinator = LocalSelectionCoordinator.current
    val lineSelection = state.getLineSelection(index)
    val lineEndOffset = state.getLineStartOffset(index) + lineState.text.length
    val selectionIncludesNewline = state.hasSelection &&
        state.selection.min <= lineEndOffset &&
        state.selection.max > lineEndOffset &&
        index < state.lines.lastIndex

    ControlledLineView(
        lineIndex = index,
        lineState = lineState,
        controller = controller,
        textStyle = textStyle,
        focusRequester = focusRequester,
        selectionRange = lineSelection,
        indentLevel = IndentationUtils.getIndentLevel(state.lines, index),
        selectionIncludesNewline = selectionIncludesNewline,
        onFocusChanged = { isFocused ->
            if (isFocused) {
                wrapperCoordinator?.activate(EditorId.Parent)
                controller.markLineFocused(lineState.effectiveId)
                onEditorFocusChanged?.invoke(true)
            }
        },
        onTextLayoutResult = { layoutResult ->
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
        modifier = Modifier
            .fillMaxWidth()
            .alpha(alpha)
            .onGloballyPositioned { coordinates ->
                val pos = coordinates.positionInParent()
                cache.update(lineState.effectiveId) {
                    it.copy(yOffset = pos.y, height = coordinates.size.height.toFloat())
                }
            }
    )
}

/** Resolve Y position within a view-directive parent line to a view-line index. */
private data class ViewLineResolution(
    val viewLineIndex: Int,
    val sessionState: EditorState,
    val sessionGutter: org.alkaline.taskbrain.ui.currentnote.selection.GutterSelectionState,
    val noteId: String
)

/** Resolve Y position within a view-directive parent line to a view-line index.
 *  Iterates all notes in the view to find which note the Y position falls in.
 *
 *  `defaultLineHeight` and `separatorHeightPx` must be the same density-converted
 *  values the visual `LineGutter` uses (`EditorConfig.DefaultLineHeight.toPx()` and
 *  `EditorConfig.NoteSeparatorHeight.toPx()`); otherwise the resolver and the
 *  rendered boxes drift line-by-line down the embedded view. */
private fun resolveViewLineAtY(
    parentLineIndex: Int,
    yPosition: Float,
    parentLineLayouts: List<LineLayoutInfo>,
    inlineEditState: InlineEditState?,
    directiveResults: Map<String, DirectiveResult>,
    parentState: EditorState,
    defaultLineHeight: Float,
    separatorHeightPx: Float,
    contentTopPaddingPx: Float
): ViewLineResolution? {
    if (inlineEditState == null) return null
    val viewNotes = findViewNotesForLine(parentLineIndex, parentState, directiveResults)
    if (viewNotes.isNullOrEmpty()) return null

    val parentLayout = parentLineLayouts.getOrNull(parentLineIndex) ?: return null
    val relativeY = yPosition - parentLayout.yOffset
    val metrics = computeViewLayoutMetrics(viewNotes, inlineEditState, parentLayout.height, separatorHeightPx, defaultLineHeight, contentTopPaddingPx)
    var adjustedY = relativeY - metrics.topGap

    for ((noteIdx, note) in viewNotes.withIndex()) {
        if (noteIdx > 0) {
            if (adjustedY < separatorHeightPx) {
                val prevNote = viewNotes[noteIdx - 1]
                return resolveToLastLine(prevNote, inlineEditState)
            }
            adjustedY -= separatorHeightPx
        }

        val layouts = inlineEditState.viewLineLayouts[note.id]
        val session = inlineEditState.viewSessions[note.id] ?: continue
        val gutter = inlineEditState.viewGutterStates[note.id] ?: continue
        val noteState = session.editorState

        if (adjustedY < metrics.noteHeights[noteIdx]) {
            // Resolve the tap against the SAME rows the visual gutter draws for this
            // note (shared computeGutterRows) — collapsed hidden blocks and measured
            // heights identical to display, so a tap can't resolve to the wrong line.
            val rows = computeGutterRows(
                CompletedLineUtils.toTabIndentedTexts(noteState.lines), layouts ?: emptyList(), session.controller.hiddenIndices, defaultLineHeight
            )
            var accumulatedY = 0f
            for (row in rows) {
                if (adjustedY < accumulatedY + row.height) {
                    return ViewLineResolution(row.startIndex, noteState, gutter, note.id)
                }
                accumulatedY += row.height
            }
            return ViewLineResolution(rows.lastOrNull()?.startIndex ?: 0, noteState, gutter, note.id)
        }
        adjustedY -= metrics.noteHeights[noteIdx]
    }

    return resolveToLastLine(viewNotes.last(), inlineEditState)
}

private fun resolveToLastLine(
    note: org.alkaline.taskbrain.data.Note,
    inlineEditState: InlineEditState
): ViewLineResolution? {
    val session = inlineEditState.viewSessions[note.id] ?: return null
    val gutter = inlineEditState.viewGutterStates[note.id] ?: return null
    return ViewLineResolution(
        session.editorState.lines.lastIndex.coerceAtLeast(0),
        session.editorState,
        gutter,
        note.id
    )
}


