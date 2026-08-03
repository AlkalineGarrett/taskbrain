import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import type { EditorState } from '../../editor/EditorState'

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
  const texts = (c: ReturnType<typeof controllerWith>) => c.state.lines.map((l) => l.text)

  it('indenting a whole-line selection does not indent the following line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
    )
    selectWholeLines(c.state, 2, 2) // whole line B (includes trailing newline)
    c.state.indentInternal()
    expect(texts(c)).toEqual(['Root', 'A', '\tB', 'C']) // C untouched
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
    expect(texts(c)).toEqual(['Root', 'A', '\tB', '\tC', 'D']) // D untouched
  })

  it('unindent then re-indent of a whole-line selection affects only that line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tB', branchIds: ['b'] }, // B indented under A
      { text: 'C', branchIds: ['c'] },
    )
    selectWholeLines(c.state, 2, 2) // whole line B
    c.state.unindentInternal()
    expect(texts(c)).toEqual(['Root', 'A', 'B', 'C'])
    c.state.indentInternal()
    expect(texts(c)).toEqual(['Root', 'A', '\tB', 'C'])
  })

  it('unindenting the 2nd child twice does not unindent the first child (reported)', () => {
    const c = controllerWith(
      { text: 'Parent', branchIds: ['p'] },
      { text: '\tA', branchIds: ['a'] }, // first child
      { text: '\tB', branchIds: ['b'] }, // second child (selected)
    )
    selectWholeLines(c.state, 2, 2) // whole line B
    c.state.unindentInternal() // B → base
    expect(texts(c)).toEqual(['Parent', '\tA', 'B'])
    c.state.unindentInternal() // B already at base — must be a no-op, NOT unindent A
    expect(texts(c)).toEqual(['Parent', '\tA', 'B'])
  })

  it('canUnindent reflects whether the selected line has a tab (gray-out)', () => {
    const c = controllerWith(
      { text: 'Parent', branchIds: ['p'] },
      { text: '\tA', branchIds: ['a'] },
      { text: '\tB', branchIds: ['b'] },
    )
    selectWholeLines(c.state, 2, 2)
    expect(c.state.canUnindent()).toBe(true) // B is indented
    c.state.unindentInternal()
    expect(c.state.canUnindent()).toBe(false) // B now at base — nothing to unindent
  })

  it('canIndent is false for a first child with no previous sibling (gray-out)', () => {
    const c = controllerWith(
      { text: 'Parent', branchIds: ['p'] },
      { text: 'A', branchIds: ['a'] }, // first top-level child, no previous sibling
      { text: 'B', branchIds: ['b'] },
    )
    selectWholeLines(c.state, 1, 1)
    expect(c.state.canIndent()).toBe(false) // A can't indent (no sibling above)
    selectWholeLines(c.state, 2, 2)
    expect(c.state.canIndent()).toBe(true) // B can indent under A
  })
})
