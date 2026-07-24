import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { setStructuralParentOracle } from '../../editor/deriveParentBranchIds'

/**
 * Phase 6: indent/unindent maintain `parentBranchId` structurally, reproducing
 * today's POSITIONAL behavior (a parent's direct children detach on indent),
 * with the first-child indent now a no-op (decision #1). The oracle is enabled
 * so every mutation is cross-checked against the tab derivation.
 *
 * parentBranchId head of each line is asserted directly; `head[i]` is the head
 * branchId of line i's parent (or null for the root / top-level lines' root).
 */
function parents(c: ReturnType<typeof controllerWith>): (string | null)[] {
  return c.state.lines.map((l) => l.parentBranchId)
}

describe('Phase 6 indent/unindent structural parent', () => {
  afterEach(() => setStructuralParentOracle(false))

  it('indent under a previous sibling sets the parent to that sibling', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    expect(c.state.lines[2]!.text).toBe('\tB')
    expect(parents(c)).toEqual([null, 'root', 'a'])
  })

  it('indenting a parent DETACHES its direct child to the parent’s new parent (positional)', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: '\tB1', branchIds: ['b1'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    // B indents under A; B1 detaches from B and also becomes a child of A.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', '\tB', '\tB1'])
    expect(parents(c)).toEqual([null, 'root', 'a', 'a'])
  })

  it('first-child indent is a no-op (decision #1) — no tab, parent unchanged', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.indentInternal()
    expect(c.state.lines[1]!.text).toBe('A') // unchanged, no meaningless tab
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('unindent promotes the line one level, children ride along by pointer', () => {
    // Root / A / \tB / \t\tB1  → unindent B → Root / A / B / \t\tB1
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tB', branchIds: ['b'] },
      { text: '\t\tB1', branchIds: ['b1'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.unindentInternal()
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B', '\t\tB1'])
    // B promotes root; B1 stays under B (positional nearest-shallower).
    expect(parents(c)).toEqual([null, 'root', 'root', 'b'])
  })

  it('indent then unindent round-trips parents and text', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    c.state.unindentInternal()
    expect(c.state.lines[2]!.text).toBe('B')
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })
})
