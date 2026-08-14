import { describe, it, expect } from 'vitest'
import { controllerWithTabs, parents } from './idStabilityHelpers'
import type { EditorController } from '@/editor/EditorController'

/**
 * Pasting a single line onto a destination line must land at the DESTINATION's
 * structural depth, not depth 0. Post-flip the editor text is tab-free (depth lives
 * in `parentBranchId`), so the paste's relative-indent shift must anchor on the
 * destination's structural depth — not the (always-zero) tab count of its text.
 *
 * Regression: pasting a level-1 checkbox line onto a level-1 checkbox line
 * unindented it to level 0.
 *
 * Cross-platform mirror: app/.../ui/currentnote/PasteIndentInheritTest.kt.
 */
describe('paste inherits the destination structural depth', () => {
  const pasteAtEndOf = (c: EditorController, lineIndex: number, clip: string) => {
    c.state.focusedLineIndex = lineIndex
    c.state.clearSelection()
    c.state.lines[lineIndex]!.cursorPosition = c.state.lines[lineIndex]!.text.length
    c.paste(clip)
  }

  it('paste a checkbox line onto a level-1 checkbox line stays at level 1', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '☐ parent', branchIds: ['p'] },
      { text: '\t☐ target', branchIds: ['t'] },
    )
    pasteAtEndOf(c, 2, '☐ item')
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '☐ parent', '☐ target', '☐ item'])
    expect(parents(c)).toEqual([null, 'root', 'p', 'p'])
  })

  it('paste a checkbox line onto a top-level checkbox line stays at level 0', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '☐ target', branchIds: ['t'] },
    )
    pasteAtEndOf(c, 1, '☐ item')
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '☐ target', '☐ item'])
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })

  it('paste onto a level-2 line stays at level 2', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• b', branchIds: ['b'] },
      { text: '\t\t• c', branchIds: ['c'] },
    )
    pasteAtEndOf(c, 3, '• item')
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• a', '• b', '• c', '• item'])
    expect(parents(c)).toEqual([null, 'root', 'a', 'b', 'b'])
  })

  it('multi-line paste preserves relative indent anchored at the destination depth', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• dest', branchIds: ['d'] },
    )
    pasteAtEndOf(c, 2, '• x\n\t• y')
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '• a', '• dest', '• x', '• y'])
    const xHead = c.state.lines[3]!.branchIds[0]
    expect(c.state.lines[3]!.parentBranchId).toBe('a')
    expect(c.state.lines[4]!.parentBranchId).toBe(xHead)
  })
})
