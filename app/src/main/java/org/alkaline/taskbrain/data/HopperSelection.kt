package org.alkaline.taskbrain.data

/**
 * The set of branchIds a hopper shows: the root line plus the first [n] OPEN
 * (neither checked nor cancelled) direct children of the root, each bringing its
 * whole subtree (descendants regardless of their own closed state — only DIRECT
 * children are filtered). Filtering a pre-order `lines` list by this set
 * preserves document order.
 *
 * Shared by two callers so they can't drift:
 *  - the `hopper` DSL builtin (initial synthesis — `synthesizeHopper`), and
 *  - the editable hopper session's window ADVANCE at save
 *    (`InlineEditSession.recomputeHopperVisibleIds`), which recomputes from the
 *    session's OWN editor state so the just-checked item drops and the next
 *    unchecked rises without a save -> store -> directive re-eval round-trip (see
 *    the local-first principle and docs/hopper.md). The window is NOT recomputed
 *    on the toggle itself — the checked item holds its slot (stays visible, no
 *    replacement pops in) until save.
 *
 * Keep in sync with web: HopperSelection.ts.
 */
fun hopperVisibleBranchIds(lines: List<NoteLine>, n: Int): Set<String> {
    if (lines.isEmpty()) return emptySet()
    val visible = LinkedHashSet<String>()
    val root = lines[0]
    visible.add(root.branchId)

    val childrenByParent = LinkedHashMap<String, MutableList<NoteLine>>()
    for (l in lines) {
        val p = l.parentBranchId ?: continue
        childrenByParent.getOrPut(p) { mutableListOf() }.add(l)
    }

    val directChildren = childrenByParent[root.branchId] ?: emptyList()
    val taken = directChildren.filter { !isClosedLine(it.content) }.take(maxOf(0, n))

    fun collect(line: NoteLine) {
        visible.add(line.branchId)
        childrenByParent[line.branchId]?.forEach { collect(it) }
    }
    taken.forEach { collect(it) }
    return visible
}

/**
 * Recovers the effective N from an already-synthesized visible set: the number
 * of OPEN (neither checked nor cancelled) direct children of the root that fall
 * inside [visibleIds]. At synthesis time every taken child is open, so this
 * equals `min(N, openCount)` — the count the session must preserve as items get
 * checked or cancelled. Used to seed / refresh the session's `hopperN` without
 * threading N through the DSL value round-trip.
 *
 * Keep in sync with web: HopperSelection.ts.
 */
fun hopperNFromVisible(lines: List<NoteLine>, visibleIds: Set<String>): Int {
    if (lines.isEmpty()) return 0
    val rootId = lines[0].branchId
    return lines.count {
        it.parentBranchId == rootId && visibleIds.contains(it.branchId) && !isClosedLine(it.content)
    }
}
