package org.alkaline.taskbrain.ui.currentnote

/**
 * Structural parent/depth helpers. Post-flip, each line's structural
 * `parentBranchId` is authoritative; this module derives the per-line depth,
 * indent level, and parent index the editor and save boundary read from those
 * pointers, plus the shared positional core (`deriveParentsFromDepths`) that
 * assigns each line its positional parent from a depth array.
 *
 * Survivors and their consumers:
 * - `tabDepth` -- leading-tab count / content-bearing test (paste import,
 *   external tab-bearing text, `deriveParentsFromDepths`).
 * - `deriveParentsFromDepths` -- positional parent assignment from a depth array.
 * - `structuralDepths` / `structuralIndentLevels` -- depth + tab-convention
 *   indent level from the `parentBranchId` chain (render, IndentationUtils,
 *   EditorState).
 * - `structuralParentIndices` -- each line's structural parent as an index into
 *   the line array (the value `planSave` reads from `NoteLine.parentIndex`).
 * - `findStructuralPointerAnomalies` (+ `ParentBranchIdViolation`) -- tab-
 *   independent check that every non-null `parentBranchId` resolves to a
 *   strictly preceding line.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */

/**
 * Number of leading tabs in [text]. Scans chars rather than allocating a trimmed
 * copy: this runs per line, per derivation, on the per-keystroke `notifyChange`
 * path. `tabDepth(t) < t.length` is also the content-bearing test (a line that is
 * nothing but tabs has no content).
 */
fun tabDepth(text: String): Int {
    var d = 0
    while (d < text.length && text[d] == '\t') d++
    return d
}

/**
 * Shared parent-derivation core: given each line's depth (however computed) and
 * its content/head-id, assign each line the head branchId of its positional
 * parent (nearest preceding content-bearing line at a strictly smaller depth),
 * or null for the root.
 */
fun deriveParentsFromDepths(lines: List<LineState>, depths: List<Int>): List<String?> {
    val result = arrayOfNulls<String>(lines.size).toMutableList()
    if (lines.isEmpty()) return result

    fun headId(i: Int): String? = lines[i].branchIds.firstOrNull()

    data class Frame(val depth: Int, val lineIndex: Int)
    val stack = ArrayDeque<Frame>()
    stack.addLast(Frame(depth = depths.getOrElse(0) { 0 }, lineIndex = 0))

    for (i in 1 until lines.size) {
        val depth = depths.getOrElse(i) { 0 }
        // Empty lines (nothing after the leading tabs) never become parents --
        // flip-safe because post-tab text has nothing to strip.
        val text = lines[i].text
        val hasContent = tabDepth(text) < text.length

        while (stack.size > 1 && stack.last().depth >= depth) {
            stack.removeLast()
        }
        result[i] = headId(stack.last().lineIndex)
        if (hasContent) {
            stack.addLast(Frame(depth = depth, lineIndex = i))
        }
    }

    return result
}

/**
 * Depth of each line derived from its `parentBranchId` chain (root-level = 0).
 * Reads structural pointers, never tabs.
 *
 * Single forward pass: a parent is always an *earlier* line (the derivation only
 * ever picks a stack frame with `lineIndex < i`), so its depth is already known
 * and can be memoized. A parent id that doesn't resolve, or resolves to a line at
 * or after this one (the only way a cycle can arise), is treated as root-level
 * rather than walked.
 */
fun structuralDepths(lines: List<LineState>): List<Int> {
    val indexByHead = HashMap<String, Int>()
    lines.forEachIndexed { i, l ->
        val h = l.branchIds.firstOrNull()
        if (h != null && !indexByHead.containsKey(h)) indexByHead[h] = i
    }

    val depths = MutableList(lines.size) { 0 }
    for (i in lines.indices) {
        val parent = lines[i].parentBranchId ?: continue
        val pi = indexByHead[parent] ?: continue
        if (pi >= i) continue
        depths[i] = depths[pi] + 1
    }
    return depths
}

/**
 * Tab-convention indent level per line (root and top-level both 0), derived from
 * the structural `parentBranchId` chain. [structuralDepths] counts the root as an
 * ancestor (root 0, top-level 1); the outline's visual indent treats top-level as
 * 0, hence the -1 for non-root lines. Single source of the convention shared by
 * render, `IndentationUtils.getIndentLevel`, and `EditorState.tabDepthsFromStructure`.
 */
fun structuralIndentLevels(lines: List<LineState>): List<Int> {
    val depths = structuralDepths(lines)
    return depths.mapIndexed { i, d -> if (i == 0) 0 else maxOf(0, d - 1) }
}

/**
 * Each line's structural parent expressed as an INDEX into the same line array
 * (not a head-id string), using `planSave`'s `parentOfLine` convention -- index 0
 * is the note root, so a top-level line (whose `parentBranchId` is the root
 * line's head) resolves to 0, and the root line itself (parentBranchId null)
 * also maps to 0.
 *
 * Positional-by-construction so it survives `resolveBranchIds` (which preserves
 * array order/length but reassigns collision-loser ids) -- a head-id pointer would
 * dangle across that remap, an index does not. This is the value `planSave` reads
 * from `NoteLine.parentIndex` for the parent write.
 *
 * An unresolvable or forward (`>= i`, i.e. cyclic) parent maps to 0.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */
fun structuralParentIndices(lines: List<LineState>): List<Int> {
    val indexByHead = HashMap<String, Int>()
    lines.forEachIndexed { i, l ->
        val h = l.branchIds.firstOrNull()
        if (h != null && !indexByHead.containsKey(h)) indexByHead[h] = i
    }
    return lines.mapIndexed { i, l ->
        val p = l.parentBranchId ?: return@mapIndexed 0
        val pi = indexByHead[p]
        if (pi != null && pi < i) pi else 0
    }
}

/**
 * A drifted structural pointer: [actual] is the line's `parentBranchId`,
 * [expected] describes what a resolvable/preceding parent should look like.
 *
 * Cross-platform mirror: web `ParentBranchIdViolation` in deriveParentBranchIds.ts.
 */
data class ParentBranchIdViolation(
    val index: Int,
    val text: String,
    val expected: String?,
    val actual: String?,
)

/**
 * Tab-INDEPENDENT structural check: every non-null `parentBranchId` must resolve
 * to a STRICTLY PRECEDING line. Dangling ids, self-references and forward
 * references (the only way a cycle can form) are all anomalies.
 */
fun findStructuralPointerAnomalies(lines: List<LineState>): List<ParentBranchIdViolation> {
    val indexByHead = HashMap<String, Int>()
    lines.forEachIndexed { i, l ->
        val h = l.branchIds.firstOrNull()
        if (h != null && !indexByHead.containsKey(h)) indexByHead[h] = i
    }
    val out = mutableListOf<ParentBranchIdViolation>()
    for (i in lines.indices) {
        val parent = lines[i].parentBranchId ?: continue
        val pi = indexByHead[parent]
        if (pi == null || pi >= i) {
            out.add(
                ParentBranchIdViolation(
                    index = i,
                    text = lines[i].text,
                    expected = if (pi == null) "<a resolvable preceding line>"
                    else "<a STRICTLY preceding line>",
                    actual = parent,
                ),
            )
        }
    }
    return out
}
