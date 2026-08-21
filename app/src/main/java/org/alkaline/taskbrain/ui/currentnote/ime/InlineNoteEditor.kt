package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.directives.onceAwareKey
import org.alkaline.taskbrain.dsl.ui.DirectiveEditRow
import org.alkaline.taskbrain.ui.currentnote.InlineEditSession
import org.alkaline.taskbrain.ui.currentnote.collectBlurOnScrollOut
import org.alkaline.taskbrain.ui.currentnote.LocalInlineButtonExecutor
import org.alkaline.taskbrain.ui.currentnote.LocalNavigateToNote
import org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState
import org.alkaline.taskbrain.ui.currentnote.LocalParentScrollState
import org.alkaline.taskbrain.ui.currentnote.LocalParentShowCompleted
import org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator
import org.alkaline.taskbrain.ui.currentnote.gestures.EMPTY_LINE_LAYOUT
import org.alkaline.taskbrain.ui.currentnote.gestures.editorPointerInput
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberFocusRequestersById
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberLineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.rendering.CompletedPlaceholderRow
import org.alkaline.taskbrain.ui.currentnote.rendering.isLineInSelection
import org.alkaline.taskbrain.ui.currentnote.rendering.EditorLineItem
import org.alkaline.taskbrain.ui.currentnote.rendering.ButtonCallbacks
import org.alkaline.taskbrain.ui.currentnote.rendering.DirectiveCallbacks
import org.alkaline.taskbrain.ui.currentnote.selection.EditorSelectionLayer
import org.alkaline.taskbrain.ui.currentnote.selection.rememberGutterSelectionState
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.LocalAlarmSymbolTapHandler
import org.alkaline.taskbrain.ui.currentnote.resolveAlarmSymbolTap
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
@OptIn(ExperimentalFoundationApi::class)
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

    // Tapping an alarm chip in an embedded note opens the same dialog as the main
    // editor. Resolve the tap against THIS session's editorState/directiveResults, and
    // pass the session so the dialog targets this note's controller on save/convert.
    val alarmTapHandler = LocalAlarmSymbolTapHandler.current
    val onSymbolTapCallback: ((Int, Int) -> Unit)? = alarmTapHandler?.let { handler ->
        { lineIndex: Int, charOffsetInLine: Int ->
            resolveAlarmSymbolTap(editorState, directiveResults, lineIndex, charOffsetInLine)
                ?.let { handler(it, session) }
        }
    }

    @Suppress("UNUSED_VARIABLE")
    val stateTrigger = editorState.stateVersion

    // Per-line focus requesters keyed by line identity (effectiveId), not
    // position — combined with key(tempId) on each row, the focused textfield
    // physically moves with its line across a reorder. Shared with the main
    // editor (see rememberFocusRequestersById); read by id below.
    val lineCount = editorState.lines.size
    val focusRequestersById = rememberFocusRequestersById(editorState.lines)

    // Scroll-into-view for the embedded editor. It owns no scroll surface (the parent
    // note's verticalScroll does), so a move/focus-restore request bubbles up via a
    // BringIntoViewRequester attached to the focused line — Compose walks up and scrolls
    // the parent. The main editor scrolls its own scrollState instead (HangingIndentEditor).
    val scrollIntoViewRequester = remember { BringIntoViewRequester() }

    // Blur-on-scroll-out: the parent's scrollState (this editor owns none) + the focused
    // line's window bounds let us dismiss the caret/keyboard when it scrolls out of view,
    // matching the main editor. Coords are captured on the focused row below.
    val parentScrollState = LocalParentScrollState.current
    val blurFocusManager = LocalFocusManager.current
    var focusedLineCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    // Button-directive execution for this embedded note — routed to the host VM's
    // executeButton with THIS session's noteId as the target, so a `{button}` inside a
    // viewed note runs against that note (main-editor parity). Null in display-only hosts.
    val buttonExecutor = LocalInlineButtonExecutor.current
    // Note-link tap → navigate, same handler the main editor uses (bridged via a
    // composition local since this editor has no param path). Without this, a note-link
    // in an embedded note is non-tappable (DirectiveOverlayText gates link boxes on a
    // non-null onLinkTap) — a main/embedded parity gap.
    val navigateToNote = LocalNavigateToNote.current
    val buttonCallbacks = buttonExecutor?.let { exec ->
        ButtonCallbacks(
            onClick = { directiveKey, buttonVal, sourceText ->
                exec.execute(session.noteId, directiveKey, buttonVal, sourceText)
            },
            executionStates = exec.executionStates,
            errors = exec.errors,
        )
    } ?: ButtonCallbacks.None

    // Built ONCE (remembered) and shared by every line, like the main editor's
    // rememberDirectiveCallbacks — none of these lambdas capture per-line state (their
    // args arrive at call time), so constructing a fresh bundle per line per recompose
    // would be pure waste. Every field is listed explicitly (DirectiveCallbacks has no
    // defaults) so this embedded bundle can't silently drift from the main editor's
    // factory. A NESTED view directive's SOURCE edits (confirm/cancel/refresh/edit) act
    // on one of THIS session's lines, so they route through the same inlineEditState path
    // the generic DirectiveEditRow uses below — not the main editor's VM factory.
    val directiveCallbacks = remember(inlineEditState, navigateToNote) {
        val toggleExpanded: (String, String) -> Unit = { directiveKey, _ ->
            inlineEditState?.toggleDirectiveExpanded(directiveKey)
        }
        DirectiveCallbacks(
            onDirectiveTap = toggleExpanded,
            onViewEditDirective = toggleExpanded,
            onViewDirectiveRefresh = { _, directiveKey, _, newText ->
                inlineEditState?.refreshDirective(directiveKey, newText)
            },
            onViewDirectiveConfirm = { lineIndex, directiveKey, sourceText, newText ->
                inlineEditState?.confirmDirective(lineIndex, directiveKey, sourceText, newText)
            },
            onViewDirectiveCancel = { _, directiveKey, _ ->
                inlineEditState?.collapseDirective(directiveKey)
            },
            // Saving a note nested two views deep is recursive inline editing we don't
            // support (no save path for a third note). Explicit null per the no-default
            // contract, so the boundary is visible rather than silently omitted.
            onViewNoteTap = null,
            onNavigateToNote = navigateToNote,
        )
    }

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

    // Bring the focused line into view on an explicit request (move-line, focus restore).
    // Wait a frame so the move-induced relayout has attached the requester to the moved
    // line's new position before we scroll (mirrors the main editor's frame wait).
    LaunchedEffect(editorState.scrollIntoViewVersion) {
        if (editorState.scrollIntoViewVersion == 0) return@LaunchedEffect
        withFrameNanos { }
        runCatching { scrollIntoViewRequester.bringIntoView() }
    }

    // Blur the caret (dismiss the keyboard) when THIS editor's focused line scrolls out
    // of the parent viewport — parity with the main editor's blur-on-scroll-out. Keyed on
    // isEditorFocused so ONLY the focused embedded session subscribes: scrolling while
    // editing the main note or another embedded note does no per-frame work here and can't
    // clear their focus. Debounced (transient keyboard-driven hides) and skipped while a
    // directive is expanded (its own field is separately focused), mirroring HangingIndentEditor.
    // Visibility uses the focused line's boundsInWindow rather than the main editor's
    // lineLayoutCache yOffset math: the cache's yOffset is in THIS editor's local coord
    // space (not the parent scroll's), so a clip-based window test avoids translating the
    // embedded editor's offset within the parent scroll content on every frame.
    if (parentScrollState != null && isEditorFocused) {
        LaunchedEffect(parentScrollState, session, isEditorFocused) {
            snapshotFlow {
                val coords = focusedLineCoords?.takeIf { it.isAttached } ?: return@snapshotFlow true
                @Suppress("UNUSED_EXPRESSION") parentScrollState.value // re-evaluate each scroll frame
                coords.boundsInWindow().height > 1f // clipped out of the scroll viewport → not visible
            }.collectBlurOnScrollOut(
                blurFocusManager,
                skipBlur = { session.expandedDirectiveKeys.isNotEmpty() },
            )
        }
    }

    LaunchedEffect(session.expandedDirectiveKeys) {
        if (session.isCollapsingDirective) {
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
                    // Visible if in the hopper set OR a freshly-inserted (not-yet-
                    // saved) line, so a line typed in the hopper stays visible until
                    // save (Step 3d insert-after); the re-derive folds it in on save.
                    id !in hopperVisibleIds && editorState.isSavedBranchId(id)
                }
                .toSet()
            parentShowCompleted == false -> CompletedLineUtils.computeHiddenIndices(lineTexts, false)
            else -> emptySet()
        }
    }
    val recentlyCheckedSnapshot = remember(controller.recentlyCheckedIndices.toSet()) {
        controller.recentlyCheckedIndices.toSet()
    }
    // Single arbiter for the completed-line display (effective-hidden + faded +
    // displayItems) — same helper the derivation is single-sourced through. The faded
    // set is the grayed-until-save overlay EditorLineItem turns into the dim alpha; a
    // hopper consolidates all hidden lines into one trailing placeholder (no fade).
    val completed = remember(hiddenIndices, recentlyCheckedSnapshot, lineTexts, hopperVisibleIds) {
        CompletedLineUtils.computeCompletedDisplay(
            hiddenIndices, recentlyCheckedSnapshot, lineTexts, isHopper = hopperVisibleIds != null,
        )
    }
    val effectiveHidden = completed.effectiveHidden
    val fadedIndices = completed.fadedIndices
    val displayItems = completed.displayItems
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
            for ((itemIdx, item) in displayItems.withIndex()) {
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
                        // Highlight when any line in the collapsed block [blockStart, blockEnd)
                        // is gutter-selected — same range the gutter box and the main editor
                        // use. Hopper mode has no gutter selection; the row suppresses the
                        // highlight there (see CompletedPlaceholderRow).
                        val blockEnd = CompletedLineUtils.blockEndExclusive(displayItems, itemIdx, editorState.lines.size)
                        CompletedPlaceholderRow(
                            count = item.count,
                            indentLevel = item.indentLevel,
                            textStyle = textStyle,
                            hopper = hopperVisibleIds != null,
                            isSelected = (blockStart until blockEnd).any { isLineInSelection(it, editorState) },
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

                        EditorLineItem(
                            index = index,
                            lineState = lineState,
                            state = editorState,
                            controller = controller,
                            textStyle = textStyle,
                            focusRequester = focusRequestersById.getValue(lineState.effectiveId),
                            cache = lineLayoutCache,
                            alpha = CompletedLineUtils.completedLineAlpha(index, fadedIndices, lineState.text),
                            onLineFocused = { pendingFocusLineIndex = -1 },
                            onTapStarting = { pendingFocusLineIndex = index },
                            directiveResults = directiveResults,
                            directiveCallbacks = directiveCallbacks,
                            buttonCallbacks = buttonCallbacks,
                            symbolOverlays = symbolOverlaysLookup(lineState.content),
                            onSymbolTap = onSymbolTapCallback,
                            // Attach the scroll requester + visibility probe to the
                            // focused line by IDENTITY, not index — a move/split permutes
                            // line positions, so an index gate could target the wrong row
                            // ("position is not identity", CLAUDE.md).
                            rowModifier = if (lineState.effectiveId == editorState.focusedLineId) {
                                Modifier
                                    .bringIntoViewRequester(scrollIntoViewRequester)
                                    .onGloballyPositioned { focusedLineCoords = it }
                            } else {
                                Modifier
                            },
                        )

                        // Expanded directive editors below this line — MULTIPLE may be
                        // open at once (main-editor parity). The directive key is the
                        // content-hash-based `onceAwareKey` (NOT a "lineId:offset" — that
                        // was the earlier bug), so associate each of THIS line's directives
                        // with the expanded set by recomputing that same key, exactly like
                        // the main editor recomputes `hashDirective`. Guarded on the set so a
                        // line with no open rows skips the per-line findDirectives + hash.
                        if (session.expandedDirectiveKeys.isNotEmpty()) {
                            for (found in DirectiveFinder.findDirectives(lineState.content)) {
                                val dirKey = onceAwareKey(found.sourceText, lineState.branchIds.firstOrNull())
                                if (dirKey !in session.expandedDirectiveKeys) continue
                                val result = directiveResults[dirKey]
                                key(dirKey) {
                                    DirectiveEditRow(
                                        initialText = found.sourceText,
                                        textStyle = textStyle,
                                        errorMessage = result?.displayError,
                                        warningMessage = result?.warning?.displayMessage,
                                        onRefresh = { currentText ->
                                            inlineEditState?.refreshDirective(dirKey, currentText)
                                        },
                                        onConfirm = { newText ->
                                            inlineEditState?.confirmDirective(index, dirKey, found.sourceText, newText)
                                        },
                                        onCancel = { inlineEditState?.collapseDirective(dirKey) }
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
