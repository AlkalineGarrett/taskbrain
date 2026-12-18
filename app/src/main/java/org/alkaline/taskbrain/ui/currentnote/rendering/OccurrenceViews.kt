package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Box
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
    val slotId = state.lines.getOrNull(endIndex)?.effectiveId ?: ""
    for ((depth, ids) in groups.toSortedMap(reverseOrder())) key(depth) {
        OccurrenceGroup(controller, ids, depth, combinedSummary == depth, textStyle, slotId)
    }
    // The rows this slot renders, in order, so the gutter can draw one box per row. Computed from
    // state (not collected while the groups compose: a group Compose skips would contribute nothing).
    val rows = occurrenceProjectionRows(state, groups, combinedSummary, slotId)
    SideEffect {
        // Only slots with rows are recorded: most lines have none, and each write re-renders the gutter.
        when {
            slotId.isEmpty() -> {}
            rows.isEmpty() -> state.projectionRowOrder.remove(slotId)
            state.projectionRowOrder[slotId] != rows -> state.projectionRowOrder[slotId] = rows
        }
    }
}

private fun summaryRowKey(slotId: String, depth: Int) = "summary:$slotId:$depth"
private fun occurrenceRowKey(branchId: String) = "occ:$branchId"

/** The rows [OccurrenceGroup]s render for one slot, in render order — the same decisions, without composing. */
private fun occurrenceProjectionRows(
    state: org.alkaline.taskbrain.ui.currentnote.EditorState, groups: Map<Int, List<String>>, combinedSummary: Int?, slotId: String,
): List<ProjectionRow> = groups.toSortedMap(reverseOrder()).flatMap { (depth, candidates) ->
    val entries = candidates.mapNotNull { state.occurrenceEntries[it] }
    if (entries.isEmpty()) return@flatMap emptyList()
    val index = state.lines.indexOfFirst { it.effectiveId == candidates.firstOrNull() }
    if (state.isBandCollapsed(index, org.alkaline.taskbrain.data.CollapsibleBand.Completed)) {
        if (combinedSummary == depth) emptyList() else listOf(ProjectionRow(summaryRowKey(slotId, depth), ghost = false))
    } else {
        val byId = org.alkaline.taskbrain.ui.currentnote.bandAncestorsById(state.lines)
        entries.filter { it.branchId in candidates && byId[it.branchId] != null }.map { ProjectionRow(occurrenceRowKey(it.branchId), ghost = true) }
    }
}

/** Records [key]'s rendered height for the gutter (only when it changes). */
private fun Modifier.measuredRow(state: org.alkaline.taskbrain.ui.currentnote.EditorState, key: String): Modifier =
    onSizeChanged { size -> if (state.projectionRowHeights[key] != size.height.toFloat()) state.projectionRowHeights[key] = size.height.toFloat() }

@Composable
private fun OccurrenceGroup(
    controller: EditorController, candidates: List<String>, depth: Int, combinedSummary: Boolean, textStyle: TextStyle,
    slotId: String,
) {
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
        if (!combinedSummary) {
            Box(Modifier.measuredRow(state, summaryRowKey(slotId, depth))) {
                CompletedPlaceholderRow(count = entries.size, scheduled = false, onToggle = toggle, indentLevel = depth, textStyle = textStyle)
            }
        }
        return
    }
    Column(Modifier.padding(start = (depth * 10).dp)) {
    for (entry in entries.filter { it.branchId in candidates }) {
        val line = byId[entry.branchId] ?: continue
        val checked = entry.branchId !in state.occurrenceReversals
        key(entry.branchId) { Box(Modifier.measuredRow(state, occurrenceRowKey(entry.branchId))) {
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
        } }
    }
}
}
