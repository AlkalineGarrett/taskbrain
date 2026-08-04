import { describe, it, expect } from 'vitest'
import { structuralParentIndices } from '../../editor/deriveParentBranchIds'
import { resolveBranchIds } from '../../editor/resolveBranchIds'

/**
 * Phase 6 flip (F1) plumbing: `structuralParentIndices` maps each line's
 * `parentBranchId` (head-id) chain to a positional parent index using planSave's
 * `parentOfLine` convention (0 = note root), and `resolveBranchIds` carries that
 * index through unchanged (it preserves array order/length).
 */
describe('structuralParentIndices', () => {
  const line = (head: string, parentBranchId: string | null) => ({
    branchIds: [head],
    parentBranchId,
  })

  it('maps a nested chain to preceding indices; root and top-level → 0', () => {
    // 0: Root (parent null)
    // 1: A   (parent = root head) → 0
    // 2: B   (parent = A)         → 1
    // 3: C   (parent = A)         → 1  (sibling of B under A)
    const lines = [
      line('note_1', null),
      line('a', 'note_1'),
      line('b', 'a'),
      line('c', 'a'),
    ]
    expect(structuralParentIndices(lines)).toEqual([0, 0, 1, 1])
  })

  it('clamps an unresolvable parent to 0 (surfaces as a save-boundary divergence)', () => {
    const lines = [line('note_1', null), line('a', 'ghost')]
    expect(structuralParentIndices(lines)).toEqual([0, 0])
  })

  it('clamps a forward/self reference to 0 (cycle guard)', () => {
    // line 1 claims line 2 as parent (forward) — not a valid preceding parent.
    const lines = [line('note_1', null), line('a', 'b'), line('b', 'note_1')]
    expect(structuralParentIndices(lines)).toEqual([0, 0, 0])
  })

  it('resolveBranchIds threads parentIndex through onto each NoteLine', () => {
    const out = resolveBranchIds(
      ['Root', 'A', '\tB'],
      [['note_1'], ['a'], ['b']],
      [0, 0, 1],
    )
    expect(out.map((l) => l.parentIndex)).toEqual([0, 0, 1])
  })

  it('resolveBranchIds omits parentIndex when no indices are supplied', () => {
    const out = resolveBranchIds(['Root', 'A'], [['note_1'], ['a']])
    expect(out.every((l) => l.parentIndex === undefined)).toBe(true)
  })

  it('keeps parentIndex aligned even when a collision reassigns an id', () => {
    // Two lines claim id "dup"; the shorter loses its id to a fresh sentinel, but
    // the positional parentIndex stays put (it is indexed by array position).
    const out = resolveBranchIds(
      ['Root', 'dup-long-content', 'dup'],
      [['note_1'], ['dup'], ['dup']],
      [0, 0, 1],
    )
    expect(out[2]!.parentIndex).toBe(1)
    // The loser (shorter content, index 2) got a fresh split sentinel...
    expect(out[2]!.branchId).not.toBe('dup')
    // ...but the winner kept it.
    expect(out[1]!.branchId).toBe('dup')
  })
})
