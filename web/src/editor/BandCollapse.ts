import type { LineState } from './LineState'
import type { CollapsibleBand } from '@/data/DisplaySettingsStore'
import { VisibilityBand } from '@/dsl/taskAttention'

export function collapsibleBand(band: VisibilityBand): CollapsibleBand | null {
  return band === VisibilityBand.Future ? 'future' : band === VisibilityBand.Hidden ? 'hidden' : band === VisibilityBand.Completed ? 'completed' : null
}

/** Structural parents followed by the containing view's rendered ancestry. */
export function bandAncestors(lines: readonly LineState[], index: number, root: string, inherited: readonly string[] = []): string[] {
  const result: string[] = []
  const seen = new Set<string>()
  let id = lines[index]?.parentBranchId
  while (id && !seen.has(id)) {
    const parent = lines.find(line => line.effectiveId === id)
    if (!parent && id !== root) break
    seen.add(id); result.push(id)
    if (id === root) break
    id = parent?.parentBranchId
  }
  for (const id of [root, ...inherited]) if (id && !seen.has(id)) { seen.add(id); result.push(id) }
  return result
}
