import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'

/**
 * A whole-line (gutter) selection deletes the selected lines entirely — no empty
 * line is left behind — even when the selection reaches the last line of the note.
 * The only exception is selecting the whole note, which must retain one empty line.
 *
 * Exercises the real gutter path: `EditorState.selectLineRange` (what the gutter
 * drag calls) followed by `deleteSelectionInternal` (the core of cut / delete).
 * Cross-platform mirror: app/.../ui/currentnote/GutterSelectionCutTest.kt.
 */
describe('gutter-selection cut leaves no empty line behind', () => {
  const stateOf = (text: string): EditorState => {
    const s = new EditorState()
    s.updateFromText(text)
    return s
  }

  it('gutter-cut a middle line leaves no empty line', () => {
    const state = stateOf('l0\nl1\nl2')
    state.selectLineRange(1, 1)
    state.deleteSelectionInternal()
    expect(state.text).toBe('l0\nl2')
    expect(state.lines.length).toBe(2)
  })

  it('gutter-cut the last line leaves no empty line', () => {
    const state = stateOf('l0\nl1\nl2')
    state.selectLineRange(2, 2)
    state.deleteSelectionInternal()
    expect(state.text).toBe('l0\nl1')
    expect(state.lines.length).toBe(2)
  })

  it('gutter-cut multiple lines ending at the last line leaves no empty line', () => {
    const state = stateOf('l0\nl1\nl2\nl3')
    state.selectLineRange(1, 3)
    state.deleteSelectionInternal()
    expect(state.text).toBe('l0')
    expect(state.lines.length).toBe(1)
  })

  it('gutter-cut the first line leaves no empty line', () => {
    const state = stateOf('l0\nl1\nl2')
    state.selectLineRange(0, 0)
    state.deleteSelectionInternal()
    expect(state.text).toBe('l1\nl2')
    expect(state.lines.length).toBe(2)
  })

  it('gutter-cut every line retains one empty line', () => {
    const state = stateOf('l0\nl1\nl2')
    state.selectLineRange(0, 2)
    state.deleteSelectionInternal()
    expect(state.text).toBe('')
    expect(state.lines.length).toBe(1)
  })
})
