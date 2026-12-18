package org.alkaline.taskbrain.ui.currentnote.util

import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.VisibilityBand
import java.time.ZoneId
import org.alkaline.taskbrain.data.isClosedLine
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.structuralIndentLevels

/**
 * Pure functions for computing visibility and sort order of "closed" lines —
 * task lines in a terminal state, i.e. checked OR cancelled (see
 * [org.alkaline.taskbrain.data.isClosedLine]). Cancelled lines are treated
 * uniformly with completed ones: hidden together, collapsed together, and
 * sorted to the bottom together.
 *
 * All algorithms work on flat lists of tab-indented line texts.
 * Index 0 is the title line and is never hidden.
 */
object CompletedLineUtils {

    /**
     * these algorithms consume tab-indented text (depth = leading tabs), but
     * the editor's `LineState.text` is tab-free (depth lives in `parentBranchId`).
     * Rebuild the tab-indented view from the structural chain at the call boundary,
     * so this shared/mirrored module stays unchanged. The functions return indices
     * (or a permutation) that map straight back to the real lines.
     *
     * Cross-platform mirror: web/src/editor/CompletedLineUtils.ts.
     */
    fun toTabIndentedTexts(lines: List<LineState>): List<String> {
        val depths = structuralIndentLevels(lines)
        return lines.mapIndexed { i, l -> "\t".repeat(depths[i]) + l.text }
    }

    /** Returns true if the line text is a closed task — checked OR cancelled
     *  (after tabs). Delegates to the shared `data.isClosedLine` convention
     *  (single source) so hiding/sorting treat cancelled uniformly with done. */
    fun isClosedCheckbox(text: String): Boolean = isClosedLine(text)

    /**
     * Computes which line indices should be hidden when showCompleted is false.
     * A checked line and its entire subtree (logical block) are hidden.
     * Index 0 (title line) is never hidden.
     */
    fun computeHiddenIndices(lines: List<String>, showCompleted: Boolean): Set<Int> {
        if (showCompleted) return emptySet()
        val hidden = mutableSetOf<Int>()
        for (i in lines.indices) {
            if (i == 0) continue
            if (i in hidden) continue
            if (isClosedCheckbox(lines[i])) {
                val block = getLogicalBlockFromTexts(lines, i)
                hidden.addAll(block)
            }
        }
        return hidden
    }

    // ── Display items ────────────────────────────────────────────────────

    sealed class DisplayItem {
        data class VisibleLine(val realIndex: Int) : DisplayItem()
        data class CompletedPlaceholder(
            val count: Int,
            val indentLevel: Int,
            val blockStartIndex: Int,
            val scheduled: Boolean = false,
            val future: Boolean = false,
        ) : DisplayItem()
    }

    /**
     * Exclusive end line-index of the collapsed block that `displayItems[itemIdx]` (a
     * [DisplayItem.CompletedPlaceholder]) represents: the start of the next display item, or [totalLines]
     * when it's the last item.
     */
    fun blockEndExclusive(displayItems: List<DisplayItem>, itemIdx: Int, totalLines: Int): Int =
        when (val next = displayItems.getOrNull(itemIdx + 1)) {
            is DisplayItem.VisibleLine -> next.realIndex
            is DisplayItem.CompletedPlaceholder -> next.blockStartIndex
            null -> totalLines
        }

    /**
     * Computes display items from lines: either visible lines or placeholder summaries
     * for contiguous hidden blocks.
     */
    fun computeDisplayItems(lines: List<String>, showCompleted: Boolean): List<DisplayItem> {
        if (showCompleted) return lines.indices.map { DisplayItem.VisibleLine(it) }
        return computeDisplayItemsFromHidden(lines, computeHiddenIndices(lines, false))
    }

    /**
     * Computes display items from a pre-computed hidden set.
     * Useful when the caller needs to modify the hidden set (e.g. excluding recently-checked lines).
     */
    fun computeDisplayItemsFromHidden(lines: List<String>, hidden: Set<Int>, band: Map<Int, String> = emptyMap()): List<DisplayItem> {
        if (hidden.isEmpty()) return lines.indices.map { DisplayItem.VisibleLine(it) }
        val result = mutableListOf<DisplayItem>()
        var i = 0
        while (i < lines.size) {
            if (i !in hidden) {
                result.add(DisplayItem.VisibleLine(i))
                i++
            } else {
                // A contiguous hidden run can span multiple sibling groups at
                // different indents -- e.g. a bullet's completed children (indent 1)
                // immediately followed by the root's completed children (indent 0),
                // with nothing visible between them. Emit a separate placeholder
                // each time the indent drops below the current group's indent, so
                // each sibling group gets its own "(N completed)" summary at its
                // own indent. Deeper lines are subsumed into the current group
                // (they're the collapsed subtrees of its items).
                while (i < lines.size && i in hidden) {
                    val blockStart = i
                    val startBand = band[blockStart]
                    val placeholderIndent = IndentationUtils.getIndentLevel(lines[i])
                    var count = 0
                    while (
                        i < lines.size &&
                        i in hidden &&
                        band[i] == startBand &&
                        IndentationUtils.getIndentLevel(lines[i]) >= placeholderIndent
                    ) {
                        if (IndentationUtils.getIndentLevel(lines[i]) == placeholderIndent) count++
                        i++
                    }
                    result.add(DisplayItem.CompletedPlaceholder(count, placeholderIndent, blockStart, scheduled = startBand != null, future = startBand == "future"))
                }
            }
        }
        return result
    }

    /**
     * Hopper display: the visible lines in document order, then a SINGLE trailing
     * "(N more)" placeholder for ALL hidden lines.
     *
     * Unlike the completed-collapse [computeDisplayItemsFromHidden], a hopper must
     * NOT fragment into per-run placeholders. A hopper's hidden set is interspersed
     * with the visible next-N in document order (a checked sibling sitting between
     * two visible items before auto-move-on-save relocates it, completed items, the
     * beyond-N tail), so per-run placeholders produce confusing mid-list "(N more)"
     * rows that shift as the backing note re-derives/reorders. Consolidating to one
     * trailing summary decouples the hopper layout from that document-order churn.
     *
     * [count] is the number of hidden TOP-LEVEL items (lines at the shallowest
     * hidden indent); their deeper hidden descendants are subsumed, matching the
     * per-run count semantics. Mirror: web CompletedLineUtils.ts.
     */
    fun computeDisplayItemsForHopper(lines: List<String>, hidden: Set<Int>): List<DisplayItem> {
        val visible = mutableListOf<DisplayItem>()
        val hiddenIdx = mutableListOf<Int>()
        for (i in lines.indices) {
            if (i in hidden) hiddenIdx.add(i) else visible.add(DisplayItem.VisibleLine(i))
        }
        if (hiddenIdx.isEmpty()) return visible
        val indents = hiddenIdx.map { IndentationUtils.getIndentLevel(lines[it]) }
        val minIndent = indents.min()
        val count = indents.count { it == minIndent }
        return visible + DisplayItem.CompletedPlaceholder(count, minIndent, hiddenIdx.first())
    }

    // ── Sort completed to bottom ─────────────────────────────────────────

    private data class TreeNode(
        val text: String,
        val originalIndex: Int = -1,
        val children: MutableList<TreeNode> = mutableListOf(),
    )

    /**
     * Partitions sibling subtrees into FUTURE, ACTIVE, HIDDEN, and COMPLETED recursively.
     * Empty lines act as barriers; no band crosses them.
     * Index 0 (title) is never moved.
     */
    fun sortCompletedToBottom(lineTexts: List<String>): List<String> {
        if (lineTexts.size <= 1) return lineTexts
        val roots = parseForest(lineTexts.drop(1))
        val sorted = partitionNodes(roots, System.currentTimeMillis(), ZoneId.systemDefault().id)
        return listOf(lineTexts[0]) + flatten(sorted)
    }

    /**
     * True when two tab-indented line lists hold the same lines once each is put in band display
     * order. The live band partition reorders a session for display without changing content, so
     * external-change syncs compare in this form; a reorder within a band, an edit, or a depth
     * change still differs. Mirror: web CompletedLineUtils.sameInBandOrder.
     */
    fun sameInBandOrder(a: List<String>, b: List<String>, nowMs: Long = System.currentTimeMillis(), zoneId: String = ZoneId.systemDefault().id): Boolean =
        sameInBandOrderBy(a, a, b, b, nowMs, zoneId)

    /**
     * Like [sameInBandOrder] but compares per-line [aKeys]/[bKeys] (e.g. structural signatures,
     * which also carry parent identity) after putting each side in the band order of its
     * tab-indented [aTexts]/[bTexts].
     */
    fun <K> sameInBandOrderBy(aTexts: List<String>, aKeys: List<K>, bTexts: List<String>, bKeys: List<K>, nowMs: Long = System.currentTimeMillis(), zoneId: String = ZoneId.systemDefault().id): Boolean {
        if (aTexts.size != bTexts.size || aKeys.size != aTexts.size || bKeys.size != bTexts.size) return false
        val pa = sortCompletedToBottomIndexed(aTexts, nowMs, zoneId)
        val pb = sortCompletedToBottomIndexed(bTexts, nowMs, zoneId)
        return pa.indices.all { aKeys[pa[it]] == bKeys[pb[it]] }
    }

    /**
     * Returns the four-band index permutation, with future anchors sorted descending.
     * `result[i]` is the original line index that should appear at position `i` after sorting.
     */
    fun sortCompletedToBottomIndexed(lineTexts: List<String>, nowMs: Long = System.currentTimeMillis(), zoneId: String = ZoneId.systemDefault().id, configs: List<TaskAttention>? = null): List<Int> {
        if (lineTexts.size <= 1) return lineTexts.indices.toList()
        val roots = parseForest(lineTexts.drop(1))
        val sorted = partitionNodes(roots, nowMs, zoneId, configs)
        return listOf(0) + flattenIndices(sorted)
    }

    /**
     * Parses a flat list of tab-indented lines (excluding title) into a forest of TreeNodes.
     * Each node records its original index (offset by +1 for the title line).
     */
    private fun parseForest(lines: List<String>): List<TreeNode> {
        val roots = mutableListOf<TreeNode>()
        data class StackEntry(val depth: Int, val node: TreeNode)
        val stack = mutableListOf<StackEntry>()

        for ((index, line) in lines.withIndex()) {
            val depth = IndentationUtils.getIndentLevel(line)
            val node = TreeNode(line, originalIndex = index + 1)

            // Pop stack until we find a parent at a shallower depth
            while (stack.isNotEmpty() && stack.last().depth >= depth) {
                stack.removeLast()
            }

            if (stack.isEmpty()) {
                roots.add(node)
            } else {
                stack.last().node.children.add(node)
            }

            // Only push non-empty lines onto the stack (empty lines can't have children)
            if (line.trimStart('\t').isNotEmpty()) {
                stack.add(StackEntry(depth, node))
            }
        }
        return roots
    }

    /**
     * Recursively partitions children: within each section (separated by spacer nodes),
     * subtrees are ordered into the four visibility bands (future, active, hidden, completed).
     */
    private fun partitionNodes(nodes: List<TreeNode>, nowMs: Long, zoneId: String, configs: List<TaskAttention>? = null): List<TreeNode> {
        // Split into sections separated by spacer nodes
        val sections = mutableListOf<MutableList<TreeNode>>()
        var currentSection = mutableListOf<TreeNode>()

        for (node in nodes) {
            if (isSpacer(node)) {
                if (currentSection.isNotEmpty()) {
                    sections.add(currentSection)
                    currentSection = mutableListOf()
                }
                // Add spacer as its own single-element section (preserved in place)
                sections.add(mutableListOf(node))
            } else {
                currentSection.add(node)
            }
        }
        if (currentSection.isNotEmpty()) {
            sections.add(currentSection)
        }

        val result = mutableListOf<TreeNode>()
        for (section in sections) {
            if (section.size == 1 && isSpacer(section[0])) {
                result.add(section[0])
            } else {
                // Recurse into each node's children first
                val recursed = section.map { node ->
                    TreeNode(node.text, node.originalIndex, partitionNodes(node.children, nowMs, zoneId, configs).toMutableList())
                }
                // Classify each node once (band + future time), then sort — as web's partitionNodes.
                data class Classified(val node: TreeNode, val band: VisibilityBand, val time: Long)
                val classified = recursed.map { node ->
                    val config = configs?.get(node.originalIndex) ?: TaskAttention.compile(node.text, zoneId)
                    val band = config.band(nowMs)
                    Classified(node, band, if (band == VisibilityBand.Future) config.anchorMs.takeIf { it != 0L } ?: config.startMs ?: 0L else 0L)
                }
                result.addAll(classified.sortedWith(compareBy<Classified> { it.band.ordinal }.thenByDescending { it.time }).map { it.node })
            }
        }
        return result
    }

    private fun isSpacer(node: TreeNode): Boolean =
        node.text.trimStart('\t').isEmpty()

    private fun flatten(nodes: List<TreeNode>): List<String> {
        val result = mutableListOf<String>()
        for (node in nodes) {
            result.add(node.text)
            result.addAll(flatten(node.children))
        }
        return result
    }

    private fun flattenIndices(nodes: List<TreeNode>): List<Int> {
        val result = mutableListOf<Int>()
        for (node in nodes) {
            result.add(node.originalIndex)
            result.addAll(flattenIndices(node.children))
        }
        return result
    }

    // ── Visibility modifiers ────────────────────────────────────────────

    /**
     * Computes the effective hidden set by excluding recently-checked lines
     * (and their subtrees) so they remain visible at reduced opacity.
     */
    fun computeEffectiveHidden(
        hiddenIndices: Set<Int>,
        recentlyChecked: Set<Int>,
        lines: List<String>
    ): Set<Int> {
        if (recentlyChecked.isEmpty()) return hiddenIndices
        val excluded = mutableSetOf<Int>()
        for (idx in recentlyChecked) {
            val block = getLogicalBlockFromTexts(lines, idx)
            excluded.addAll(block)
        }
        return hiddenIndices - excluded
    }

    /**
     * Computes which lines should render at reduced opacity: recently-checked lines
     * that would be hidden if not for the recently-checked exclusion.
     */
    fun computeFadedIndices(
        hiddenIndices: Set<Int>,
        recentlyChecked: Set<Int>,
        lines: List<String>
    ): Set<Int> {
        if (recentlyChecked.isEmpty()) return emptySet()
        val result = mutableSetOf<Int>()
        for (idx in recentlyChecked) {
            if (idx !in hiddenIndices) continue
            val block = getLogicalBlockFromTexts(lines, idx)
            for (j in block) result.add(j)
        }
        return result
    }

    /** The bundled completed-line display state — see [computeCompletedDisplay]. */
    data class CompletedDisplay(
        val effectiveHidden: Set<Int>,
        val fadedIndices: Set<Int>,
        val displayItems: List<DisplayItem>,
    )

    /**
     * Single arbiter for the completed-line display derivation: the effective hidden
     * set (recently-checked kept visible), the faded set (dimmed-until-save), and the
     * display items (visible lines + the "(N completed)" placeholder). Mirror of the
     * web `computeCompletedDisplay` so a new overlay class is added once. A hopper
     * consolidates all hidden lines into one trailing placeholder and has no fade.
     */
    fun computeCompletedDisplay(
        hiddenIndices: Set<Int>,
        recentlyChecked: Set<Int>,
        lines: List<String>,
        isHopper: Boolean,
    ): CompletedDisplay {
        if (isHopper) {
            return CompletedDisplay(
                effectiveHidden = hiddenIndices,
                fadedIndices = emptySet(),
                displayItems = computeDisplayItemsForHopper(lines, hiddenIndices),
            )
        }
        val effectiveHidden = computeEffectiveHidden(hiddenIndices, recentlyChecked, lines)
        return CompletedDisplay(
            effectiveHidden = effectiveHidden,
            fadedIndices = computeFadedIndices(hiddenIndices, recentlyChecked, lines),
            displayItems = computeDisplayItemsFromHidden(lines, effectiveHidden),
        )
    }

    /**
     * The render opacity for a visible line, shared by the main editor and the
     * embedded editor so both dim identically: a recently-checked line kept visible
     * until save renders at 0.4 (faded), an already-closed (checked/cancelled) line
     * that's still shown renders at 0.55, everything else at 1. (Bug it prevents: the
     * embedded editor once skipped this entirely and rendered checked lines at full
     * opacity.)
     */
    fun completedLineAlpha(index: Int, fadedIndices: Set<Int>, lineText: String): Float =
        lineAlpha(index in fadedIndices, lineText)

    /**
     * How dim a row's gutter box looks: as dim as the row itself — faded and closed rows by
     * [lineAlpha], and future rows (greyed by text colour rather than opacity) too.
     * Web: rowGutterOpacity.
     */
    fun gutterAlpha(faded: Boolean, lineText: String, future: Boolean): Float =
        lineAlpha(faded, lineText).let { if (future) minOf(it, 0.55f) else it }

    /** The opacity rule for a row's content (web: rowOpacityStyle). */
    fun lineAlpha(faded: Boolean, lineText: String): Float = when {
        faded -> 0.4f
        isClosedLine(lineText) -> 0.55f
        else -> 1f
    }

    // ── Focus helpers ────────────────────────────────────────────────────

    /**
     * Returns the nearest visible (non-hidden) line index, preferring lines above.
     */
    fun nearestVisibleLine(lines: List<String>, focusedIndex: Int, hiddenSet: Set<Int>): Int {
        if (focusedIndex !in hiddenSet) return focusedIndex
        // Prefer lines above
        for (i in focusedIndex downTo 0) {
            if (i !in hiddenSet) return i
        }
        // Fall back to lines below
        for (i in focusedIndex until lines.size) {
            if (i !in hiddenSet) return i
        }
        return 0
    }

    // ── Private helpers ──────────────────────────────────────────────────

    /**
     * Gets the logical block range from text strings (like IndentationUtils.getLogicalBlock
     * but operates on plain strings rather than LineState).
     */
    fun getLogicalBlockFromTexts(lines: List<String>, startIndex: Int): IntRange {
        if (startIndex !in lines.indices) return startIndex..startIndex
        val startIndent = IndentationUtils.getIndentLevel(lines[startIndex])
        var endIndex = startIndex
        for (i in (startIndex + 1) until lines.size) {
            if (IndentationUtils.getIndentLevel(lines[i]) <= startIndent) break
            endIndex = i
        }
        return startIndex..endIndex
    }
}
