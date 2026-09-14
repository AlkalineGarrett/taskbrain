package org.alkaline.taskbrain.ui.currentnote.util

import org.alkaline.taskbrain.data.AttentionLevel
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.VisibilityBand
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.CompletedDisplay
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.DisplayItem

data class AttentionDisplay(val display: CompletedDisplay, val scheduledHidden: Set<Int>, val revealedScheduled: Set<Int>, val futureHidden: Set<Int> = emptySet(), val activeHidden: Set<Int> = emptySet()) {
    val effectiveHidden get() = display.effectiveHidden
    val fadedIndices get() = display.fadedIndices
    val displayItems get() = display.displayItems
}

/** Apply scheduled visibility after completed/hopper filtering, preserving their placeholders. */
fun applyTaskAttention(
    base: CompletedDisplay, texts: List<String>, configs: List<TaskAttention>, nowMs: Long, revealed: Set<Int>, isHopper: Boolean = false, showFuture: Boolean = true, showHidden: Boolean = true, showActive: Boolean = true,
): AttentionDisplay {
    val hidden = base.effectiveHidden.toMutableSet()
    val faded = base.fadedIndices.toMutableSet()
    val scheduled = mutableSetOf<Int>()
    val active = mutableSetOf<Int>()
    val future = mutableSetOf<Int>()
    val revealedScheduled = mutableSetOf<Int>()
    var revealedDepth: Int? = null
    var hiddenDepth: Int? = null
    var completedRevealDepth: Int? = null
    var dimDepth: Int? = null
    var hiddenBand = VisibilityBand.Hidden
    texts.forEachIndexed { i, text ->
        val depth = text.takeWhile { it == '\t' }.length
        if (hiddenDepth != null && depth <= hiddenDepth!!) hiddenDepth = null
        if (revealedDepth != null && depth <= revealedDepth!!) revealedDepth = null
        if (completedRevealDepth != null && depth <= completedRevealDepth!!) completedRevealDepth = null
        if (!isHopper && i > 0 && i in base.effectiveHidden && i in revealed) completedRevealDepth = depth
        if (completedRevealDepth != null) { hidden.remove(i); faded.add(i); revealedScheduled.add(i) }
        val level = configs[i].prominence(nowMs)
        val band = configs[i].band(nowMs)
        if (dimDepth != null && depth <= dimDepth!!) dimDepth = null
        if (i > 0 && band == VisibilityBand.Hidden && dimDepth == null) dimDepth = depth
        if (dimDepth != null) faded.add(i)
        val collapsed = if (band == VisibilityBand.Future) !showFuture else (band == VisibilityBand.Hidden && !showHidden) || (band == VisibilityBand.Active && !showActive)
        if (i > 0 && (hiddenDepth != null || collapsed)) {
            if (hiddenDepth == null) { hiddenDepth = depth; hiddenBand = band }
            if (hiddenBand == VisibilityBand.Future) future.add(i)
            if (hiddenBand == VisibilityBand.Active) active.add(i)
            if (i in revealed && revealedDepth == null) revealedDepth = depth
            if (revealedDepth != null) { faded.add(i); revealedScheduled.add(i) }
            else if (i !in base.effectiveHidden) { scheduled.add(i); hidden.add(i) }
        }
        if (level == AttentionLevel.DIMMED || band == VisibilityBand.Hidden) faded.add(i)
    }
    val rawItems = CompletedLineUtils.computeDisplayItemsFromHidden(texts, hidden, scheduled, future, active)
    val items = if (isHopper) rawItems.filter { it is DisplayItem.VisibleLine || (it is DisplayItem.CompletedPlaceholder && it.scheduled) } +
        base.displayItems.filterIsInstance<DisplayItem.CompletedPlaceholder>() else rawItems
    return AttentionDisplay(CompletedDisplay(hidden, faded, items), scheduled, revealedScheduled, future, active)
}
