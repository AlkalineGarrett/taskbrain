import type { NoteLine } from './Note'
import { isClosedLine } from './checkbox'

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
 *    unchecked rises without a save → store → directive re-eval round-trip (see
 *    the local-first principle and docs/hopper.md). The window is NOT recomputed
 *    on the toggle itself — the checked item holds its slot (stays visible, no
 *    replacement pops in) until save.
 *
 * Keep in sync with Android: HopperSelection.kt.
 */
export function hopperVisibleBranchIds(lines: NoteLine[], n: number): Set<string> {
  const visible = new Set<string>()
  if (lines.length === 0) return visible
  const root = lines[0]!
  visible.add(root.branchId)

  const childrenByParent = new Map<string, NoteLine[]>()
  for (const l of lines) {
    const p = l.parentBranchId ?? null
    if (p == null) continue
    const arr = childrenByParent.get(p)
    if (arr) arr.push(l)
    else childrenByParent.set(p, [l])
  }

  const directChildren = childrenByParent.get(root.branchId) ?? []
  const taken = directChildren.filter((l) => !isClosedLine(l.content)).slice(0, Math.max(0, n))

  const collect = (line: NoteLine): void => {
    visible.add(line.branchId)
    for (const c of childrenByParent.get(line.branchId) ?? []) collect(c)
  }
  for (const child of taken) collect(child)
  return visible
}

/**
 * Recovers the effective N from an already-synthesized visible set: the number
 * of OPEN (neither checked nor cancelled) direct children of the root that fall
 * inside [visibleIds]. At synthesis time every taken child is open, so this
 * equals `min(N, openCount)` — the count the session must preserve as items get
 * checked or cancelled.
 * Used to seed / refresh the session's `hopperN` without threading N through the
 * DSL value round-trip.
 *
 * Keep in sync with Android: HopperSelection.kt.
 */
export function hopperNFromVisible(lines: NoteLine[], visibleIds: Set<string>): number {
  if (lines.length === 0) return 0
  const rootId = lines[0]!.branchId
  return lines.filter(
    (l) => l.parentBranchId === rootId && visibleIds.has(l.branchId) && !isClosedLine(l.content),
  ).length
}
