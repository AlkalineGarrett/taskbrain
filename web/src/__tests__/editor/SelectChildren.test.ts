import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'

// Mirror of Android SelectChildrenTest. "Select children" grows the selection to
// be subtree-complete (line + all descendants), one-shot / grow-down, including
// hidden (completed) descendants.

function seedStructure(lines: LineState[]): LineState[] {
  lines.forEach((l, i) => { if (l.branchIds.length === 0) l.branchIds = [`seed${i}`] })
  const parents = deriveParentsFromDepths(lines, lines.map((l) => tabDepth(l.text)))
  lines.forEach((l, i) => { l.parentBranchId = parents[i]! })
  lines.forEach((l) => l.updateFull(l.text.replace(/^\t+/, ''), 0))
  return lines
}

function controllerWithLines(...texts: string[]): { controller: EditorController; state: EditorState } {
  const state = new EditorState()
  state.lines = seedStructure(texts.map((t) => new LineState(t)))
  state.focusedLineIndex = 0
  return { controller: new EditorController(state), state }
}

function selectLines(state: EditorState, startIdx: number, endIdx: number): void {
  const start = state.getLineStartOffset(startIdx)
  const end = state.getLineStartOffset(endIdx) + state.lines[endIdx]!.text.length
  state.setSelection(start, end)
}

describe('selectChildren (grow selection to the subtree)', () => {
  it('grows a parent selection to its whole subtree', () => {
    const { controller, state } = controllerWithLines('Root', 'A', '\tA1', '\tA2', '\t\tA2a', 'B')
    selectLines(state, 1, 1)
    expect(controller.canSelectChildren()).toBe(true)
    controller.selectChildren()
    expect(state.getSelectedLineRange()).toEqual([1, 4])
  })

  it('is a no-op on a leaf line', () => {
    const { controller, state } = controllerWithLines('Root', 'A', 'B')
    selectLines(state, 1, 1)
    expect(controller.canSelectChildren()).toBe(false)
    controller.selectChildren()
    expect(state.getSelectedLineRange()).toEqual([1, 1])
  })

  it("extends a multi-line selection to the last line's descendants (grow-down)", () => {
    const { controller, state } = controllerWithLines('Root', 'A', 'B', '\tB1', '\tB2', 'C')
    selectLines(state, 1, 2)
    expect(controller.canSelectChildren()).toBe(true)
    controller.selectChildren()
    expect(state.getSelectedLineRange()).toEqual([1, 4])
  })

  it('is a no-op when already subtree-complete', () => {
    const { controller, state } = controllerWithLines('Root', 'A', '\tA1', 'B')
    selectLines(state, 1, 2)
    expect(controller.canSelectChildren()).toBe(false)
    controller.selectChildren()
    expect(state.getSelectedLineRange()).toEqual([1, 2])
  })

  it('includes completed (hidden) descendants', () => {
    const { controller, state } = controllerWithLines('Root', 'A', '\t☑ A1', '\tA2', 'B')
    selectLines(state, 1, 1)
    controller.selectChildren()
    expect(state.getSelectedLineRange()).toEqual([1, 3])
  })
})
