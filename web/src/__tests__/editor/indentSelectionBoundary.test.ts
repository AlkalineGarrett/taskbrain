import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import type { EditorState } from '../../editor/EditorState'
import { getIndentLevel } from '../../editor/IndentationUtils'

/**
 * A whole-line selection spans [lineStart, nextLineStart] — it includes the
 * trailing newline, so selection.max sits at the *next* line's offset 0.
 * Indent/unindent must still affect only the genuinely-selected lines:
 *
 * 1. Indenting a whole-line selection must NOT indent the following line.
 * 2. Unindenting must NOT pull the selection back over the preceding line's
 *    newline (which would make the next indent/unindent hit the preceding line).
 *
 * Cross-platform mirror: app/.../ui/currentnote/IndentSelectionBoundaryTest.kt.
 */
// Mirrors the web gutter selection (useEditorInteractions.selectLineRange):
// [lineStart, lastLineStart + lastLine.length], +1 only for a trailing empty line.
function selectWholeLines(state: EditorState, first: number, last: number): void {
  const start = state.getLineStartOffset(first)
  const lastLine = state.lines[last]!
  let end = state.getLineStartOffset(last) + lastLine.text.length
  if (lastLine.text.length === 0 && last < state.lines.length - 1) end += 1
  state.setSelection(start, end)
}

describe('indent/unindent whole-line selection boundary', () => {
  // Post-flip, indent/unindent change no text — they only reparent
  // (parentBranchId). Depth is read structurally, so assertions that used to
  // check leading tabs in text now check getIndentLevel per line. Text is always
  // tab-free.
  const texts = (c: ReturnType<typeof controllerWith>) => c.state.lines.map((l) => l.text)
  const depths = (c: ReturnType<typeof controllerWith>) =>
    c.state.lines.map((_, i) => getIndentLevel(c.state.lines, i))

  it('indenting a whole-line selection does not indent the following line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
    )
    selectWholeLines(c.state, 2, 2) // whole line B (includes trailing newline)
    c.state.indentInternal()
    // B indents under A (depth 1); C is untouched (still depth 0). Text unchanged.
    expect(texts(c)).toEqual(['Root', 'A', 'B', 'C'])
    expect(depths(c)).toEqual([0, 0, 1, 0])
    expect(c.state.lines[2]!.parentBranchId).toBe('a')
  })

  it('indenting a multi-line whole selection does not indent the line after the block', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
      { text: 'D', branchIds: ['d'] },
    )
    selectWholeLines(c.state, 2, 3) // whole lines B and C
    c.state.indentInternal()
    // B and C indent under A; D untouched (still top-level). indentInternal
    // normalizes every line's pointer — top-level lines point at the root head.
    expect(depths(c)).toEqual([0, 0, 1, 1, 0])
    expect(c.state.lines[2]!.parentBranchId).toBe('a')
    expect(c.state.lines[3]!.parentBranchId).toBe('a')
    expect(c.state.lines[4]!.parentBranchId).toBe('root') // D still top-level
  })

  it('unindent then re-indent of a whole-line selection affects only that line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'], parentBranchId: 'root' },
      { text: 'B', branchIds: ['b'], parentBranchId: 'a' }, // B indented under A
      { text: 'C', branchIds: ['c'], parentBranchId: 'root' },
    )
    expect(depths(c)).toEqual([0, 0, 1, 0])
    selectWholeLines(c.state, 2, 2) // whole line B
    c.state.unindentInternal()
    expect(depths(c)).toEqual([0, 0, 0, 0]) // B back to top-level
    expect(c.state.lines[2]!.parentBranchId).toBe('root')
    selectWholeLines(c.state, 2, 2)
    c.state.indentInternal()
    expect(depths(c)).toEqual([0, 0, 1, 0]) // B under A again; C untouched
    expect(c.state.lines[2]!.parentBranchId).toBe('a')
  })

  it('unindenting the 2nd child twice does not unindent the first child (reported)', () => {
    // Genuinely-indented children need a top-level parent, so Parent is itself a
    // top-level line (a child of the note root) and A/B are its indent-1 children.
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'Parent', branchIds: ['p'], parentBranchId: 'root' },
      { text: 'A', branchIds: ['a'], parentBranchId: 'p' }, // first child
      { text: 'B', branchIds: ['b'], parentBranchId: 'p' }, // second child (selected)
    )
    expect(depths(c)).toEqual([0, 0, 1, 1])
    selectWholeLines(c.state, 3, 3) // whole line B
    c.state.unindentInternal() // B → up one level (out from under Parent)
    expect(depths(c)).toEqual([0, 0, 1, 0]) // A still indented under Parent
    c.state.unindentInternal() // B already shallower than A — must NOT unindent A
    expect(depths(c)).toEqual([0, 0, 1, 0])
    expect(c.state.lines[2]!.parentBranchId).toBe('p') // A untouched
  })

  it('canUnindent reflects whether the selected line is indented (gray-out)', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'Parent', branchIds: ['p'], parentBranchId: 'root' },
      { text: 'A', branchIds: ['a'], parentBranchId: 'p' },
      { text: 'B', branchIds: ['b'], parentBranchId: 'p' },
    )
    selectWholeLines(c.state, 3, 3)
    expect(c.state.canUnindent()).toBe(true) // B is indented (depth 1)
    c.state.unindentInternal()
    expect(c.state.canUnindent()).toBe(false) // B now at depth 0 — nothing left to unindent
  })

  it('canIndent is false for a first child with no previous sibling (gray-out)', () => {
    // A/B point at the root head so the root line itself isn't mistaken for a
    // previous sibling (both would otherwise read parentBranchId null).
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'], parentBranchId: 'root' }, // first top-level child, no previous sibling
      { text: 'B', branchIds: ['b'], parentBranchId: 'root' },
    )
    selectWholeLines(c.state, 1, 1)
    expect(c.state.canIndent()).toBe(false) // A can't indent (no sibling above)
    selectWholeLines(c.state, 2, 2)
    expect(c.state.canIndent()).toBe(true) // B can indent under A
  })
})
