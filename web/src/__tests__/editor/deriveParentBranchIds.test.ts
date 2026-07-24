import { describe, it, expect } from 'vitest'
import { deriveParentBranchIds } from '../../editor/deriveParentBranchIds'

function lines(...entries: Array<[string, string]>) {
  return entries.map(([text, id]) => ({ text, branchIds: [id] }))
}

describe('deriveParentBranchIds', () => {
  it('root-only note has a null parent', () => {
    expect(deriveParentBranchIds(lines(['Root', 'r']))).toEqual([null])
  })

  it('flush lines are children of the root', () => {
    expect(deriveParentBranchIds(lines(['Root', 'r'], ['A', 'a'], ['B', 'b'])))
      .toEqual([null, 'r', 'r'])
  })

  it('nested lines point at their immediate parent', () => {
    expect(
      deriveParentBranchIds(
        lines(['Root', 'r'], ['A', 'a'], ['\tA1', 'a1'], ['\t\tA1a', 'a1a']),
      ),
    ).toEqual([null, 'r', 'a', 'a1'])
  })

  it('dedent attaches to the nearest shallower ancestor', () => {
    // Root / A / \tA1 / B(flush) → B is a child of the root again
    expect(
      deriveParentBranchIds(lines(['Root', 'r'], ['A', 'a'], ['\tA1', 'a1'], ['B', 'b'])),
    ).toEqual([null, 'r', 'a', 'r'])
  })

  it('empty lines never become parents (they reset the stack like planSave)', () => {
    // Root / A / (empty, flush) / \tX → the empty line pops A, so X attaches to
    // the root, exactly as NoteRepository.planSave derives it from the same tabs.
    expect(
      deriveParentBranchIds(lines(['Root', 'r'], ['A', 'a'], ['', 'e'], ['\tX', 'x'])),
    ).toEqual([null, 'r', 'r', 'r'])
  })

  it('uses the parent line head branchId, including sentinels', () => {
    expect(
      deriveParentBranchIds(lines(['Root', 'r'], ['A', '@typed_a'], ['\tA1', 'a1'])),
    ).toEqual([null, 'r', '@typed_a'])
  })
})
