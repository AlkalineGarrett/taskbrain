package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.dsl.ui.DirectiveEditRow
import org.alkaline.taskbrain.ui.currentnote.InlineEditSession
import org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState
import org.alkaline.taskbrain.ui.currentnote.LocalParentShowCompleted
import org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator
import org.alkaline.taskbrain.ui.currentnote.gestures.EMPTY_LINE_LAYOUT
import org.alkaline.taskbrain.ui.currentnote.gestures.editorPointerInput
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberFocusRequestersById
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberLineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.rendering.CompletedPlaceholderRow
import org.alkaline.taskbrain.ui.currentnote.rendering.ControlledLineView
import org.alkaline.taskbrain.ui.currentnote.rendering.DirectiveCallbacks
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelectionLayer
import org.alkaline.taskbrain.ui.currentnote.selection.rememberGutterSelectionState
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.alkaline.taskbrain.ui.currentnote.util.LocalSymbolOverlaysProvider

/**
 * Inline editor for a note within a view directive.
 * Uses the InlineEditSession's EditorState and EditorController for full editing support.
 * Commands from CommandBar route to this controller when active.
 *
 * Uses focusGroup() to track focus at the editor level — focus loss is only reported
 * when focus leaves the entire editor, not when it moves between lines.
 *
 * Each line has its own FocusRequester and IME connection for proper line move support.
 *
 * Renders directives properly — collapsed by default, tappable to expand directive editor.
 * Shows DirectiveEditRow below lines with expanded directives.
 */
@Composable
internal fun InlineNoteEditor(
    session: InlineEditSession,
    textStyle: TextStyle,
    onFocusChanged: (Boolean) -> Unit,
    /** Whether to auto-focus on mount. False for display mode to prevent unwanted editing. */
    autoFocus: Boolean = true,
    modifier: Modifier = Modifier
) {
    val editorState = session.editorState
    val controller = session.controller
    val directiveResults = session.directiveResults
    val inlineEditState = LocalInlineEditState.current
    val symbolOverlaysLookup = LocalSymbolOverlaysProvider.current

    val expandedDirectiveKey = session.expandedDirectiveKey
    val expandedDirectiveSourceText = session.expandedDirectiveSourceText

    @Suppress("UNUSED_VARIABLE")
    val stateTrigger = editorState.stateVersion

    // Per-line focus requesters keyed by line identity (effectiveId), not
    // position — combined with key(tempId) on each row, the focused textfield
    // physically moves with its line across a reorder. Shared with the main
    // editor (see rememberFocusRequestersById); read by id below.
    val lineCount = editorState.lines.size
    val focusRequestersById = rememberFocusRequestersById(editorState.lines)

    var isEditorFocused by remember { mutableStateOf(false) }
    // Track line count at last focus gain — if it changed when focus is lost,
    // it's a structural edit (backspace/enter), not the user leaving the editor.
    var lineCountAtFocusGain by remember { mutableIntStateOf(lineCount) }
    // Track focus guard version at last focus gain — if it changed when focus is lost,
    // a guarded operation (e.g. line move) caused transient focus loss.
    val selectionCoordinator = LocalSelectionCoordinator.current
    var guardVersionAtFocusGain by remember { mutableIntStateOf(selectionCoordinator?.focusGuardVersion ?: 0) }

    // Line layouts for gutter hit-testing / selection handles, keyed by line
    // identity so a measured layout follows its line across a reorder (mirrors
    // the main editor — Stage 2/7). `orderedLayouts` is the positional view the
    // gutter and gesture consumers still read by index.
    val lineLayoutCache = rememberLineLayoutCache(editorState)
    val orderedLayouts = lineLayoutCache.ordered(editorState.lines)
    val gutterSelectionState = rememberGutterSelectionState()

    // Track which line is expecting focus from a tap (to prevent false focus loss)
    var pendingFocusLineIndex by remember { mutableIntStateOf(-1) }

    // Key on focusVersion — passive stateVersion bumps (content sync from
    // an external snapshot, view-directive resync) shouldn't re-grab IME.
    // mountVersion lets us distinguish real focus intents (focusVersion >
    // mount) from the initial composition (already > 0 from prior use).
    val mountVersion = remember(session) { editorState.focusVersion }
    LaunchedEffect(editorState.focusedLineId, editorState.focusVersion) {
        val isUserTap = editorState.focusVersion > mountVersion
        if (isUserTap) {
            try {
                focusRequestersById[editorState.focusedLineId]?.requestFocus()
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(expandedDirectiveKey) {
        if (expandedDirectiveKey == null && session.isCollapsingDirective) {
            try {
                focusRequestersById[editorState.focusedLineId]?.requestFocus()
            } catch (_: Exception) {
                session.clearCollapsingFlag()
            }
        }
    }

    LaunchedEffect(autoFocus) {
        if (!autoFocus) return@LaunchedEffect
        try {
            focusRequestersById[editorState.focusedLineId]?.requestFocus()
        } catch (_: Exception) {}
    }

    // Publish the current ordered layouts for the cross-editor gutter (LineGutter
    // reads viewLineLayouts[noteId] positionally). `orderedLayouts` is a fresh
    // derived list rather than the old live mutableStateList, so it must be
    // re-published on change. Keying the effect on the list dedupes to *structural*
    // changes (List + LineLayoutInfo have value equality) — so the gutter only
    // recomposes when a measurement actually changed, not on every keystroke.
    LaunchedEffect(orderedLayouts) {
        inlineEditState?.viewLineLayouts?.set(session.noteId, orderedLayouts)
    }
    // Gutter state is keyed by noteId so it survives session transitions; remove
    // both on dispose to prevent leaks across long-lived inline edit state when
    // notes drop out of view.
    DisposableEffect(inlineEditState, session.noteId) {
        inlineEditState?.viewGutterStates?.set(session.noteId, gutterSelectionState)
        onDispose {
            inlineEditState?.viewLineLayouts?.remove(session.noteId)
            inlineEditState?.viewGutterStates?.remove(session.noteId)
        }
    }

    // The parent editor's showCompleted overrides this embedded note's own setting.
    // When opened standalone (no parent context), parentShowCompleted is null and we
    // leave hidden indices empty.
    val parentShowCompleted = LocalParentShowCompleted.current
    val lineTexts = CompletedLineUtils.toTabIndentedTexts(editorState.lines)
    // Hopper (Phase 7 Step 3): hide every line whose head branchId isn't in the
    // visible set (the label + first-N-unchecked subtrees). Supersedes the
    // showCompleted filter — the hopper already excludes checked items. The window
    // is FROZEN here — it advances only at save (CurrentNoteViewModel.saveAll calls
    // recomputeHopperVisibleIds), so checking a line keeps it visible in place
    // until save rather than popping the next item in.
    val hopperVisibleIds = session.hopperVisibleIds
    val hiddenIndices = remember(lineTexts, parentShowCompleted, hopperVisibleIds) {
        when {
            hopperVisibleIds != null -> editorState.lines.indices
                .filter {
                    val id = editorState.lines[it].branchIds.firstOrNull() ?: ""
                    // Visible if in the hopper set OR a freshly-inserted (sentinel)
                    // line, so a line typed in the hopper stays visible until save
                    // (Step 3d insert-after); the re-derive folds it in on save.
                    id !in hopperVisibleIds && !BranchIdSentinel.isSentinel(id)
                }
                .toSet()
            parentShowCompleted == false -> CompletedLineUtils.computeHiddenIndices(lineTexts, false)
            else -> emptySet()
        }
    }
    val recentlyCheckedSnapshot = remember(controller.recentlyCheckedIndices.toSet()) {
        controller.recentlyCheckedIndices.toSet()
    }
    val effectiveHidden = remember(hiddenIndices, recentlyCheckedSnapshot, lineTexts) {
        CompletedLineUtils.computeEffectiveHidden(hiddenIndices, recentlyCheckedSnapshot, lineTexts)
    }
    val displayItems = remember(lineTexts, effectiveHidden, hopperVisibleIds) {
        // A hopper consolidates ALL hidden lines into one trailing "(N more)" so
        // an interspersed checked sibling can't fragment the list into mid-list
        // placeholders during the re-derive/reorder churn (see the function docs).
        if (hopperVisibleIds != null)
            CompletedLineUtils.computeDisplayItemsForHopper(lineTexts, effectiveHidden)
        else
            CompletedLineUtils.computeDisplayItemsFromHidden(lineTexts, effectiveHidden)
    }
    controller.hiddenIndices = effectiveHidden
    // Clear stale layout data for hidden lines so gesture hit-testing can't match them.
    remember(effectiveHidden) {
        for (idx in effectiveHidden) {
            editorState.lines.getOrNull(idx)?.let { lineLayoutCache.update(it.effectiveId) { EMPTY_LINE_LAYOUT } }
        }
        effectiveHidden
    }

    val viewConfiguration = LocalViewConfiguration.current

    EditorSelectionLayer(
        state = editorState,
        controller = controller,
        lineLayouts = orderedLayouts,
        directiveResults = directiveResults
    ) { selectionConfig ->

        Column(
            modifier = modifier
                .focusGroup()
                .editorPointerInput(
                    state = editorState,
                    layoutsProvider = { lineLayoutCache.ordered(editorState.lines) },
                    longPressTimeoutMillis = viewConfiguration.longPressTimeoutMillis,
                    touchSlop = viewConfiguration.touchSlop,
                    density = LocalDensity.current.density,
                    scrollState = null,
                    directiveResults = emptyMap(),
                    onCursorPositioned = controller::setCursorFromGlobalOffset,
                    onTapOnSelection = selectionConfig.contextMenuState::handleTapOnSelection,
                    onSelectionCompleted = { _ -> selectionConfig.onSelectionCompleted() },
                    onMoveDragUpdate = controller::onMoveDragUpdate,
                    onMoveDragCommit = controller::onMoveDragCommit,
                    onMoveDragCancel = controller::cancelMoveDrag,
                )
                .onFocusChanged { focusState ->
                    val wasFocused = isEditorFocused
                    isEditorFocused = focusState.hasFocus
                    if (focusState.hasFocus && !wasFocused) {
                        lineCountAtFocusGain = editorState.lines.size
                        guardVersionAtFocusGain = selectionCoordinator?.focusGuardVersion ?: 0
                        onFocusChanged(true)
                    } else if (!focusState.hasFocus && wasFocused) {
                        val lineCountChanged = editorState.lines.size != lineCountAtFocusGain
                        val guardVersionChanged = (selectionCoordinator?.focusGuardVersion ?: 0) != guardVersionAtFocusGain
                        if (pendingFocusLineIndex >= 0 || lineCountChanged || guardVersionChanged) {
                            // Suppress transient focus loss from line moves or guarded operations
                        } else {
                            onFocusChanged(false)
                        }
                    }
                }
        ) {
            // Render lines using DisplayItem so completed subtrees collapse into a
            // "(N completed)" placeholder when the parent's showCompleted is false —
            // mirroring HangingIndentEditor's main-editor behavior.
            for (item in displayItems) {
                // Defensive: skip a visible line whose backing LineState is gone.
                // Done via the (non-inline) for-loop `continue`, NOT a return@key
                // out of the inline key{} lambda below — D8 cannot represent a
                // non-local return from a @Composable inline lambda in dex format.
                // realIndex comes from the current lines list, so this ~never fires.
                if (item is CompletedLineUtils.DisplayItem.VisibleLine &&
                    item.realIndex !in editorState.lines.indices
                ) continue

                // Key each row by a STABLE per-line identity (tempId) so a move
                // makes Compose MOVE the row subtree — its TextField, FocusRequester,
                // and cached layout follow the line — rather than reuse the slot by
                // position (mirrors HangingIndentEditor Stage 3). tempId survives a
                // move AND the sentinel→real save on the same LineState instance,
                // where effectiveId would change and drop focus/IME.
                val itemKey: Any = when (item) {
                    is CompletedLineUtils.DisplayItem.CompletedPlaceholder ->
                        "ph:" + (editorState.lines.getOrNull(item.blockStartIndex)?.tempId ?: item.blockStartIndex)
                    is CompletedLineUtils.DisplayItem.VisibleLine ->
                        editorState.lines.getOrNull(item.realIndex)?.tempId ?: "line:${item.realIndex}"
                }
                key(itemKey) {
                when (item) {
                    is CompletedLineUtils.DisplayItem.CompletedPlaceholder -> {
                        val blockStart = item.blockStartIndex
                        CompletedPlaceholderRow(
                            count = item.count,
                            indentLevel = item.indentLevel,
                            textStyle = textStyle,
                            hopper = hopperVisibleIds != null,
                            onHeightMeasured = { height ->
                                editorState.lines.getOrNull(blockStart)?.let { line ->
                                    if (lineLayoutCache.get(line.effectiveId)?.height != height) {
                                        lineLayoutCache.update(line.effectiveId) { it.copy(height = height) }
                                    }
                                }
                            }
                        )
                    }
                    is CompletedLineUtils.DisplayItem.VisibleLine -> {
                        val index = item.realIndex
                        // In-bounds guaranteed by the continue guard at the loop top.
                        val lineState = editorState.lines[index]
                        val lineSelection = editorState.getLineSelection(index)
                        val lineEndOffset = editorState.getLineStartOffset(index) + lineState.text.length
                        val selectionIncludesNewline = editorState.hasSelection &&
                            editorState.selection.min <= lineEndOffset &&
                            editorState.selection.max > lineEndOffset &&
                            index < editorState.lines.lastIndex

                        ControlledLineView(
                            lineIndex = index,
                            lineState = lineState,
                            controller = controller,
                            textStyle = textStyle,
                            focusRequester = focusRequestersById.getValue(lineState.effectiveId),
                            selectionRange = lineSelection,
                            indentLevel = IndentationUtils.getIndentLevel(editorState.lines, index),
                            selectionIncludesNewline = selectionIncludesNewline,
                            onFocusChanged = { isFocused ->
                                if (isFocused) {
                                    pendingFocusLineIndex = -1
                                    controller.markLineFocused(lineState.effectiveId)
                                }
                            },
                            onTextLayoutResult = { layoutResult ->
                                lineLayoutCache.update(lineState.effectiveId) { it.copy(textLayoutResult = layoutResult) }
                            },
                            onPrefixWidthMeasured = { prefixWidthPx ->
                                lineLayoutCache.update(lineState.effectiveId) { it.copy(prefixWidthPx = prefixWidthPx) }
                            },
                            symbolOverlays = symbolOverlaysLookup(lineState.content),
                            directiveResults = directiveResults,
                            directiveCallbacks = DirectiveCallbacks(
                                onDirectiveTap = { directiveKey, sourceText ->
                                    inlineEditState?.toggleDirectiveExpanded(directiveKey, sourceText)
                                }
                            ),
                            onTapStarting = {
                                pendingFocusLineIndex = index
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coordinates ->
                                    val pos = coordinates.positionInParent()
                                    val h = coordinates.size.height.toFloat()
                                    lineLayoutCache.update(lineState.effectiveId) {
                                        it.copy(yOffset = pos.y, height = h)
                                    }
                                }
                        )

                        // Expanded directive editor below this line. Directive keys
                        // are "lineId:startOffset" (DirectiveFinder.directiveKey) —
                        // match by this line's id, NOT its index (the old "$index:"
                        // check never matched an id-based key, so this row never
                        // rendered).
                        val expandedOnThisLine = expandedDirectiveKey?.startsWith("${lineState.effectiveId}:") == true
                        if (expandedOnThisLine && expandedDirectiveSourceText != null) {
                            val result = directiveResults[expandedDirectiveKey]
                            DirectiveEditRow(
                                initialText = expandedDirectiveSourceText,
                                textStyle = textStyle,
                                errorMessage = result?.displayError,
                                warningMessage = result?.warning?.displayMessage,
                                onRefresh = { currentText ->
                                    inlineEditState?.refreshDirective(expandedDirectiveKey, currentText)
                                },
                                onConfirm = { newText ->
                                    inlineEditState?.confirmDirective(
                                        index, expandedDirectiveKey,
                                        expandedDirectiveSourceText, newText
                                    )
                                },
                                onCancel = { inlineEditState?.collapseDirective() }
                            )
                        }
                    }
                }
                }
            }
        }
    }
}
