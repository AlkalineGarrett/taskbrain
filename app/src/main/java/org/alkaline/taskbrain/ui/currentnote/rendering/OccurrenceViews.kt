package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import org.alkaline.taskbrain.R
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.occurrenceViewText
import org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor
import org.alkaline.taskbrain.ui.currentnote.ime.OccurrenceProjection

/** Implicit, out-of-tree history views in a sibling group's completed band. */
@Composable
internal fun OccurrenceViews(controller: EditorController, endIndex: Int, shown: Boolean, combinedSummary: Int?, temporarilyShown: Int?, textStyle: TextStyle) {
    val state = controller.state
    val candidates = state.occurrenceSlots[endIndex] ?: emptyList()
    val depths = state.tabDepthsFromStructure()
    val groups = candidates.groupBy { id -> depths.getOrNull(state.lines.indexOfFirst { it.effectiveId == id }) ?: 0 }
    for ((depth, ids) in groups.toSortedMap(reverseOrder())) key(depth) {
        OccurrenceGroup(controller, ids, depth, shown, combinedSummary == depth, temporarilyShown == depth, textStyle)
    }
}

@Composable
private fun OccurrenceGroup(controller: EditorController, candidates: List<String>, depth: Int, shown: Boolean, combinedSummary: Boolean, temporarilyShown: Boolean, textStyle: TextStyle) {
    val state = controller.state
    val entries = candidates.mapNotNull { state.occurrenceEntries[it] }
    var revealed by remember(state.attentionSaveVersion) { mutableStateOf(false) }
    if (!shown && !revealed && !temporarilyShown) {
        if (!combinedSummary && entries.isNotEmpty()) CompletedPlaceholderRow(count = entries.size, scheduled = false, onReveal = { revealed = true }, indentLevel = depth, textStyle = textStyle)
        return
    }
    if (!shown && revealed) TextButton(onClick = { revealed = false }) { Text(stringResource(R.string.scheduled_hide)) }
    Column(Modifier.padding(start = (depth * 10).dp)) {
    for (entry in entries.filter { it.branchId in candidates }) {
        val line = state.lines.find { it.effectiveId == entry.branchId } ?: continue
        val checked = entry.branchId !in state.occurrenceReversals
        key(entry.branchId) {
            InlineNoteEditor(OccurrenceProjection(
                text = occurrenceViewText(line.text, entry, checked),
                checked = checked,
                onCheckedChange = { next ->
                    if (next) state.occurrenceReversals.remove(entry.branchId)
                    else state.occurrenceReversals[entry.branchId] = entry
                    state.notifyChange()
                }), textStyle)
        }
    }
}
}
