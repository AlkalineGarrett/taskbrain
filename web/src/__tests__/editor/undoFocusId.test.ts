import { describe, it, expect } from 'vitest'
import { EditorController } from '../../editor/EditorController'
import { EditorState } from '../../editor/EditorState'
import { UndoManager } from '../../editor/UndoManager'
import { controllerWith } from './idStabilityHelpers'

/**
 * Stage 6 (undo id-ification): undo snapshots and the editing-line grouping key
 * reference lines by effectiveId instead of array index. The snapshot restores
 * its whole array verbatim, so the id path agrees with the old index for lines
 * that carry an id; the positional field remains only as the fallback for a
 * tempId-only line whose id doesn't survive the rebuild.
 *
 * Cross-platform mirror: app/.../ui/currentnote/undo/UndoFocusIdTest.kt.
 */
describe('undo focus id', () => {
  it('undo restores focus to the line bearing the captured focused id', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['A'] },
      { text: 'B', branchIds: ['B'] },
    )
    c.undoManager.setBaseline(c.state.lines, c.state.focusedLineIndex)
    c.setCursor(c.state.lines[2]!.effectiveId, 1)
    c.updateLineContent(c.state.lines[2]!.effectiveId, 'B-edited', 8)
    c.setCursor(c.state.lines[0]!.effectiveId, 0)
    c.undo()
    const focused = c.state.lines[c.state.focusedLineIndex]!
    expect(focused.effectiveId).toBe('B')
    expect(focused.text).toBe('B')
  })

  it('tempId-only focused line falls back to the clamped snapshot position on undo', () => {
    const state = new EditorState()
    state.updateFromText('first\nsecond\nthird')
    const c = new EditorController(state)
    c.undoManager.setBaseline(state.lines, state.focusedLineIndex)
    const tempFocusId = state.lines[1]!.effectiveId
    // A branchId-less line's effectiveId is its tempId.
    expect(tempFocusId).toBe(state.lines[1]!.tempId)

    c.setCursor(tempFocusId, 0)
    c.updateLineContent(tempFocusId, 'second-edited', 13)
    c.setCursor(state.lines[0]!.effectiveId, 0)
    c.undo()

    // The captured tempId can't resolve after rebuild, so the clamped index (1)
    // is used — focus lands back on the middle row.
    expect(c.state.focusedLineIndex).toBe(1)
    expect(c.state.lines[1]!.text).toBe('second')
  })

  it('editing-line grouping key is id-based and survives a reorder of lines', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'A', branchIds: ['A'] },
      { text: 'B', branchIds: ['B'] },
    ])
    const um = new UndoManager()
    state.focusedLineIndex = 0
    um.beginEditingLine(state.lines, state.focusedLineIndex, state.focusedLineId) // pending for id "A"
    state.lines[0]!.updateFull('A2', 2)

    // Reorder A to the end WITHOUT a fresh capture: [B, A2]. Focus still A.
    const a = state.lines.shift()!
    state.lines.push(a)
    state.focusedLineIndex = 1
    expect(state.focusedLineId).toBe('A')

    // Same logical line (id "A") — must not open a new undo group, so the
    // original pre-edit pending (["A","B"]) is what commits and undo restores.
    um.beginEditingLine(state.lines, state.focusedLineIndex, state.focusedLineId)
    um.commitPendingUndoState(state.lines, state.focusedLineIndex)
    const snap = um.undo(state.lines, state.focusedLineIndex)
    expect(snap!.lineContents).toEqual(['A', 'B'])
  })
})
