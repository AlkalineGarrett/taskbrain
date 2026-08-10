import { describe, it, expect } from 'vitest'
import { hopperVisibleBranchIds, hopperNFromVisible } from '@/data/HopperSelection'
import type { NoteLine } from '@/data/Note'

/** Tasks: A(unchecked), B(checked), C(unchecked) w/ grandchild C1, D(unchecked). */
function lines(): NoteLine[] {
  return [
    { content: 'Tasks', branchId: 'n1', parentBranchId: null },
    { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
    { content: '☑ B', branchId: 'b', parentBranchId: 'n1' },
    { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
    { content: '\t☐ C1', branchId: 'c1', parentBranchId: 'c' },
    { content: '☐ D', branchId: 'd', parentBranchId: 'n1' },
  ]
}

describe('hopperVisibleBranchIds', () => {
  it('root + first N unchecked direct children, each with its whole subtree; skips checked', () => {
    // n=2 → A and C (B checked, skipped); C brings C1; D is beyond the window.
    expect(hopperVisibleBranchIds(lines(), 2)).toEqual(new Set(['n1', 'a', 'c', 'c1']))
  })

  it('caps at the available unchecked count when N exceeds it', () => {
    expect(hopperVisibleBranchIds(lines(), 10)).toEqual(new Set(['n1', 'a', 'c', 'c1', 'd']))
  })

  it('label only when nothing is unchecked', () => {
    const allChecked: NoteLine[] = [
      { content: 'Tasks', branchId: 'n1', parentBranchId: null },
      { content: '☑ A', branchId: 'a', parentBranchId: 'n1' },
    ]
    expect(hopperVisibleBranchIds(allChecked, 3)).toEqual(new Set(['n1']))
  })

  it('empty lines → empty set', () => {
    expect(hopperVisibleBranchIds([], 2)).toEqual(new Set())
  })

  it('skips cancelled direct children uniformly with checked (#1)', () => {
    // B checked, C cancelled → both skipped; n=2 → A and D.
    const withCancelled: NoteLine[] = [
      { content: 'Tasks', branchId: 'n1', parentBranchId: null },
      { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      { content: '☑ B', branchId: 'b', parentBranchId: 'n1' },
      { content: '⊘ C', branchId: 'c', parentBranchId: 'n1' },
      { content: '☐ D', branchId: 'd', parentBranchId: 'n1' },
    ]
    expect(hopperVisibleBranchIds(withCancelled, 2)).toEqual(new Set(['n1', 'a', 'd']))
  })
})

describe('hopperNFromVisible', () => {
  it('recovers N as the unchecked direct children inside the visible set', () => {
    const vis = hopperVisibleBranchIds(lines(), 2) // {n1,a,c,c1}
    expect(hopperNFromVisible(lines(), vis)).toBe(2)
  })

  it('recovers min(N, unchecked) — visible set already capped by availability', () => {
    const vis = hopperVisibleBranchIds(lines(), 10) // {n1,a,c,c1,d} — 3 unchecked
    expect(hopperNFromVisible(lines(), vis)).toBe(3)
  })

  it('does not count a checked child even if it is (somehow) in the visible set', () => {
    // A visible set that includes the checked B must not inflate N.
    expect(hopperNFromVisible(lines(), new Set(['n1', 'a', 'b']))).toBe(1)
  })
})
