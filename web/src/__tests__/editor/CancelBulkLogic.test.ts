import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'

/**
 * Post-flip, depth lives in `parentBranchId`, not tabs in text. Seed structure
 * from the leading tabs, then strip them (mirroring the runtime tab-free text).
 */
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

const id = (state: EditorState, i: number) => state.lines[i]!.effectiveId

describe('check propagation across a same-level selection (#3/#5)', () => {
  it('checking a box sets same-level task lines in the selection to checked', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '☐ C')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☑ B', '☑ C'])
  })

  it('sets to the anchor final state — unchecking propagates unchecked', () => {
    const { controller, state } = controllerWithLines('Tasks', '☑ A', '☑ B')
    selectLines(state, 1, 2)
    controller.toggleCheckboxOnLine(id(state, 1)) // A: checked -> unchecked
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☐ A', '☐ B'])
  })

  it('overrides a cancelled sibling when bulk-checking (D2)', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '⊘ B')
    selectLines(state, 1, 2)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☑ B'])
  })

  it('affects only the anchor level — not children or other-level lines', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '\t☐ A1', '☐ B')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1)) // A is level 0
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☐ A1', '☑ B'])
  })

  it('skips non-task lines inside the selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', 'plain', '☐ B')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', 'plain', '☑ B'])
  })

  it('does not propagate without a multi-line selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☐ B'])
  })

  it('does not propagate when the tapped box is outside the selection (D4)', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '☐ C')
    selectLines(state, 2, 3) // B..C selected; tap A (outside)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☐ B', '☐ C'])
  })
})

describe('cancelTasks across a same-level selection (#2/#4)', () => {
  it('cancels same-level task lines in the selection, not children', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '\t☐ B1', '☐ C')
    selectLines(state, 1, 4)
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '⊘ B', '☐ B1', '⊘ C'])
  })

  it('cancels checked and unchecked siblings alike', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☑ B')
    selectLines(state, 1, 2)
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '⊘ B'])
  })

  it('cancels just the anchor line when there is no multi-line selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '☐ B'])
  })

  it('is a no-op when the anchor is not a task line', () => {
    const { controller, state } = controllerWithLines('Tasks', 'plain', '☐ B')
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', 'plain', '☐ B'])
  })

  it('marks cancelled lines recently-closed so they fade before hiding', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    selectLines(state, 1, 2)
    controller.cancelTasks(id(state, 1))
    expect(controller.recentlyCheckedIndices).toEqual(new Set([1, 2]))
  })
})

describe('uncancelLine', () => {
  it('reactivates a cancelled line to unchecked', () => {
    const { controller, state } = controllerWithLines('Tasks', '⊘ A')
    controller.uncancelLine(id(state, 1))
    expect(state.lines[1]!.text).toBe('☐ A')
  })

  it('is a no-op on a non-task line', () => {
    const { controller, state } = controllerWithLines('Tasks', 'plain')
    controller.uncancelLine(id(state, 1))
    expect(state.lines[1]!.text).toBe('plain')
  })
})
