package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.StateFlow
import org.alkaline.taskbrain.data.Alarm
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.ui.currentnote.components.NoteTextField
import org.alkaline.taskbrain.ui.currentnote.util.LocalSymbolOverlaysProvider
import org.alkaline.taskbrain.ui.currentnote.util.SymbolTapInfo

/**
 * Note-link navigation, bridged to embedded editors the same way [LocalInlineButtonExecutor]
 * bridges button execution: the main editor takes its navigate handler as a direct callback,
 * but an [org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor] is buried under a
 * view directive with no param path, so it reads the handler from here. Provided in
 * [NoteEditorBody]; null in hosts without navigation (link taps then no-op).
 */
val LocalNavigateToNote = compositionLocalOf<((noteId: String) -> Unit)?> { null }

/**
 * Editor body section: composes [NoteTextField] inside the composition-local
 * providers it relies on (selection coordinator, symbol-overlay lookup, inline
 * edit state) and re-keys the field on [displayedNoteId] so tab switches reset
 * editor-internal scroll/selection state.
 *
 * Computes per-recomposition lookups (directive callbacks, button callbacks,
 * symbol-overlay lookup) inline so they're isolated to the editor's lifetime
 * and don't pollute the parent screen.
 */
@Composable
fun ColumnScope.NoteEditorBody(
    displayedNoteId: String?,
    editorContent: EditorContentState,
    coordinator: SelectionCoordinator,
    inlineEditState: InlineEditState,
    directiveResults: Map<String, DirectiveResult>,
    alarmCacheForOverlay: Map<String, Alarm>,
    recurringAlarmCacheForOverlay: Map<String, Alarm>,
    buttonExecutionStates: Map<String, org.alkaline.taskbrain.dsl.ui.ButtonExecutionState>,
    buttonErrors: Map<String, String>,
    isFingerDownFlow: StateFlow<Boolean>?,
    deletedNoteTextColor: Color,
    currentNoteViewModel: CurrentNoteViewModel,
    recentTabsViewModel: RecentTabsViewModel,
    onAlarmSymbolTap: (SymbolTapInfo, InlineEditSession?) -> Unit,
    onTextFieldValueChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    onNavigateToNote: (String) -> Unit,
    /**
     * True while [CurrentNoteViewModel.saveAll] / [CurrentNoteViewModel.persistCurrentNote]
     * have a Firestore commit in flight. Threaded down so inline-editor reload
     * effects can mirror the main editor's `if (saving) return@collect` guard.
     */
    isSaveInFlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val directiveCallbacks = rememberDirectiveCallbacks(
        editorState = editorContent.editorState,
        controller = editorContent.controller,
        currentNoteViewModel = currentNoteViewModel,
        recentTabsViewModel = recentTabsViewModel,
        inlineEditState = inlineEditState,
        userContent = editorContent.userContent,
        onContentChanged = { editorContent.updateContent(it) },
        onMarkUnsaved = { editorContent.markUnsaved() },
        onNavigateToNote = onNavigateToNote,
    )
    val buttonCallbacks = rememberButtonCallbacks(
        currentNoteViewModel = currentNoteViewModel,
        executionStates = buttonExecutionStates,
        errors = buttonErrors,
    )
    // Same keys as rememberButtonCallbacks: a fresh instance only when the observed
    // button-state maps change. Without remember, every recomposition of this body
    // would hand LocalInlineButtonExecutor a new identity and recompose every
    // embedded editor reading it.
    val inlineButtonExecutor = remember(currentNoteViewModel, buttonExecutionStates, buttonErrors) {
        InlineButtonExecutor(
            executionStates = buttonExecutionStates,
            errors = buttonErrors,
            execute = { targetNoteId, directiveKey, buttonVal, sourceText ->
                currentNoteViewModel.directiveManager.executeButton(
                    directiveKey, buttonVal, sourceText, targetNoteId,
                )
            },
        )
    }

    val symbolOverlaysLookup = remember(alarmCacheForOverlay, recurringAlarmCacheForOverlay) {
        { lineContent: String ->
            currentNoteViewModel.alarmManager.getSymbolOverlays(
                lineContent,
                alarmCacheForOverlay,
                recurringAlarmCacheForOverlay,
            )
        }
    }

    CompositionLocalProvider(
        LocalSelectionCoordinator provides coordinator,
        LocalSymbolOverlaysProvider provides symbolOverlaysLookup,
        LocalAlarmSymbolTapHandler provides onAlarmSymbolTap,
        LocalSaveInFlight provides isSaveInFlight,
        LocalInlineButtonExecutor provides inlineButtonExecutor,
        LocalNavigateToNote provides onNavigateToNote,
    ) {
        ProvideInlineEditState(inlineEditState) {
            key(displayedNoteId) {
                NoteTextField(
                    textFieldValue = editorContent.textFieldValue,
                    onTextFieldValueChange = onTextFieldValueChange,
                    focusRequester = editorContent.mainContentFocusRequester,
                    onFocusChanged = { isFocused -> editorContent.isMainContentFocused = isFocused },
                    editorState = editorContent.editorState,
                    controller = editorContent.controller,
                    isFingerDownFlow = isFingerDownFlow,
                    onSymbolTap = { info -> onAlarmSymbolTap(info, null) },
                    textColor = if (editorContent.isNoteDeleted) deletedNoteTextColor else Color.Black,
                    directiveResults = directiveResults,
                    directiveCallbacks = directiveCallbacks,
                    buttonCallbacks = buttonCallbacks,
                    showCompleted = editorContent.showCompleted,
                    symbolOverlaysProvider = { lineIndex ->
                        val lineContent = editorContent.editorState.lines.getOrNull(lineIndex)?.content ?: ""
                        symbolOverlaysLookup(lineContent)
                    },
                    isDirectiveExpanded = {
                        currentNoteViewModel.directiveManager.getExpandedDirectiveHashes().isNotEmpty()
                    },
                    modifier = modifier,
                )
            }
        }
    }
}
