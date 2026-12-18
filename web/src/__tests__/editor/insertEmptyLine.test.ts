import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'

/** root ─ a ─ child, b */
function controller(): EditorController {
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'Title', branchIds: ['root'], parentBranchId: null },
    { text: 'a', branchIds: ['a'], parentBranchId: 'root' },
    { text: 'child', branchIds: ['child'], parentBranchId: 'a' },
    { text: 'b', branchIds: ['b'], parentBranchId: 'root' },
  ])
  return new EditorController(state)
}

const shape = (c: EditorController) =>
  c.state.lines.map((l) => [l.text, l.branchIds[0], l.parentBranchId])

describe('EditorController.insertEmptyLine', () => {
  it('index 0 empties the root in place and moves its text to a new top-level line 1', () => {
    const c = controller()
    c.insertEmptyLine(0, 0)
    const moved = c.state.lines[1]!.branchIds[0]
    expect(moved).not.toBe('root')
    expect(shape(c)).toEqual([
      ['', 'root', null],
      ['Title', moved, 'root'],
      ['a', 'a', 'root'],
      ['child', 'child', 'a'],
      ['b', 'b', 'root'],
    ])
    expect(c.state.focusedLineIndex).toBe(0)
  })

  it('inserts at the given depth without reparenting neighbors', () => {
    const c = controller()
    c.insertEmptyLine(3, 1) // after child, as a second child of a
    const id = c.state.lines[3]!.branchIds[0]
    expect(shape(c)).toEqual([
      ['Title', 'root', null],
      ['a', 'a', 'root'],
      ['child', 'child', 'a'],
      ['', id, 'a'],
      ['b', 'b', 'root'],
    ])
    expect(c.state.focusedLineIndex).toBe(3)
  })

  it('appends at the end of the note', () => {
    const c = controller()
    c.insertEmptyLine(4, 0)
    expect(shape(c).at(-1)).toEqual(['', c.state.lines[4]!.branchIds[0], 'root'])
    expect(c.state.focusedLineIndex).toBe(4)
  })

  it('is one undo step', () => {
    const c = controller()
    c.insertEmptyLine(0, 0)
    c.undo()
    expect(shape(c)).toEqual([
      ['Title', 'root', null],
      ['a', 'a', 'root'],
      ['child', 'child', 'a'],
      ['b', 'b', 'root'],
    ])
  })
})
