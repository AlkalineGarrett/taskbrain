import { describe, it, expect } from 'vitest'
import { controllerWithTabs, parents } from './idStabilityHelpers'
import type { EditorController } from '@/editor/EditorController'

/**
 * Enter on a line that HAS a first child creates the new line at the first child's
 * prefix and depth (a new sibling of the children), instead of continuing the
 * focused line's own prefix/depth. A line with no children keeps the old behavior.
 *
 * Applies uniformly (end-of-line and mid-line split); generalizes to a prefix-less
 * parent (a plain header over bulleted items yields a child bullet). The first line
 * of every fixture is the note root; depth is expressed as leading tabs and derived
 * into structural parents by `controllerWithTabs`.
 *
 * Cross-platform mirror: app/.../ui/currentnote/SplitInheritsChildPrefixTest.kt.
 */
describe('split inherits the first child’s prefix + depth', () => {
  const splitAtEnd = (c: EditorController, lineIndex: number) => {
    c.state.focusedLineIndex = lineIndex
    c.state.lines[lineIndex]!.cursorPosition = c.state.lines[lineIndex]!.text.length
    c.splitLine(c.state.lines[lineIndex]!.effectiveId)
  }

  it('Enter on a bulleted parent inserts a child bullet at the child’s depth', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• Parent', branchIds: ['p'] },
      { text: '\t• child', branchIds: ['c'] },
    )
    splitAtEnd(c, 1)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• Parent', '• ', '• child'])
    expect(parents(c)).toEqual([null, 'root', 'p', 'p'])
  })

  it('Enter on a prefix-less header with bulleted children yields a child bullet', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'Groceries', branchIds: ['g'] },
      { text: '\t• milk', branchIds: ['m'] },
    )
    splitAtEnd(c, 1)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'Groceries', '• ', '• milk'])
    expect(parents(c)).toEqual([null, 'root', 'g', 'g'])
  })

  it('inherited checkbox child prefix is demoted to unchecked on the new line', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '☐ Parent', branchIds: ['p'] },
      { text: '\t☑ done', branchIds: ['c'] },
    )
    splitAtEnd(c, 1)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ ', '☑ done'])
    expect(parents(c)).toEqual([null, 'root', 'p', 'p'])
  })

  it('Enter on a childless line keeps its own prefix and depth', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• A', branchIds: ['a'] },
      { text: '• B', branchIds: ['b'] },
    )
    // A and B are siblings under root; A has no child of its own.
    splitAtEnd(c, 1)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• A', '• ', '• B'])
    expect(parents(c)).toEqual([null, 'root', 'root', 'root'])
  })

  it('Enter at the beginning of a line duplicates its own prefix, ignoring children', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• Parent', branchIds: ['p'] },
      { text: '\t• child', branchIds: ['c'] },
    )
    // Cursor at the very start of content (right after "• ").
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = c.state.lines[1]!.prefix.length
    c.splitLine(c.state.lines[1]!.effectiveId)
    // A blank sibling appears above; "Parent" keeps its OWN prefix + depth (level 0),
    // not the child's; the child stays under the content line.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• ', '• Parent', '• child'])
    expect(parents(c)).toEqual([null, 'root', 'root', 'p'])
  })

  it('Enter at the beginning of a checked line duplicates the checkbox, ignoring children', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '☑ Parent', branchIds: ['p'] },
      { text: '\t• child', branchIds: ['c'] },
    )
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = c.state.lines[1]!.prefix.length
    c.splitLine(c.state.lines[1]!.effectiveId)
    // The pushed-down content keeps its own checked box; the blank line above is
    // demoted to unchecked. Neither adopts the child's bullet.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '☐ ', '☑ Parent', '• child'])
    expect(parents(c)).toEqual([null, 'root', 'root', 'p'])
  })

  it('mid-line split of a parent demotes the tail to the child’s depth', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• Parent', branchIds: ['p'] },
      { text: '\t• child', branchIds: ['c'] },
    )
    // Cursor after "• Par" (prefix "• " = 2, + "Par" = 5).
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 5
    c.splitLine(c.state.lines[1]!.effectiveId)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• Par', '• ent', '• child'])
    const parentHead = c.state.lines[1]!.branchIds[0]
    expect(c.state.lines[1]!.parentBranchId).toBe('root')
    expect(c.state.lines[2]!.parentBranchId).toBe(parentHead)
    expect(c.state.lines[3]!.parentBranchId).toBe(parentHead)
  })

  it('deeper grandchild subtree keeps its structure after the child-level insert', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• Parent', branchIds: ['p'] },
      { text: '\t• child', branchIds: ['c'] },
      { text: '\t\t• grandchild', branchIds: ['g'] },
    )
    splitAtEnd(c, 1)
    expect(c.state.lines.map((l) => l.text)).toEqual([
      'Root', '• Parent', '• ', '• child', '• grandchild',
    ])
    expect(parents(c)).toEqual([null, 'root', 'p', 'p', 'c'])
  })
})
