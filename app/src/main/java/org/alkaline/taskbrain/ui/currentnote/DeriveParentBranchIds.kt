package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.alkaline.taskbrain.data.StructuralViolation

/**
 * Number of leading tabs in [text] -- the single definition of tab depth used by
 * the Phase 6 scaffolding. Scans chars rather than allocating a trimmed copy:
 * this runs per line, per derivation, on the per-keystroke `notifyChange` path.
 * `tabDepth(t) < t.length` is also the content-bearing test (a line that is
 * nothing but tabs has no content).
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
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
 * or null for the root. This is the single positional algorithm both the
 * tab-based derivation and the per-op structural logic delegate to, so they
 * cannot drift.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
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
 * This is the flip-safe depth source -- it reads structural pointers, never
 * tabs -- so per-op logic built on it keeps working after tabs are retired, and
 * the oracle stays a genuine cross-check (pointer-derived vs tab-derived).
 *
 * Single forward pass: a parent is always an *earlier* line (the derivation only
 * ever picks a stack frame with `lineIndex < i`), so its depth is already known
 * and can be memoized. A parent id that doesn't resolve, or resolves to a line at
 * or after this one (the only way a cycle can arise), is treated as root-level
 * rather than walked.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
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
 * Phase 6 flip plumbing: each line's structural parent expressed as an INDEX into
 * the same line array (not a head-id string), using `planSave`'s `parentOfLine`
 * convention -- index 0 is the note root, so a top-level line (whose
 * `parentBranchId` is the root line's head) resolves to 0, and the root line
 * itself (parentBranchId null) also maps to 0.
 *
 * Positional-by-construction so it survives `resolveBranchIds` (which preserves
 * array order/length but reassigns collision-loser ids) -- a head-id pointer would
 * dangle across that remap, an index does not. This is the value `planSave` reads
 * from `NoteLine.parentIndex` for the save-boundary cross-check (F1) and, at the
 * flip (F2), for the parent write itself.
 *
 * An unresolvable or forward (`>= i`, i.e. cyclic) parent maps to 0; the
 * save-boundary shadow then diverges from the tab derivation and logs the anomaly.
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
 * Phase 6 scaffold: derive each line's structural `parentBranchId` from the
 * leading tabs in its text, mirroring `NoteRepository.planSave`'s parent-stack
 * derivation EXACTLY so the two agree during the cutover.
 *
 * Rules (identical to planSave):
 * - Line 0 is the note root -> `parentBranchId = null`.
 * - A line's parent is the nearest preceding *content-bearing* line at a
 *   strictly smaller tab depth. Empty lines (no content after stripping tabs)
 *   never become parents -- indented children below them attach to the last
 *   content-bearing ancestor.
 * - The returned value is the parent line's head branchId (real id or sentinel),
 *   or null for the root.
 *
 * Kept as the seed (at load) and the oracle reference (during dual-write); it,
 * and the whole tab representation, are deleted at the reader flip.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */
fun deriveParentBranchIds(lines: List<LineState>): List<String?> {
    return deriveParentsFromDepths(lines, lines.map { tabDepth(it.text) })
}

/**
 * Phase 6 dual-write oracle (TEMPORARY — removed at the reader flip).
 *
 * During the cutover, every mutation is supposed to maintain each line's
 * structural `parentBranchId` natively (indent -> previous sibling, etc.) while
 * tabs remain the live representation. This oracle asserts that the natively
 * maintained field agrees, line-for-line, with what the tab derivation (the
 * source `planSave` reads today) produces. A mismatch means some mutation site
 * failed to keep the structural pointer in sync -- exactly the silent
 * corruption the roadmap warns about, surfaced loudly instead.
 *
 * Enabled only in tests / debug via [setStructuralParentOracle]; the production
 * `notifyChange` path skips it. Once readers move onto `parentBranchId` and the
 * tab representation is retired, this -- and [deriveParentBranchIds] -- are deleted.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */
private var structuralParentOracleEnabled = false

fun setStructuralParentOracle(enabled: Boolean) {
    structuralParentOracleEnabled = enabled
}

fun isStructuralParentOracleEnabled(): Boolean = structuralParentOracleEnabled

/**
 * Tab-INDEPENDENT structural check: every non-null `parentBranchId` must resolve
 * to a STRICTLY PRECEDING line. Dangling ids, self-references and forward
 * references (the only way a cycle can form) are all anomalies.
 *
 * This is the only check with teeth at the `reassignParentsFromTabs` sites. There
 * the pointer is assigned *from* [deriveParentBranchIds], so the oracle's
 * pointer-vs-tab comparison comes out equal by construction and can never fail --
 * it is comparing the tab derivation against itself. This check doesn't look at
 * tabs at all, so it still catches a structurally broken pointer set.
 */
fun findStructuralPointerAnomalies(lines: List<LineState>): List<StructuralViolation> {
    val indexByHead = HashMap<String, Int>()
    lines.forEachIndexed { i, l ->
        val h = l.branchIds.firstOrNull()
        if (h != null && !indexByHead.containsKey(h)) indexByHead[h] = i
    }
    val out = mutableListOf<StructuralViolation>()
    for (i in lines.indices) {
        val parent = lines[i].parentBranchId ?: continue
        val pi = indexByHead[parent]
        if (pi == null || pi >= i) {
            out.add(
                StructuralViolation(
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

fun assertParentBranchIdsConsistent(lines: List<LineState>) {
    // Structural anomalies first: they're representation-independent, so they stay
    // meaningful even where the tab comparison below is tautological.
    findStructuralPointerAnomalies(lines).firstOrNull()?.let { a ->
        throw IllegalStateException(
            "[structural-parent-oracle] line ${a.index} (\"${a.text}\"): " +
                "parentBranchId=${a.actual} does not resolve to ${a.expected}",
        )
    }
    val v = findParentBranchIdViolations(lines).firstOrNull() ?: return
    throw IllegalStateException(
        "[structural-parent-oracle] line ${v.index} (\"${v.text}\"): " +
            "parentBranchId=${v.actual} but tab-derivation expects ${v.expected}",
    )
}

/**
 * Phase 6 real-data diagnostic (log-only sibling of the throwing oracle).
 *
 * The throwing oracle is for tests — fail fast. On the developer's real data we
 * want the same drift detection *without* crashing an in-progress edit: tabs are
 * still the authoritative representation (dual-write), so a `parentBranchId`
 * drift does not mis-save or mis-render anything — it only means some mutation
 * failed to keep the structural pointer in sync, which is exactly the signal we
 * want before the reader flip. Enabled in debug builds (see [TaskBrainApplication]).
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */
private var structuralParentOracleLogging = false

fun setStructuralParentOracleLogging(enabled: Boolean) {
    structuralParentOracleLogging = enabled
}

fun isStructuralParentOracleLoggingEnabled(): Boolean = structuralParentOracleLogging

/**
 * Pure drift finder for the real-data diagnostic: returns every line whose
 * `parentBranchId` disagrees with the tab layout (empty when consistent). The
 * caller (debug-build `notifyChange`) hands the result to [StructuralMismatchStore],
 * which dedupes, persists, and drives the status-bar counter. Never throws — tabs
 * are still authoritative, so a drift is a signal, not data loss.
 */
fun findParentBranchIdViolations(lines: List<LineState>): List<StructuralViolation> {
    // Representation-independent anomalies count as drift too -- and are the only
    // thing detectable at the tab-derived assignment sites.
    val anomalies = findStructuralPointerAnomalies(lines)
    if (anomalies.isNotEmpty()) return anomalies
    val expected = deriveParentBranchIds(lines)
    val out = mutableListOf<StructuralViolation>()
    for (i in lines.indices) {
        if (lines[i].parentBranchId != expected[i]) {
            out.add(
                StructuralViolation(
                    index = i,
                    text = lines[i].text,
                    expected = expected[i],
                    actual = lines[i].parentBranchId,
                ),
            )
        }
    }
    return out
}
