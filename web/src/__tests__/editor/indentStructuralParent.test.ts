import { describe, it, expect } from 'vitest'
import { controllerWithTabs, parents } from './idStabilityHelpers'

/**
 * Phase 6: indent/unindent maintain `parentBranchId` structurally, reproducing
 * today's POSITIONAL behavior (a parent's direct children detach on indent),
 * with the first-child indent now a no-op (decision #1).
 *
 * parentBranchId head of each line is asserted directly; `head[i]` is the head
 * branchId of line i's parent (or null for the root / top-level lines' root).
 */
describe('Phase 6 indent/unindent structural parent', () => {
  it('indent under a previous sibling sets the parent to that sibling', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    expect(c.state.lines[2]!.text).toBe('B')
    expect(parents(c)).toEqual([null, 'root', 'a'])
  })

  it('indenting a parent DETACHES its direct child to the parent’s new parent (positional)', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: '\tB1', branchIds: ['b1'] },
    )
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    // B indents under A; B1 detaches from B and also becomes a child of A.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B', 'B1'])
    expect(parents(c)).toEqual([null, 'root', 'a', 'a'])
  })

  it('first-child indent is a no-op (decision #1) — no tab, parent unchanged', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
    )
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.indentInternal()
    expect(c.state.lines[1]!.text).toBe('A') // unchanged, no meaningless tab
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('unindent promotes the line one level, children ride along by pointer', () => {
    // Root / A / \tB / \t\tB1  → unindent B → Root / A / B / \t\tB1
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tB', branchIds: ['b'] },
      { text: '\t\tB1', branchIds: ['b1'] },
    )
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.unindentInternal()
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B', 'B1'])
    // B promotes root; B1 stays under B (positional nearest-shallower).
    expect(parents(c)).toEqual([null, 'root', 'root', 'b'])
  })

  it('indent then unindent round-trips parents and text', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    c.state.unindentInternal()
    expect(c.state.lines[2]!.text).toBe('B')
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })
})
