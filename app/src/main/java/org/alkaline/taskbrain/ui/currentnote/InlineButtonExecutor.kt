package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.compositionLocalOf
import org.alkaline.taskbrain.dsl.runtime.values.ButtonVal
import org.alkaline.taskbrain.dsl.ui.ButtonExecutionState

/**
 * Bridges an embedded ({@code {view}}) editor's button chips to the host note's
 * [NoteDirectiveManager.executeButton], so a `{button(...)}` inside a viewed note runs
 * its action against THAT note — parity with the main editor, where buttons already
 * execute.
 *
 * The main editor wires button execution directly (`rememberButtonCallbacks` →
 * `executeButton`), but [org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor]
 * has no reference to the ViewModel — it reads context from CompositionLocals. This is
 * the sibling of [LocalAlarmSymbolTapHandler]: `NoteEditorBody` provides it (it holds the
 * VM + the observed execution-state maps), the embedded editor reads it and builds a
 * session-scoped `ButtonCallbacks`, passing its own `session.noteId` as the target so the
 * resulting content mutation lands in the embedded editor rather than the host note.
 *
 * [executionStates] / [errors] are the SAME VM-observed maps the main editor's buttons
 * use (keyed by directive key), so an embedded button grays out / shows its badge
 * identically. They are captured by value here, so `NoteEditorBody` must re-provide this
 * (recompose) when those maps change — which it does, since it observes them for the main
 * editor's `buttonCallbacks` too.
 */
class InlineButtonExecutor(
    val executionStates: Map<String, ButtonExecutionState>,
    val errors: Map<String, String>,
    val execute: (
        targetNoteId: String,
        directiveKey: String,
        buttonVal: ButtonVal,
        sourceText: String,
    ) -> Unit,
)

val LocalInlineButtonExecutor = compositionLocalOf<InlineButtonExecutor?> { null }
