package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.data.CollapsibleBand
import org.alkaline.taskbrain.data.LineHistoryEntry
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.bandAncestors
import org.alkaline.taskbrain.ui.currentnote.bandAncestorsById
import org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor
import org.alkaline.taskbrain.ui.currentnote.ime.OccurrenceProjection
import org.alkaline.taskbrain.ui.currentnote.occurrenceViewText

/**
 * What one depth group of a slot renders: a collapsed summary, or one row per visible occurrence.
 * Built once per slot ([occurrenceGroupPlans]); the composables render it and the gutter draws
 * from its [rows], so the two can't disagree.
 */
private class OccurrenceGroupPlan(
    val depth: Int,
    val index: Int,
    val entries: List<LineHistoryEntry>,
    val collapsed: Boolean,
    val sharedHeader: Boolean,
    /** Visible occurrence rows (expanded) with their current host line. */
    val visible: List<Pair<LineHistoryEntry, LineState>>,
    /** The rows drawn, in order, for the gutter. */
    val rows: List<ProjectionRow>,
)

private fun summaryRowKey(slotId: String, depth: Int) = "summary:$slotId:$depth"
private fun occurrenceRowKey(branchId: String) = "occ:$branchId"

private fun occurrenceGroupPlans(state: EditorState, candidates: List<String>, combinedSummary: Int?, slotId: String): List<OccurrenceGroupPlan> {
    val depths = state.tabDepthsFromStructure()
    val byId = bandAncestorsById(state.lines)
    val indexById = HashMap<String, Int>().apply { state.lines.forEachIndexed { i, l -> putIfAbsent(l.effectiveId, i) } }
    val band = CollapsibleBand.Completed
    return candidates.groupBy { id -> depths.getOrNull(indexById[id] ?: -1) ?: 0 }.toSortedMap(reverseOrder()).mapNotNull { (depth, ids) ->
        val entries = ids.mapNotNull { state.occurrenceEntries[it] }
        if (entries.isEmpty()) return@mapNotNull null
        val index = indexById[ids.first()] ?: -1
        val collapsed = state.isBandCollapsed(index, band)
        val parent = bandAncestors(state.lines, index, state.parentId, state.displayAncestors, byId).firstOrNull()
        val sharedHeader = state.bandHeaders.any { (i, header) ->
            header.band == band && bandAncestors(state.lines, i, state.parentId, state.displayAncestors, byId).firstOrNull() == parent
        }
        val visible = if (collapsed) emptyList()
            else entries.filter { it.branchId in ids }.mapNotNull { entry -> byId[entry.branchId]?.let { entry to it } }
        val rows = when {
            !collapsed -> visible.map { (entry, _) -> ProjectionRow(occurrenceRowKey(entry.branchId), ghost = true) }
            combinedSummary == depth -> emptyList()
            else -> listOf(ProjectionRow(summaryRowKey(slotId, depth), ghost = false))
        }
        OccurrenceGroupPlan(depth, index, entries, collapsed, sharedHeader, visible, rows)
    }
}

/** Implicit, out-of-tree history views in a sibling group's completed band. */
@Composable
internal fun OccurrenceViews(controller: EditorController, endIndex: Int, combinedSummary: Int?, textStyle: TextStyle) {
    val state = controller.state
    val slotId = state.lines.getOrNull(endIndex)?.effectiveId ?: ""
    val candidates = state.occurrenceSlots[endIndex] ?: emptyList()
    val plans = if (candidates.isEmpty()) emptyList() else occurrenceGroupPlans(state, candidates, combinedSummary, slotId)
    for (plan in plans) key(plan.depth) { OccurrenceGroup(controller, plan, combinedSummary == plan.depth, textStyle, slotId) }
    // Publish the rows drawn, so the gutter draws one box per row. Only slots with rows are
    // recorded: most lines have none, and each write re-renders the gutter.
    val rows = plans.flatMap { it.rows }
    SideEffect {
        when {
            slotId.isEmpty() -> {}
            rows.isEmpty() -> state.projectionRowOrder.remove(slotId)
            state.projectionRowOrder[slotId] != rows -> state.projectionRowOrder[slotId] = rows
        }
    }
}

/** Records [key]'s rendered height for the gutter (only when it changes). */
private fun Modifier.measuredRow(state: EditorState, key: String): Modifier =
    onSizeChanged { size -> if (state.projectionRowHeights[key] != size.height.toFloat()) state.projectionRowHeights[key] = size.height.toFloat() }

@Composable
private fun OccurrenceGroup(controller: EditorController, plan: OccurrenceGroupPlan, combinedSummary: Boolean, textStyle: TextStyle, slotId: String) {
    val state = controller.state
    val toggle = { state.setBandCollapsed(plan.index, !plan.collapsed, CollapsibleBand.Completed) }
    if (plan.collapsed) {
        if (!combinedSummary) Box(Modifier.measuredRow(state, summaryRowKey(slotId, plan.depth))) {
            CompletedPlaceholderRow(count = plan.entries.size, scheduled = false, onToggle = toggle, indentLevel = plan.depth, textStyle = textStyle)
        }
        return
    }
    Column(Modifier.padding(start = (plan.depth * 10).dp)) {
        for ((entry, line) in plan.visible) {
            val checked = entry.branchId !in state.occurrenceReversals
            key(entry.branchId) {
                Box(Modifier.measuredRow(state, occurrenceRowKey(entry.branchId))) {
                    InlineNoteEditor(OccurrenceProjection(
                        text = occurrenceViewText(line.text, entry, checked),
                        checked = checked,
                        hostNoteId = state.parentId,
                        branchId = entry.branchId,
                        onCollapse = if (!plan.sharedHeader && entry == plan.entries.first()) toggle else null,
                        onCheckedChange = { next ->
                            if (next) state.occurrenceReversals.remove(entry.branchId)
                            else state.occurrenceReversals[entry.branchId] = entry
                            state.notifyChange()
                        }), textStyle)
                }
            }
        }
    }
}
