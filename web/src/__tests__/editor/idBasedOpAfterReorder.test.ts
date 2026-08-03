import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'

/**
 * Stage 5 (editor id-addressing refactor): the public op APIs take a line's
 * stable effectiveId, not an array index. The headline property is that an op
 * issued against an id lands on THAT line even after a reorder has shifted its
 * index — the exact class of bug (op hits whatever is now at the old index)
 * the index→id conversion exists to kill.
 *
 * Cross-platform mirror: app/.../ui/currentnote/IdBasedOpAfterReorderTest.kt.
 */
describe('id-based op after reorder', () => {
  it('updateLineContent after a move hits the moved line, not its old index', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['A'] },
      { text: 'B', branchIds: ['B'] },
    )
    const aId = c.state.lines[1]!.effectiveId
    expect(c.state.lines[1]!.text).toBe('A')

    // Move A down: order becomes Root, B, A — A is now at index 2.
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    expect(c.moveDown()).toBe(true)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'B', 'A'])

    // Op by A's id must reach A (now index 2), not the line at index 1 (B).
    c.updateLineContent(aId, 'A-edited', 'A-edited'.length)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'B', 'A-edited'])
  })

  it('toggleCheckboxOnLine after a move toggles the moved line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: '☐ task', branchIds: ['t'] },
      { text: 'other', branchIds: ['o'] },
    )
    const taskId = c.state.lines[1]!.effectiveId

    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    expect(c.moveDown()).toBe(true)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'other', '☐ task'])

    c.toggleCheckboxOnLine(taskId)
    expect(c.state.lines[2]!.text).toBe('☑ task')
    expect(c.state.lines[1]!.text).toBe('other')
  })

  it('op against a stale id no-ops rather than corrupting another line', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['A'] },
    )
    expect(c.indexOf('no-such-id')).toBeNull()
    c.updateLineContent('no-such-id', 'poison', 6)
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A'])
  })
})
