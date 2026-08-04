import type { NoteLine } from '@/data/Note'
import { newSentinelBranchId } from '@/data/BranchIdSentinel'
import { extractPrefix } from './LineState'

/**
 * Resolves branchId conflicts at save time.
 *
 * When multiple lines claim the same branchId (e.g., after a split), the line with
 * the most content (excluding prefix) keeps the branchId. Others get a fresh
 * `split` sentinel so the save planner allocates a new Firestore document.
 *
 * Lines arriving with no primary id at all also get a `split` sentinel — the
 * editor is supposed to stamp a sentinel at edit time, but this is the
 * defensive scaffolding so structural identity is unambiguous at save entry.
 *
 * For lines with multiple branchIds (from merges), the first (primary) branchId is used.
 */
export function resolveBranchIds(
  contentLines: string[],
  lineBranchIds: string[][],
  parentIndices?: number[],
): NoteLine[] {
  interface LineCandidate {
    index: number
    branchId: string
    contentLength: number
  }

  const candidates: LineCandidate[] = []
  for (let i = 0; i < contentLines.length; i++) {
    const ids = lineBranchIds[i] ?? []
    const primaryId = ids[0]
    if (!primaryId) continue
    const prefix = extractPrefix(contentLines[i]!)
    const contentLength = contentLines[i]!.length - prefix.length
    candidates.push({ index: i, branchId: primaryId, contentLength })
  }

  // Group by branchId, pick winner (longest content)
  const branchIdWinner = new Map<string, number>()
  const grouped = new Map<string, LineCandidate[]>()
  for (const c of candidates) {
    const group = grouped.get(c.branchId)
    if (group) {
      group.push(c)
    } else {
      grouped.set(c.branchId, [c])
    }
  }
  for (const [branchId, group] of grouped) {
    let best = group[0]!
    for (let i = 1; i < group.length; i++) {
      if (group[i]!.contentLength > best.contentLength) {
        best = group[i]!
      }
    }
    branchIdWinner.set(branchId, best.index)
  }

  return contentLines.map((content, index) => {
    const ids = lineBranchIds[index] ?? []
    const primaryId = ids[0] ?? null
    const resolvedId =
      primaryId != null && branchIdWinner.get(primaryId) === index
        ? primaryId
        : newSentinelBranchId('split')
    // Phase 6: carry the positional structural parent through unchanged — this
    // map preserves array order/length, so the index stays aligned.
    const parentIndex = parentIndices?.[index]
    return parentIndex === undefined
      ? { content, branchId: resolvedId }
      : { content, branchId: resolvedId, parentIndex }
  })
}
