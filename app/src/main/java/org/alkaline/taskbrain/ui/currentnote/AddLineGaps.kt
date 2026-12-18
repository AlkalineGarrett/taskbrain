package org.alkaline.taskbrain.ui.currentnote

/**
 * The gaps that get a "+" (add an empty line) button, as gap index → tab depth of the new
 * line. Gap `g` is before `lines[g]`; gap [lineCount] is the end of the note.
 *
 * Buttons go at the note's top and bottom, and on both sides of every line that hosts a view:
 * a view line renders as the view, so no cursor can reach the lines around it. A gap that
 * qualifies more than once gets one button (e.g. a note whose first line is a view).
 *
 * Depth: the top and bottom are top-level (the top keeps the root on top — see
 * [EditorController.insertEmptyLine]). Before a view line, the new line is its sibling. After
 * one, it is its first child when it has children, otherwise its sibling.
 *
 * Cross-platform mirror: web/src/editor/AddLineGaps.ts.
 */
internal fun addLineGaps(lineCount: Int, viewHosts: Set<Int>, depths: List<Int>): Map<Int, Int> {
    val gaps = HashMap<Int, Int>()
    for (host in viewHosts) {
        val next = host + 1
        if (next < lineCount) gaps[next] = maxOf(depths.getOrElse(host) { 0 }, depths.getOrElse(next) { 0 })
    }
    // Before a view line wins over after the previous one: the new line is a sibling of the line it sits above.
    for (host in viewHosts) if (host > 0) gaps[host] = depths.getOrElse(host) { 0 }
    gaps[0] = 0
    gaps[lineCount] = 0
    return gaps
}
