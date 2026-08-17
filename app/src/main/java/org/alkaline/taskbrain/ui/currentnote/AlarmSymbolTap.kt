package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.compositionLocalOf
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.DirectiveSegmenter
import org.alkaline.taskbrain.ui.currentnote.util.SymbolTapInfo
import org.alkaline.taskbrain.ui.currentnote.util.TappableSymbol

/**
 * Resolves a raw symbol tap (line index + char offset within the line) onto an alarm
 * directive, producing the [SymbolTapInfo] the alarm dialog needs — or null when the
 * tap didn't land on an alarm directive that carries an id.
 *
 * Shared by the main editor (`NoteTextField`) and the embedded editor
 * (`InlineNoteEditor`) so a tapped alarm chip opens the same dialog on both surfaces;
 * each passes its OWN `editorState` + `directiveResults` (the embedded editor its
 * session's), so the tap resolves against the correct note.
 */
internal fun resolveAlarmSymbolTap(
    editorState: EditorState,
    directiveResults: Map<String, DirectiveResult>,
    lineIndex: Int,
    charOffsetInLine: Int,
): SymbolTapInfo? {
    val lineState = editorState.lines.getOrNull(lineIndex) ?: return null
    val displayResult = DirectiveSegmenter.buildDisplayText(
        lineState.content,
        directiveResults,
        lineState.branchIds.firstOrNull(),
    )
    val alarmRange = displayResult.directiveDisplayRanges.find {
        it.isAlarm && charOffsetInLine in it.sourceRange
    } ?: return null
    if (alarmRange.alarmId == null && alarmRange.recurringAlarmId == null) return null
    return SymbolTapInfo(
        symbol = TappableSymbol.ALARM,
        charOffset = charOffsetInLine,
        lineIndex = lineIndex,
        alarmId = if (alarmRange.recurringAlarmId == null) alarmRange.alarmId else null,
        recurringAlarmId = alarmRange.recurringAlarmId,
    )
}

/**
 * Handler for a tapped alarm symbol, provided by `NoteEditorBody` so BOTH the main
 * editor and every embedded view-directive editor can open the one shared alarm dialog
 * without threading the callback through each render signature (mirrors how
 * [org.alkaline.taskbrain.ui.currentnote.util.LocalSymbolOverlaysProvider] delivers the
 * badge lookup to the embedded editor).
 *
 * The [InlineEditSession] is the embedded session the tap came from, or null for the
 * main note — the dialog uses it to target the right note's controller on save/convert.
 */
val LocalAlarmSymbolTapHandler =
    compositionLocalOf<((SymbolTapInfo, InlineEditSession?) -> Unit)?> { null }
