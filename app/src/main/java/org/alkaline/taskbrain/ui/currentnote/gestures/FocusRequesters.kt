package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import org.alkaline.taskbrain.ui.currentnote.LineState

/**
 * Per-line [FocusRequester]s keyed by `LineState.effectiveId`, remembered across
 * recompositions. Combined with `key(...)` on each rendered row, binding the
 * requester to the line's identity lets Compose move the focused textfield with
 * its line across a reorder (the requester follows the line, not the slot).
 *
 * `getOrPut` preserves existing requesters (no detach → no transient focus loss →
 * no unwanted save); the prune runs only when the id set changes (memoized like
 * [rememberLineLayoutCache]). Shared by the main editor (`HangingIndentEditor`)
 * and the inline editor (`InlineNoteEditor`).
 *
 * Callers read it either by id (`map[focusedLineId]`, `map.getValue(effectiveId)`)
 * or via a positional view derived once: `lines.map { map.getValue(it.effectiveId) }`.
 */
@Composable
internal fun rememberFocusRequestersById(lines: List<LineState>): Map<String, FocusRequester> {
    val byId = remember { mutableMapOf<String, FocusRequester>() }
    lines.forEach { byId.getOrPut(it.effectiveId) { FocusRequester() } }
    val ids = lines.map { it.effectiveId }
    remember(ids) { byId.keys.retainAll(ids.toHashSet()) }
    return byId
}
