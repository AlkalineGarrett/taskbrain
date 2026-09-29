package org.alkaline.taskbrain.ui.currentnote.util

import org.alkaline.taskbrain.data.AttentionLevel
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.VisibilityBand
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.CompletedDisplay
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.DisplayItem

data class AttentionDisplay(val display: CompletedDisplay, val scheduledHidden: Set<Int>, val futureHidden: Set<Int>) {
    val effectiveHidden get() = display.effectiveHidden
    val fadedIndices get() = display.fadedIndices
    val displayItems get() = display.displayItems
}

/** Saved placement plus live deadlines and the contextual collapse cascade. */
fun applyTaskAttention(
    base: CompletedDisplay, texts: List<String>, configs: List<TaskAttention>, nowMs: Long,
    collapse: (Int, VisibilityBand) -> Boolean = { _, _ -> false }, isHopper: Boolean = false,
): AttentionDisplay {
    val hidden = (if (isHopper) base.effectiveHidden else emptySet()).toMutableSet()
    val faded = base.fadedIndices.toMutableSet()
    val scheduled = mutableSetOf<Int>()
    val future = mutableSetOf<Int>()
    val band = mutableMapOf<Int, String>()
    var collapsedDepth: Int? = null
    var dimDepth: Int? = null
    var collapsedBand = VisibilityBand.Hidden
    texts.forEachIndexed { i, text ->
        val depth = IndentationUtils.getIndentLevel(text)
        if (collapsedDepth != null && depth <= collapsedDepth!!) collapsedDepth = null
        if (dimDepth != null && depth <= dimDepth!!) dimDepth = null
        val lineBand = configs[i].band(nowMs)
        if (i > 0 && lineBand == VisibilityBand.Hidden && dimDepth == null) dimDepth = depth
        if (dimDepth != null || configs[i].prominence(nowMs) == AttentionLevel.DIMMED) faded.add(i)
        if (i > 0 && (collapsedDepth != null || (lineBand != VisibilityBand.Active && collapse(i, lineBand)))) {
            if (collapsedDepth == null) { collapsedDepth = depth; collapsedBand = lineBand }
            hidden.add(i)
            if (collapsedBand != VisibilityBand.Completed) { scheduled.add(i); band[i] = if (collapsedBand == VisibilityBand.Future) "future" else "scheduled" }
            if (collapsedBand == VisibilityBand.Future) future.add(i)
        }
    }
    val raw = CompletedLineUtils.computeDisplayItemsFromHidden(texts, hidden, band)
    val items = if (isHopper) raw.filter { it is DisplayItem.VisibleLine || (it is DisplayItem.CompletedPlaceholder && it.scheduled) } +
        base.displayItems.filterIsInstance<DisplayItem.CompletedPlaceholder>() else raw
    return AttentionDisplay(CompletedDisplay(hidden, faded, items), scheduled, future)
}
