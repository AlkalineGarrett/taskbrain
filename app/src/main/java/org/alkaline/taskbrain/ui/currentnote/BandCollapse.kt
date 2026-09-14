package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.CollapsibleBand
import org.alkaline.taskbrain.dsl.VisibilityBand

fun VisibilityBand.collapsible(): CollapsibleBand? = when (this) {
    VisibilityBand.Future -> CollapsibleBand.Future
    VisibilityBand.Hidden -> CollapsibleBand.Hidden
    VisibilityBand.Completed -> CollapsibleBand.Completed
    else -> null
}
/** Build the per-render effectiveId→line lookup once and thread it into [bandAncestors] (O(1) walk).
 *  First-wins on duplicate ids, matching the `.find` it replaces. */
fun bandAncestorsById(lines: List<LineState>): Map<String, LineState> {
    val byId = LinkedHashMap<String, LineState>()
    for (line in lines) byId.putIfAbsent(line.effectiveId, line)
    return byId
}

fun bandAncestors(lines: List<LineState>, index: Int, root: String, inherited: List<String> = emptyList(), byId: Map<String, LineState>? = null): List<String> {
    val lookup = byId ?: bandAncestorsById(lines)
    val result = linkedSetOf<String>()
    var id = lines.getOrNull(index)?.parentBranchId
    while (id != null && id !in result) {
        val parent = lookup[id]
        if (parent == null && id != root) break
        result.add(id)
        if (id == root) break
        id = parent?.parentBranchId
    }
    (listOf(root) + inherited).filter { it.isNotEmpty() }.forEach { result.add(it) }
    return result.toList()
}
data class BandHeader(val band: CollapsibleBand, val count: Int)
