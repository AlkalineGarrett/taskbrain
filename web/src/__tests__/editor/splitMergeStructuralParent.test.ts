import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import {
  setStructuralParentOracle,
  deriveParentBranchIds,
} from '../../editor/deriveParentBranchIds'

/**
 * Phase 6: split (Enter) and merge (backspace/delete) change line count. Each
 * must maintain `parentBranchId` positionally — split reattaches a child to the
 * after-half, merge promotes a removed line's children to the nearest surviving
 * shallower line. The oracle is enabled, so `notifyChange` throws on any drift.
 */
function parents(c: ReturnType<typeof controllerWith>): (string | null)[] {
  return c.state.lines.map((l) => l.parentBranchId)
}

describe('Phase 6 split/merge structural parent', () => {
  afterEach(() => setStructuralParentOracle(false))

  it('split reattaches a child to the after-half (positional)', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'Parent', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 2
    c.splitLine(1)
    // 'Parent' splits into 'Pa' / 'rent'; the child C's nearest preceding
    // shallower line is now the after-half.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'Pa', 'rent', '\tC'])
    const afterHalfHead = c.state.lines[2]!.branchIds[0]
    expect(c.state.lines[3]!.parentBranchId).toBe(afterHalfHead)
    expect(c.state.lines[1]!.parentBranchId).toBe('root')
    expect(c.state.lines[2]!.parentBranchId).toBe('root')
  })

  it('plain split keeps both halves as siblings of the root', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'AB', branchIds: ['ab'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 1
    c.splitLine(1)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B'])
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })

  it('backspace-merge promotes the removed line’s child to the survivor', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    setStructuralParentOracle(true)
    c.mergeToPreviousLine(1)
    // P merges into Root; its child C promotes to Root (nearest ancestor).
    expect(c.state.lines.map((l) => l.text)).toEqual(['RootP', '\tC'])
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('delete-merge next line promotes the next line’s child to the survivor', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: '\tB1', branchIds: ['b1'] },
    )
    setStructuralParentOracle(true)
    c.mergeNextLine(1)
    // B merges into A; B's child B1 promotes to A.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'AB', '\tB1'])
    expect(parents(c)).toEqual([null, 'root', 'a'])
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
  })
})
