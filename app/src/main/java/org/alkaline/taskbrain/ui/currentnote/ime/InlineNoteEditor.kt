package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import org.alkaline.taskbrain.ui.currentnote.rendering.rememberTaskAttentionDisplay
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator
import org.alkaline.taskbrain.ui.currentnote.gestures.EMPTY_LINE_LAYOUT
import org.alkaline.taskbrain.ui.currentnote.gestures.editorPointerInput
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberFocusRequestersById
import org.alkaline.taskbrain.ui.currentnote.gestures.rememberLineLayoutCache
import org.alkaline.taskbrain.ui.currentnote.rendering.EditorLineList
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
    // the main editor — ). `orderedLayouts` is the positional view the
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
                if (editorState.focusedLineIndex !in controller.hiddenIndices) focusRequestersById[editorState.focusedLineId]?.requestFocus()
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
                if (editorState.focusedLineIndex !in controller.hiddenIndices) focusRequestersById[editorState.focusedLineId]?.requestFocus()
            } catch (_: Exception) {
                session.clearCollapsingFlag()
            }
        }
    }

    LaunchedEffect(autoFocus) {
        if (!autoFocus) return@LaunchedEffect
        try {
            if (editorState.focusedLineIndex !in controller.hiddenIndices) focusRequestersById[editorState.focusedLineId]?.requestFocus()
        } catch (_: Exception) {}
    }

    // Publish the current ordered layouts for the cross-editor gutter (LineGutter reads viewLineLayouts[noteId]
// positionally). Keying the effect on the list dedupes to *structural* changes (List + LineLayoutInfo have
// value equality) — so the gutter only recomposes when a measurement actually changed, not on every
// keystroke.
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

    val lineTexts = CompletedLineUtils.toTabIndentedTexts(editorState.lines)
    // Hopper : hide every line whose head branchId isn't in the
    // visible set (the label + first-N-unchecked subtrees). Supersedes the
    // band collapse — the hopper already excludes checked items. The window
    // is FROZEN here — it advances only at save (CurrentNoteViewModel.saveAll calls
    // recomputeHopperVisibleIds), so checking a line keeps it visible in place
    // until save rather than popping the next item in.
    val hopperVisibleIds = session.hopperVisibleIds
    val hiddenIndices = remember(lineTexts, hopperVisibleIds) {
        when {
            hopperVisibleIds != null -> editorState.lines.indices
                .filter {
                    val id = editorState.lines[it].branchIds.firstOrNull() ?: ""
                    // Visible if in the hopper set OR a freshly-inserted (not-yet-
                    // saved) line, so a line typed in the hopper stays visible until
                    // save; the re-derive folds it in on save.
                    id !in hopperVisibleIds && editorState.isSavedBranchId(id)
                }
                .toSet()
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
    val attention = rememberTaskAttentionDisplay(completed, editorState.lines, lineTexts, controller, hopperVisibleIds != null)
    val effectiveHidden = attention.display.effectiveHidden
    val fadedIndices = attention.display.fadedIndices
    val displayItems = attention.display.displayItems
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
                        val suppressed = pendingFocusLineIndex >= 0 || lineCountChanged || guardVersionChanged
                        if (suppressed) {
                            // Suppress transient focus loss from line moves or guarded operations
                        } else {
                            onFocusChanged(false)
                        }
                    }
                }
        ) {
            // Read the expanded-directive set HERE, in this editor's own composition, so a
            // tap that toggles it recomposes InlineNoteEditor and re-invokes EditorLineList.
            // If it were read only inside the `lineExtras` closure below, this composable
            // wouldn't subscribe to it (the read moved out of scope in the shared-loop
            // refactor) and the edit row would never appear. Capturing the value in the
            // lambda also makes lineExtras a fresh instance on change, forcing EditorLineList
            // to recompose. (The main editor gets this for free — its lineExtras reads
            // `directiveResults`, a real EditorLineList param.)
            val expandedDirectiveKeys = session.expandedDirectiveKeys
            // Shared line loop (identical to the main editor — see EditorLineList).
            EditorLineList(
                displayItems = displayItems,
                state = editorState,
                controller = controller,
                textStyle = textStyle,
                cache = lineLayoutCache,
                fadedIndices = fadedIndices,
                onExpandBand = attention.expand,
                directiveResults = directiveResults,
                directiveCallbacks = directiveCallbacks,
                buttonCallbacks = buttonCallbacks,
                hopper = hopperVisibleIds != null,
                focusRequesterFor = { _, lineState -> focusRequestersById.getValue(lineState.effectiveId) },
                onLineFocused = { pendingFocusLineIndex = -1 },
                onTapStarting = { index -> pendingFocusLineIndex = index },
                onSymbolTap = onSymbolTapCallback,
                symbolOverlaysFor = { _, lineState -> symbolOverlaysLookup(lineState.content) },
                // Attach the scroll requester + visibility probe to the focused line by
                // IDENTITY, not index — a move/split permutes line positions ("position is
                // not identity", CLAUDE.md). The embedded editor owns no scroll surface, so it
                // bubbles scroll-into-view to the parent's verticalScroll via this requester.
                rowModifierFor = { lineState ->
                    if (lineState.effectiveId == editorState.focusedLineId) {
                        Modifier
                            .bringIntoViewRequester(scrollIntoViewRequester)
                            .onGloballyPositioned { focusedLineCoords = it }
                    } else {
                        Modifier
                    }
                },
                lineExtras = { index, lineState ->
                    // Expanded directive editors use onceAwareKey(sourceText, branchId).
                    // Recompute keys from each line and render only keys present in the session
                    // expansion set.
                    if (expandedDirectiveKeys.isNotEmpty()) {
                        for (found in DirectiveFinder.findDirectives(lineState.content)) {
                            val dirKey = onceAwareKey(found.sourceText, lineState.branchIds.firstOrNull())
                            if (dirKey !in expandedDirectiveKeys) continue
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
                },
            )
        }
    }
}

/** Read-only occurrence text with ordinary, save-deferred checkbox write-back. */
internal data class OccurrenceProjection(
    val text: String,
    val checked: Boolean,
    val onCheckedChange: (Boolean) -> Unit,
    val onCollapse: (() -> Unit)? = null,
    /** The note the occurrence's line lives in: its directives evaluate against it, like the live line's. */
    val hostNoteId: String = "",
    val branchId: String = "",
)

/** Test tag on a completed-occurrence row (its text is not an editor line). */
internal const val OCCURRENCE_ROW_TAG = "occurrence-row"

/** History data-source overload: projection rows never enter the host's EditorState. */
@Composable
internal fun InlineNoteEditor(source: OccurrenceProjection, textStyle: TextStyle) {
    androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxWidth().padding(start = org.alkaline.taskbrain.ui.currentnote.EditorConfig.ContentStartGap).testTag(OCCURRENCE_ROW_TAG), verticalAlignment = androidx.compose.ui.Alignment.Top) {
        androidx.compose.foundation.text.BasicText(
            // Glyph first, then the ↺ marker (LinePrefixes.withMarkers order).
            (if (source.checked) (org.alkaline.taskbrain.data.taskGlyph(source.text) ?: org.alkaline.taskbrain.data.CHECKED_GLYPH) else org.alkaline.taskbrain.data.UNCHECKED_GLYPH) + "↺",
            style = textStyle.copy(color = textStyle.color.copy(alpha = 0.55f)),
            modifier = Modifier.toggleable(value = source.checked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = source.onCheckedChange))
        // Rendered like a live line (the same chip renderer), with its directives evaluated
        // read-only against the host note — not printed as source.
        val content = org.alkaline.taskbrain.data.LinePrefixes.removePrefix(source.text)
        // Observed, not read once: a host note momentarily absent (store not loaded yet) must not pin
        // its absence into the remembered result. Web: OccurrenceRow.
        val notes by org.alkaline.taskbrain.data.NoteStore.notes.collectAsState()
        val host = notes.find { it.id == source.hostNoteId }
        val displayResult = remember(content, host, source.branchId) {
            val results = DirectiveFinder.executeReadOnlyLineDirectives(
                content, notes, host, source.branchId.ifEmpty { null })
            org.alkaline.taskbrain.dsl.directives.DirectiveSegmenter.buildDisplayText(content, results, source.branchId.ifEmpty { null })
        }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).alpha(0.55f)) {
            DirectiveOverlayText(
                displayResult = displayResult, content = content, lineIndex = -1, textStyle = textStyle,
                isFocused = false, hasExternalSelection = false, displayCursor = 0, cursorInDirective = false,
                cursorAlpha = 0f, dropDisplayCursor = null, onDirectiveTap = null,
                onTextLayout = {}, onTapAtSourcePosition = { _, _ -> },
            )
        }
        source.onCollapse?.let { org.alkaline.taskbrain.ui.currentnote.rendering.BandCaret(
            org.alkaline.taskbrain.data.CollapsibleBand.Completed, expanded = true, onToggle = it, textStyle = textStyle) }

    }
}
