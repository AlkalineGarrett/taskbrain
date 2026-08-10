import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { BULLET, CHECKBOX_UNCHECKED, CHECKBOX_CHECKED } from '../../editor/LinePrefixes'

function controllerWithLines(...texts: string[]): { controller: EditorController; state: EditorState } {
  const state = new EditorState()
  state.lines = texts.map((t) => new LineState(t))
  state.focusedLineIndex = 0
  return { controller: new EditorController(state), state }
}

describe('command-bar bullet/checkbox cross-conversion', () => {
  it('bullet button on a FOCUSED checkbox line (line 1) converts to bullet', () => {
    const { controller, state } = controllerWithLines('Title', `${CHECKBOX_UNCHECKED}task`)
    state.focusedLineIndex = 1
    controller.toggleBullet()
    expect(state.lines[1]!.text).toBe(`${BULLET}task`)
    expect(state.lines[0]!.text).toBe('Title')
  })

  it('checkbox button on a FOCUSED bullet line (line 1) converts to checkbox', () => {
    const { controller, state } = controllerWithLines('Title', `${BULLET}task`)
    state.focusedLineIndex = 1
    controller.toggleCheckbox()
    expect(state.lines[1]!.text).toBe(`${CHECKBOX_UNCHECKED}task`)
    expect(state.lines[0]!.text).toBe('Title')
  })

  it('with NO focus set (focusedLineId empty) the toggle falls back to line 0', () => {
    const { controller, state } = controllerWithLines('Title', `${CHECKBOX_UNCHECKED}task`)
    state.focusedLineId = '' // simulate lost/never-set focus
    controller.toggleBullet()
    // Fallback: line 0 (title) gets the bullet; the checkbox line is untouched.
    expect(state.lines[0]!.text).toBe(`${BULLET}Title`)
    expect(state.lines[1]!.text).toBe(`${CHECKBOX_UNCHECKED}task`)
  })
})

describe('selection boundaries survive a whole-line prefix toggle', () => {
  // Gutter-select whole lines 1..2, toggle the checkbox button, and assert the
  // selection still covers exactly those lines — the start must NOT slide onto
  // the prior line, and the selection must not shrink.
  function selectWholeLines(state: EditorState, startIdx: number, endIdx: number): void {
    const start = state.getLineStartOffset(startIdx)
    const end = state.getLineStartOffset(endIdx) + state.lines[endIdx]!.text.length
    state.setSelection(start, end)
    state.focusedLineIndex = startIdx
  }

  it('removing checkboxes keeps the selection on the same lines (start stays put)', () => {
    const { controller, state } = controllerWithLines('Title', `${CHECKBOX_CHECKED}a`, `${CHECKBOX_CHECKED}b`)
    selectWholeLines(state, 1, 2)
    controller.toggleCheckbox() // checked -> none
    expect(state.lines.map((l) => l.text)).toEqual(['Title', 'a', 'b'])
    expect(state.selection.start).toBe(state.getLineStartOffset(1))
    expect(state.selection.end).toBe(state.getLineStartOffset(2) + state.lines[2]!.text.length)
    expect(state.getSelectedLineRange()).toEqual([1, 2])
  })

  it('adding checkboxes grows the selection to include the new prefixes (start stays put)', () => {
    const { controller, state } = controllerWithLines('Title', 'a', 'b')
    selectWholeLines(state, 1, 2)
    controller.toggleCheckbox() // none -> unchecked
    expect(state.lines.map((l) => l.text)).toEqual(['Title', `${CHECKBOX_UNCHECKED}a`, `${CHECKBOX_UNCHECKED}b`])
    expect(state.selection.start).toBe(state.getLineStartOffset(1))
    expect(state.selection.end).toBe(state.getLineStartOffset(2) + state.lines[2]!.text.length)
    expect(state.getSelectedLineRange()).toEqual([1, 2])
  })
})
