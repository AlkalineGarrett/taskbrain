import { describe, it, expect } from 'vitest'
import { controllerWithTabs, parents } from './idStabilityHelpers'

/**
 * Phase 6: split (Enter) and merge (backspace/delete) change line count. Each
 * must maintain `parentBranchId` positionally — split reattaches a child to the
 * after-half, merge promotes a removed line's children to the nearest surviving
 * shallower line.
 */
describe('Phase 6 split/merge structural parent', () => {
  it('mid-line split of a parent demotes the after-half to child depth', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'Parent', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 2
    c.splitLine(c.state.lines[1]!.effectiveId)
    // 'Parent' has a child (C), so under the child-inheriting split rule the
    // after-half 'rent' is inserted at C's depth: 'Pa' stays the parent, and
    // 'rent' + 'C' are both its children (rather than C reattaching to 'rent').
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'Pa', 'rent', 'C'])
    const beforeHalfHead = c.state.lines[1]!.branchIds[0]
    expect(c.state.lines[1]!.parentBranchId).toBe('root')
    expect(c.state.lines[2]!.parentBranchId).toBe(beforeHalfHead)
    expect(c.state.lines[3]!.parentBranchId).toBe(beforeHalfHead)
  })

  it('plain split keeps both halves as siblings of the root', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'AB', branchIds: ['ab'] },
    )
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 1
    c.splitLine(c.state.lines[1]!.effectiveId)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B'])
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })

  it('backspace-merge promotes the removed line’s child to the survivor', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    c.mergeToPreviousLine(1)
    // P merges into Root; its child C promotes to Root (nearest ancestor).
    expect(c.state.lines.map((l) => l.text)).toEqual(['RootP', 'C'])
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('delete-merge next line promotes the next line’s child to the survivor', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: '\tB1', branchIds: ['b1'] },
    )
    c.mergeNextLine(1)
    // B merges into A; B's child B1 promotes to A.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'AB', 'B1'])
    expect(parents(c)).toEqual([null, 'root', 'a'])
  })
})
