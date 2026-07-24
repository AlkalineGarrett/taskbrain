package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.alkaline.taskbrain.data.StructuralViolation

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
        // Empty lines (no content after stripping any leading tabs) never become
        // parents -- flip-safe because post-tab text has nothing to strip.
        val content = lines[i].text.trimStart('\t')

        while (stack.size > 1 && stack.last().depth >= depth) {
            stack.removeLast()
        }
        result[i] = headId(stack.last().lineIndex)
        if (content.isNotEmpty()) {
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
 * A parent id that doesn't resolve to a preceding line, or a cycle, terminates
 * the walk (treated as root-level) rather than looping.
 *
 * Cross-platform mirror: web/src/editor/deriveParentBranchIds.ts.
 */
fun structuralDepths(lines: List<LineState>): List<Int> {
    val indexByHead = HashMap<String, Int>()
    lines.forEachIndexed { i, l ->
        val h = l.branchIds.firstOrNull()
        if (h != null && !indexByHead.containsKey(h)) indexByHead[h] = i
    }

    return lines.map { line ->
        var depth = 0
        var parent = line.parentBranchId
        val seen = HashSet<Int>()
        while (parent != null) {
            val pi = indexByHead[parent]
            if (pi == null || seen.contains(pi)) break
            seen.add(pi)
            depth++
            parent = lines[pi].parentBranchId
        }
        depth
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
    val depths = lines.map { it.text.takeWhile { c -> c == '\t' }.length }
    return deriveParentsFromDepths(lines, depths)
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

fun assertParentBranchIdsConsistent(lines: List<LineState>) {
    val expected = deriveParentBranchIds(lines)
    for (i in lines.indices) {
        if (lines[i].parentBranchId != expected[i]) {
            throw IllegalStateException(
                "[structural-parent-oracle] line $i (\"${lines[i].text}\"): " +
                    "parentBranchId=${lines[i].parentBranchId} but tab-derivation " +
                    "expects ${expected[i]}",
            )
        }
    }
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
