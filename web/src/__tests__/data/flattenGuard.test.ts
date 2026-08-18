import { describe, expect, it } from 'vitest'
import type { NoteLine } from '../../data/Note'
import { detectFromParents, detectSaveByChildren, distinctParentCount, normalizedParents } from '../../data/flattenGuard'

/**
 * Pins the flatten predicate (mirror of app/.../data/FlattenGuardTest.kt). A "parent"
 * is any line with >= 1 child (root counts). Fire iff before had >= 2 such parents
 * AND after has <= 1 (flat).
 */
const line = (content: string, branchId: string, parentBranchId: string | null = null): NoteLine => ({
  content,
  branchId,
  parentBranchId,
})

// Exercises the NoteLine normalization (parentBranchId vs parentIndex) through the
// live predicate entry point.
const detectSave = (before: NoteLine[] | null, after: NoteLine[]) =>
  before == null ? null : detectFromParents(normalizedParents(before), normalizedParents(after), 'n1', 'SAVE')

describe('flattenGuard predicate', () => {
  it('fires for parent → child → grandchild chain flattening (the reported case)', () => {
    const before = [line('parent', 'P'), line('child', 'C', 'P'), line('grandchild', 'G', 'C')]
    const after = [line('parent', 'P'), line('child', 'C', 'P'), line('grandchild', 'G', 'P')]
    expect(distinctParentCount(normalizedParents(before))).toBe(2)
    expect(distinctParentCount(normalizedParents(after))).toBe(1)
    expect(detectSave(before, after)).not.toBeNull()
  })

  it('does not fire for minimal parent → child (no grandchild)', () => {
    const before = [line('parent', 'P'), line('child', 'C', 'P')]
    expect(detectSave(before, before)).toBeNull()
  })

  it('fires for two sibling subtrees flattening', () => {
    const before = [line('r', 'R'), line('A', 'A', 'R'), line('A1', 'A1', 'A'), line('B', 'B', 'R'), line('B1', 'B1', 'B')]
    const after = [line('r', 'R'), line('A', 'A', 'R'), line('A1', 'A1', 'R'), line('B', 'B', 'R'), line('B1', 'B1', 'R')]
    expect(detectSave(before, after)).not.toBeNull()
  })

  it('does not fire for an already-flat note', () => {
    const before = [line('r', 'R'), line('a', 'A', 'R'), line('b', 'B', 'R')]
    expect(detectSave(before, before)).toBeNull()
  })

  it('does not fire when after is still nested', () => {
    const before = [line('r', 'R'), line('A', 'A', 'R'), line('A1', 'A1', 'A'), line('B', 'B', 'R'), line('B1', 'B1', 'B')]
    const after = [line('r', 'R'), line('A', 'A', 'R'), line('A1', 'A1', 'R'), line('B', 'B', 'R'), line('B1', 'B1', 'B')]
    expect(detectSave(before, after)).toBeNull()
  })

  it('never fires with a missing before', () => {
    const after = [line('parent', 'P'), line('child', 'C', 'P')]
    expect(detectSave(null, after)).toBeNull()
  })

  it('normalizes a parentIndex-based after the same as parentBranchId', () => {
    const before = [line('parent', 'P'), line('child', 'C', 'P'), line('grandchild', 'G', 'C')]
    const after: NoteLine[] = [
      { content: 'parent', branchId: 'P', parentBranchId: null },
      { content: 'child', branchId: 'C', parentBranchId: null, parentIndex: 0 },
      { content: 'grandchild', branchId: 'G', parentBranchId: null, parentIndex: 0 },
    ]
    expect(distinctParentCount(normalizedParents(after))).toBe(1)
    expect(detectSave(before, after)).not.toBeNull()
  })
})

describe('flattenGuard save path (childrenBases vs postSaveChildren)', () => {
  it('fires when a nested note collapses to flat', () => {
    const before = new Map([['R', ['A']], ['A', ['B']]])
    const after = new Map([['R', ['A', 'B']], ['A', []]])
    expect(detectSaveByChildren(before, after, 'n1')).not.toBeNull()
  })

  it('does not fire when nesting is preserved via stray re-link', () => {
    const before = new Map([['R', ['A']], ['A', ['B']]])
    const after = new Map([['R', ['A']], ['A', ['B']]])
    expect(detectSaveByChildren(before, after, 'n1')).toBeNull()
  })

  it('does not fire for an already-flat note', () => {
    const before = new Map([['R', ['A', 'B']]])
    expect(detectSaveByChildren(before, before, 'n1')).toBeNull()
  })
})

describe('flattenGuard live-op path (before/after parent lists)', () => {
  it('fires when an op collapses a chain to flat', () => {
    // parent -> child -> grandchild, then grandchild reparented to root.
    const before = [null, 'P', 'C']
    const after = [null, 'P', 'P']
    expect(detectFromParents(before, after, 'n1', 'EDIT_OP')).not.toBeNull()
  })

  it('does not fire when the op keeps nesting', () => {
    const before = [null, 'P', 'C']
    const after = [null, 'P', 'C']
    expect(detectFromParents(before, after, 'n1', 'EDIT_OP')).toBeNull()
  })
})
