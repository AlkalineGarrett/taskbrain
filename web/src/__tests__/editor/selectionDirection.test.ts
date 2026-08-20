import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'

/**
 * Selection direction invariant: a selection has a fixed ANCHOR and a moving CARET.
 * The caret is where the visible cursor sits and where the next shift+arrow extends
 * from; the anchor is the end it pivots around. Directionality:
 *   - gutter drag DOWN / single line → caret at the END of the last line
 *   - gutter drag UP → caret at the START of the first line
 *   - text drag L→R → caret on the right; R→L → caret on the left
 * Before the fix, `setSelection` dropped the caret at the range MIN and never set
 * `selectionAnchor`, so shift+arrow extended from "wherever the cursor last was".
 */
describe('selection direction: anchor vs caret', () => {
  // "aaa\nbbb\nccc": line offsets 0 / 4 / 8, total length 11.
  const stateOf = (text: string): EditorState => {
    const s = new EditorState()
    s.updateFromText(text)
    return s
  }

  it('setSelection(anchor, caret) puts the caret at `caret` and records the anchor', () => {
    const s = stateOf('aaa\nbbb\nccc')
    // Mid-line range (offsets 1..3 of "aaa") so the full-line trailing-newline
    // extension doesn't apply — isolates the anchor/caret placement.
    s.setSelection(1, 3) // anchor left, caret right
    expect(s.selectionAnchor).toBe(1)
    expect(s.getCursorGlobalOffset()).toBe(3)
    expect(s.getEffectiveSelectionRange()).toEqual([1, 3])
  })

  describe('gutter selection', () => {
    it('drag DOWN leaves the caret at the end of the last line', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectLinesFromGutter(0, 2)
      expect(s.selectionAnchor).toBe(0) // start of first line
      expect(s.getCursorGlobalOffset()).toBe(11) // end of last line
      expect(s.getEffectiveSelectionRange()).toEqual([0, 11])
    })

    it('drag UP leaves the caret at the start of the first line', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectLinesFromGutter(2, 0)
      expect(s.selectionAnchor).toBe(11) // end of last line
      expect(s.getCursorGlobalOffset()).toBe(0) // start of first line
      expect(s.getEffectiveSelectionRange()).toEqual([0, 11])
    })

    it('a single line is treated as DOWN — caret at its end', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectLinesFromGutter(1, 1)
      expect(s.selectionAnchor).toBe(4) // start of "bbb"
      expect(s.getCursorGlobalOffset()).toBe(7) // end of "bbb"
    })
  })

  describe('shift+arrow extends from the caret, keeping the anchor', () => {
    // Mirror what useEditorLineKeyboard does: base = getCursorGlobalOffset(), then
    // extendSelectionTo(base ± 1).
    it('after gutter DOWN, shift+Left shrinks from the right end', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectLinesFromGutter(0, 2) // anchor 0, caret 11
      s.extendSelectionTo(s.getCursorGlobalOffset() - 1) // shift+Left
      expect(s.selectionAnchor).toBe(0)
      expect(s.getCursorGlobalOffset()).toBe(10)
      expect(s.getEffectiveSelectionRange()).toEqual([0, 10])
    })

    it('after gutter UP, shift+Right shrinks from the left end', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectLinesFromGutter(2, 0) // anchor 11, caret 0
      s.extendSelectionTo(s.getCursorGlobalOffset() + 1) // shift+Right
      expect(s.selectionAnchor).toBe(11)
      expect(s.getCursorGlobalOffset()).toBe(1)
      expect(s.getEffectiveSelectionRange()).toEqual([1, 11])
    })
  })

  describe('arrow ops read the selection, not a caret that a mouse drag desynced', () => {
    // Reproduce the reported bug's STATE: a within-line L→R mouse drag leaves the
    // visible selection + anchor correct, but the per-line caret (cursorPosition)
    // stuck at the selection START (the native textarea reports its start).
    const draggedLR = (): EditorState => {
      const s = stateOf('aaaaaaaa') // single line, 8 chars
      s.selectionAnchor = 2
      s.selection = { start: 2, end: 6 }
      s.lines[0]!.cursorPosition = 2 // desynced: caret at the start, not the end
      return s
    }

    it('selectionMovingEnd is the right edge despite the desynced caret', () => {
      const s = draggedLR()
      expect(s.getCursorGlobalOffset()).toBe(2) // caret desynced to the start
      expect(s.selectionMovingEnd()).toBe(6) // but the moving end is the right edge
    })

    it('shift+Right GROWS from the right edge (not shrink-to-one-char)', () => {
      const s = draggedLR()
      s.extendSelectionTo(s.selectionMovingEnd() + 1) // what shift+Right now does
      expect(s.getEffectiveSelectionRange()).toEqual([2, 7])
    })

    it('plain Right collapses the caret to the selection END', () => {
      const s = draggedLR()
      const ctrl = new EditorController(s)
      const [, selEnd] = s.getEffectiveSelectionRange()
      ctrl.setCursorFromGlobalOffset(selEnd) // what plain Right now does
      expect(s.hasSelection).toBe(false)
      expect(s.getCursorGlobalOffset()).toBe(6) // end, not the desynced start
    })

    it('R→L drag: moving end is the left edge', () => {
      const s = stateOf('aaaaaaaa')
      s.selectionAnchor = 6
      s.selection = { start: 2, end: 6 }
      s.lines[0]!.cursorPosition = 6
      expect(s.selectionMovingEnd()).toBe(2)
      s.extendSelectionTo(s.selectionMovingEnd() - 1) // shift+Left grows left
      expect(s.getEffectiveSelectionRange()).toEqual([1, 6])
    })
  })

  describe('text drag-select leaves the caret on the mouse-end side', () => {
    // Mirror the drag path: mousedown sets selectionAnchor, mousemove extendSelectionTo.
    it('L→R drag: caret on the right, shift+Right grows right', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectionAnchor = 2 // mousedown at offset 2
      s.extendSelectionTo(8) // dragged right to offset 8
      expect(s.selectionAnchor).toBe(2)
      expect(s.getCursorGlobalOffset()).toBe(8)
      s.extendSelectionTo(s.getCursorGlobalOffset() + 1) // shift+Right
      expect(s.getEffectiveSelectionRange()).toEqual([2, 9])
    })

    it('R→L drag: caret on the left, shift+Left grows left', () => {
      const s = stateOf('aaa\nbbb\nccc')
      s.selectionAnchor = 8 // mousedown at offset 8
      s.extendSelectionTo(2) // dragged left to offset 2
      expect(s.selectionAnchor).toBe(8)
      expect(s.getCursorGlobalOffset()).toBe(2)
      s.extendSelectionTo(s.getCursorGlobalOffset() - 1) // shift+Left
      expect(s.getEffectiveSelectionRange()).toEqual([1, 8])
    })
  })
})
