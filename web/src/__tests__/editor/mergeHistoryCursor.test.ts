import { describe, expect, it } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'

/**
 * Merge history (`branchIdContentLengths`) is identity data: which id owns which part of a merged
 * line. A cursor move must not erase it, or the next split hands the absorbed line a fresh id and
 * its doc (and per-line history) is lost. Parity: MergeHistoryCursorTest.kt.
 */
describe('merge history survives cursor moves', () => {
  function merged() {
    const state = new EditorState()
    state.lines = ['Title', 'A', 'B'].map((t, i) => { const l = new LineState(t); l.branchIds = [`id${i}`]; l.parentBranchId = i ? 'id0' : null; return l })
    const controller = new EditorController(state)
    state.lines[2]!.updateFull('B', 0)
    state.focusedLineIndex = 2
    controller.deleteBackward('id2')
    return { state, controller, line: state.lines[1]! }
  }
  it('keeps the absorbed id when the line is split again after the cursor moved', () => {
    const { state, controller, line } = merged()
    expect(line.branchIds).toEqual(['id1', 'id2'])
    controller.setCursor(line.effectiveId, 0)
    controller.setCursor(line.effectiveId, 1)
    controller.splitLine(line.effectiveId)
    expect(state.lines.map(l => [l.text, l.branchIds[0]])).toEqual([['Title', 'id0'], ['A', 'id1'], ['B', 'id2']])
  })
  it('drops merge history once the text actually changes', () => {
    const { line } = merged()
    line.updateFull('AxB', 2)
    expect(line.branchIdContentLengths).toEqual([])
  })
})

describe('moving lines keeps each line object', () => {
  it('moves the objects themselves, with their cursor and merge history', () => {
    const state = new EditorState()
    state.lines = ['Title', 'A', 'B', 'C'].map((t, i) => { const l = new LineState(t); l.branchIds = [`m${i}`]; l.parentBranchId = i ? 'm0' : null; return l })
    const controller = new EditorController(state)
    const c = state.lines[3]!
    c.branchIds = ['m3', 'mx']
    c.branchIdContentLengths = [1, 0]
    c.updateFull('C', 1)
    state.focusedLineIndex = 3
    expect(controller.moveUp()).toBe(true)
    expect(state.lines.map(l => l.text)).toEqual(['Title', 'A', 'C', 'B'])
    expect(state.lines[2]).toBe(c)
    expect(c.branchIdContentLengths).toEqual([1, 0])
    expect(c.cursorPosition).toBe(1)
  })
})
