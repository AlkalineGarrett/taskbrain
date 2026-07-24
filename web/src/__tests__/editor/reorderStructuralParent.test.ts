import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import {
  setStructuralParentOracle,
  deriveParentBranchIds,
} from '../../editor/deriveParentBranchIds'

/**
 * Phase 6: reorder ops (move up/down, recycle, sort-completed) move content+ids
 * between positions without changing any surviving line's own depth. Each must
 * re-derive `parentBranchId` positionally on the new order (decision F: recompute
 * parent from destination). The oracle is enabled, so `notifyChange` throws if a
 * reorder leaves a stale pointer — the test failing loud is the point.
 */
function parents(c: ReturnType<typeof controllerWith>): (string | null)[] {
  return c.state.lines.map((l) => l.parentBranchId)
}

describe('Phase 6 reorder structural parent', () => {
  afterEach(() => setStructuralParentOracle(false))

  it('move down reparents a moved child to its destination parent', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
      { text: 'B', branchIds: ['b'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    expect(c.moveDown()).toBe(true)
    // A1 (depth 1) moves below B; its nearest preceding shallower line is now B.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B', '\tA1'])
    expect(parents(c)).toEqual([null, 'root', 'root', 'b'])
  })

  it('move up keeps parentBranchId consistent with the tab derivation', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'first', branchIds: ['first'] },
      { text: 'second', branchIds: ['second'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    expect(c.moveUp()).toBe(true)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'second', 'first'])
    // Flat top-level siblings: all stay under the root regardless of order.
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })

  it('recycle re-derives parents for the leapfrogged run', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['p'] },
      { text: 'first', branchIds: ['first'] },
      { text: 'second', branchIds: ['second'] },
      { text: 'third', branchIds: ['third'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    expect(c.recycle()).toBe(true)
    // Flat sibling run under 'parent' — order changes, parentage does not.
    expect(parents(c)).toEqual([null, 'p', 'p', 'p'])
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
  })

  it('sort completed to bottom re-derives parents on the sorted order', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['p'] },
      { text: 'a', branchIds: ['a'] },
      { text: '☑ b', branchIds: ['b'] },
      { text: 'c', branchIds: ['c'] },
    )
    setStructuralParentOracle(true)
    expect(c.sortCompletedToBottom()).toBe(true)
    // completed 'b' sinks below 'c'; all remain children of 'parent'.
    expect(c.state.lines.map((l) => l.text)).toEqual(['parent', 'a', 'c', '☑ b'])
    expect(parents(c)).toEqual([null, 'p', 'p', 'p'])
  })
})
