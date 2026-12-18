package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.occurrenceViewText
import org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor
import org.alkaline.taskbrain.ui.currentnote.ime.OccurrenceProjection

/** Implicit, out-of-tree history views in a sibling group's completed band. */
@Composable
internal fun OccurrenceViews(controller: EditorController, endIndex: Int, combinedSummary: Int?, textStyle: TextStyle) {
    val state = controller.state
    val candidates = state.occurrenceSlots[endIndex] ?: emptyList()
    val depths = state.tabDepthsFromStructure()
    val idToIndex = HashMap<String, Int>().apply { state.lines.forEachIndexed { i, l -> putIfAbsent(l.effectiveId, i) } }
    val groups = candidates.groupBy { id -> depths.getOrNull(idToIndex[id] ?: -1) ?: 0 }
    for ((depth, ids) in groups.toSortedMap(reverseOrder())) key(depth) {
        OccurrenceGroup(controller, ids, depth, combinedSummary == depth, textStyle)
    }
}

@Composable
private fun OccurrenceGroup(controller: EditorController, candidates: List<String>, depth: Int, combinedSummary: Boolean, textStyle: TextStyle) {
    val state = controller.state
    val entries = candidates.mapNotNull { state.occurrenceEntries[it] }
    val byId = org.alkaline.taskbrain.ui.currentnote.bandAncestorsById(state.lines)
    val index = state.lines.indexOfFirst { it.effectiveId == candidates.firstOrNull() }
    val band = org.alkaline.taskbrain.data.CollapsibleBand.Completed
    val parent = org.alkaline.taskbrain.ui.currentnote.bandAncestors(state.lines, index, state.parentId, state.displayAncestors, byId).firstOrNull()
    val sharedHeader = state.bandHeaders.any { (i, header) -> header.band == band && org.alkaline.taskbrain.ui.currentnote.bandAncestors(state.lines, i, state.parentId, state.displayAncestors, byId).firstOrNull() == parent }
    val collapsed = state.isBandCollapsed(index, band)
    if (entries.isEmpty()) return
    val toggle = { state.setBandCollapsed(index, !collapsed, band) }
    if (collapsed) {
        if (!combinedSummary) CompletedPlaceholderRow(count = entries.size, scheduled = false, onToggle = toggle, indentLevel = depth, textStyle = textStyle)
        return
    }
    Column(Modifier.padding(start = (depth * 10).dp)) {
    for (entry in entries.filter { it.branchId in candidates }) {
        val line = byId[entry.branchId] ?: continue
        val checked = entry.branchId !in state.occurrenceReversals
        key(entry.branchId) {
            InlineNoteEditor(OccurrenceProjection(
                text = occurrenceViewText(line.text, entry, checked),
                checked = checked,
                hostNoteId = state.parentId,
                branchId = entry.branchId,
                onCollapse = if (!sharedHeader && entry == entries.first()) toggle else null,
                onCheckedChange = { next ->
                    if (next) state.occurrenceReversals.remove(entry.branchId)
                    else state.occurrenceReversals[entry.branchId] = entry
                    state.notifyChange()
                }), textStyle)
        }
    }
}
}
