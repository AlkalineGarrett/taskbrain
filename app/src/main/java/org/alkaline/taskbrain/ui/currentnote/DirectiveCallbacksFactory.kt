package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.alkaline.taskbrain.dsl.ui.ButtonExecutionState
import org.alkaline.taskbrain.ui.currentnote.rendering.ButtonCallbacks
import org.alkaline.taskbrain.ui.currentnote.rendering.DirectiveCallbacks

/**
 * Creates [DirectiveCallbacks] for the note editor, handling directive tap, edit,
 * confirm, cancel, refresh, and view-note interactions.
 */
@Composable
fun rememberDirectiveCallbacks(
    editorState: EditorState,
    controller: EditorController,
    currentNoteViewModel: CurrentNoteViewModel,
    recentTabsViewModel: RecentTabsViewModel,
    inlineEditState: InlineEditState,
    userContent: String,
    onContentChanged: (String) -> Unit,
    onMarkUnsaved: () -> Unit,
    onNavigateToNote: (String) -> Unit,
): DirectiveCallbacks = remember(editorState, controller, currentNoteViewModel, onNavigateToNote) {
    DirectiveCallbacks(
        onDirectiveTap = { _, sourceText ->
            currentNoteViewModel.directiveManager.toggleDirectiveCollapsed(sourceText)
        },
        onViewDirectiveConfirm = { lineIndex, _, sourceText, newText ->
            handleDirectiveConfirm(
                lineIndex, sourceText, newText,
                editorState, controller, currentNoteViewModel,
                onContentChanged, onMarkUnsaved
            )
        },
        onViewDirectiveCancel = { lineIndex, _, sourceText ->
            currentNoteViewModel.directiveManager.toggleDirectiveCollapsed(sourceText)
            moveCursorToEndOfDirective(editorState, controller, lineIndex, sourceText)
        },
        onViewDirectiveRefresh = { lineIndex, _, sourceText, newText ->
            handleDirectiveRefresh(
                lineIndex, sourceText, newText,
                editorState, controller, currentNoteViewModel,
                onContentChanged, onMarkUnsaved
            )
        },
        onViewNoteTap = { _, noteId, noteContent ->
            val session = inlineEditState.activeSession
            if (session != null && session.noteId == noteId) {
                currentNoteViewModel.directiveManager.saveInlineEditSession(
                    session = session,
                    onSuccess = {
                        // markSaved now runs inside saveInlineEditSession (all callers).
                        recentTabsViewModel.invalidateCache(noteId)
                    },
                    onFailure = { e -> currentNoteViewModel.reportInlineSaveFailure(noteId, e) },
                )
            } else {
                currentNoteViewModel.directiveManager.saveInlineNoteContent(
                    noteId = noteId,
                    newContent = noteContent,
                    onSuccess = {
                        recentTabsViewModel.invalidateCache(noteId)
                    },
                    onFailure = { e -> currentNoteViewModel.reportInlineSaveFailure(noteId, e) },
                )
            }
        },
        onViewEditDirective = { _, sourceText ->
            currentNoteViewModel.directiveManager.toggleDirectiveCollapsed(sourceText)
        },
        onNavigateToNote = onNavigateToNote,
    )
}

/**
 * Creates [ButtonCallbacks] for directive button interactions.
 */
@Composable
fun rememberButtonCallbacks(
    currentNoteViewModel: CurrentNoteViewModel,
    executionStates: Map<String, ButtonExecutionState>,
    errors: Map<String, String>,
    // [executionStates] and [errors] MUST be in the remember keys: they change on
    // every button state transition (LOADING → SUCCESS/ERROR), and if they're only
    // captured on `currentNoteViewModel` the button renders a frozen (empty) state
    // — no gray-out, no success/error ever paint.
): ButtonCallbacks = remember(currentNoteViewModel, executionStates, errors) {
    ButtonCallbacks(
        onClick = { directiveKey, buttonVal, sourceText ->
            currentNoteViewModel.directiveManager.executeButton(directiveKey, buttonVal, sourceText)
        },
        executionStates = executionStates,
        errors = errors,
    )
}

// --- Private helpers ---

private fun handleDirectiveConfirm(
    lineIndex: Int,
    sourceText: String,
    newText: String,
    editorState: EditorState,
    controller: EditorController,
    viewModel: CurrentNoteViewModel,
    onContentChanged: (String) -> Unit,
    onMarkUnsaved: () -> Unit,
) {
    val editedLine = editorState.lines.getOrNull(lineIndex)
    val lineContent = editedLine?.content ?: ""
    val lineId = editedLine?.effectiveId
    val startOffset = lineContent.indexOf(sourceText)

    if (sourceText != newText && startOffset >= 0 && lineId != null) {
        val endOffset = startOffset + sourceText.length
        controller.confirmDirectiveEdit(lineId, startOffset, endOffset, newText)
        onContentChanged(editorState.text)
        onMarkUnsaved()
        viewModel.directiveManager.bumpDirectiveCacheGeneration()

        val cursorPos = startOffset + newText.length
        val prefixLength = editedLine.prefix.length
        controller.setCursor(lineId, prefixLength + cursorPos)

        viewModel.directiveManager.confirmDirective(newText)
    } else if (startOffset >= 0) {
        moveCursorToEndOfDirective(editorState, controller, lineIndex, sourceText)
        viewModel.directiveManager.confirmDirective(sourceText)
    }
}

private fun handleDirectiveRefresh(
    lineIndex: Int,
    sourceText: String,
    newText: String,
    editorState: EditorState,
    controller: EditorController,
    viewModel: CurrentNoteViewModel,
    onContentChanged: (String) -> Unit,
    onMarkUnsaved: () -> Unit,
) {
    val editedLine = editorState.lines.getOrNull(lineIndex)
    val lineContent = editedLine?.content ?: ""
    val lineId = editedLine?.effectiveId
    val startOffset = lineContent.indexOf(sourceText)

    if (sourceText != newText && startOffset >= 0 && lineId != null) {
        val endOffset = startOffset + sourceText.length
        controller.confirmDirectiveEdit(lineId, startOffset, endOffset, newText)
        onContentChanged(editorState.text)
        onMarkUnsaved()
        viewModel.directiveManager.bumpDirectiveCacheGeneration()
        viewModel.directiveManager.refreshDirective(newText)
    } else {
        viewModel.directiveManager.refreshDirective(sourceText)
    }
}

private fun moveCursorToEndOfDirective(
    editorState: EditorState,
    controller: EditorController,
    lineIndex: Int,
    sourceText: String
) {
    val editedLine = editorState.lines.getOrNull(lineIndex)
    val lineContent = editedLine?.content ?: ""
    val startOffset = lineContent.indexOf(sourceText)
    if (startOffset >= 0 && editedLine != null) {
        val cursorPos = startOffset + sourceText.length
        val prefixLength = editedLine.prefix.length
        controller.setCursor(editedLine.effectiveId, prefixLength + cursorPos)
    }
}
