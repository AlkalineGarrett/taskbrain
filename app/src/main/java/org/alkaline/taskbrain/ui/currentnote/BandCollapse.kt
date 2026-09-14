package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.CollapsibleBand
import org.alkaline.taskbrain.dsl.VisibilityBand

fun VisibilityBand.collapsible(): CollapsibleBand? = when (this) {
    VisibilityBand.Future -> CollapsibleBand.Future
    VisibilityBand.Hidden -> CollapsibleBand.Hidden
    VisibilityBand.Completed -> CollapsibleBand.Completed
    else -> null
}
fun bandAncestors(lines: List<LineState>, index: Int, root: String, inherited: List<String> = emptyList()): List<String> {
    val result = linkedSetOf<String>()
    var id = lines.getOrNull(index)?.parentBranchId
    while (id != null && id !in result) {
        val parent = lines.find { it.effectiveId == id }
        if (parent == null && id != root) break
        result.add(id)
        if (id == root) break
        id = parent?.parentBranchId
    }
    (listOf(root) + inherited).filter { it.isNotEmpty() }.forEach { result.add(it) }
    return result.toList()
}
data class BandHeader(val band: CollapsibleBand, val count: Int)
