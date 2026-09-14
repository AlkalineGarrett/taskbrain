import type { LineState } from './LineState'
import type { CollapsibleBand } from '@/data/DisplaySettingsStore'
import { VisibilityBand } from '@/dsl/taskAttention'

export function collapsibleBand(band: VisibilityBand): CollapsibleBand | null {
  return band === VisibilityBand.Future ? 'future' : band === VisibilityBand.Hidden ? 'hidden' : band === VisibilityBand.Completed ? 'completed' : null
}

/** Build the per-render effectiveId→line lookup once and thread it into `bandAncestors` (O(1) walk).
 *  First-wins on duplicate ids, matching the `.find` it replaces. */
export function bandAncestorsById(lines: readonly LineState[]): Map<string, LineState> {
  const byId = new Map<string, LineState>()
  for (const line of lines) if (!byId.has(line.effectiveId)) byId.set(line.effectiveId, line)
  return byId
}

/** Structural parents followed by the containing view's rendered ancestry. */
export function bandAncestors(lines: readonly LineState[], index: number, root: string, inherited: readonly string[] = [], byId?: ReadonlyMap<string, LineState>): string[] {
  const lookup = byId ?? bandAncestorsById(lines)
  const result: string[] = []
  const seen = new Set<string>()
  let id = lines[index]?.parentBranchId
  while (id && !seen.has(id)) {
    const parent = lookup.get(id)
    if (!parent && id !== root) break
    seen.add(id); result.push(id)
    if (id === root) break
    id = parent?.parentBranchId
  }
  for (const id of [root, ...inherited]) if (id && !seen.has(id)) { seen.add(id); result.push(id) }
  return result
}
