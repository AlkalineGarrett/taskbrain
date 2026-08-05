import { describe, it, expect, vi } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { tabDepth } from '../../editor/deriveParentBranchIds'
import { getIndentLevel } from '../../editor/IndentationUtils'

Object.defineProperty(navigator, 'clipboard', {
  value: { writeText: vi.fn().mockResolvedValue(undefined) },
  writable: true,
  configurable: true,
})

/**
 * Controller-level undo/redo coverage, driven from a freshly-LOADED editor — the
 * layer the isolated UndoManager tests never exercise (they manually arm
 * beginEditingLine, so they can't catch a mutation path that forgets to). Every
 * recent undo regression lived exactly here. Mirror of Android EditorControllerUndoTest.
 *
 * `loaded()` replicates the production load path (useEditor.populateEditor:
 * setBaseline then beginEditingLine).
 */
function loaded(...texts: string[]): { controller: EditorController; state: EditorState } {
  const state = new EditorState()
  state.lines = texts.map((t) => new LineState(t))
  // Post-flip, outline depth is structural (parentBranchId), which needs head ids
  // to point at. Seed branchIds and derive parents from the fixture's leading
  // tabs so canIndent/canUnindent see a real tree.
  state.lines.forEach((l, i) => { if (l.branchIds.length === 0) l.branchIds = [`seed${i}`] })
  state.reassignParentsFromDepths(state.lines.map((l) => tabDepth(l.text)))
  state.lines.forEach((l) => l.updateFull(l.text.replace(/^\t+/, ''), 0))
  state.focusedLineIndex = 0
  const controller = new EditorController(state)
  const focused = state.lines[state.focusedLineIndex]!
  controller.undoManager.setBaseline(state.lines, state.focusedLineIndex)
  controller.undoManager.beginEditingLine(state.lines, state.focusedLineIndex, focused.effectiveId)
  return { controller, state }
}

const typeAtEnd = (controller: EditorController, state: EditorState, ch: string) => {
  const line = state.lines[state.focusedLineIndex]!
  controller.updateLineContent(line.effectiveId, line.text + ch, line.text.length + ch.length)
}

// Select a whole line by index via character offsets (web's setSelection is char-based).
const selectLine = (state: EditorState, lineIndex: number) => {
  let start = 0
  for (let i = 0; i < lineIndex; i++) start += state.lines[i]!.text.length + 1 // +1 for '\n'
  state.setSelection(start, start + state.lines[lineIndex]!.text.length)
}

describe('EditorController undo — from a loaded editor', () => {
  it('canUndo is false immediately after load', () => {
    const { controller } = loaded('hello')
    expect(controller.undoManager.canUndo).toBe(false)
  })

  it('first content edit after load lights up canUndo', () => {
    const { controller, state } = loaded('hello')
    typeAtEnd(controller, state, '!')
    expect(controller.undoManager.canUndo).toBe(true)
  })

  it('split lights up canUndo before any further typing', () => {
    const { controller, state } = loaded('hello world')
    state.lines[0]!.cursorPosition = 5
    controller.splitLine(state.lines[0]!.effectiveId)
    expect(controller.undoManager.canUndo).toBe(true)
  })

  it('indent lights up canUndo immediately', () => {
    // 'B' indents under its previous sibling 'A'. Post-flip, indent moves depth
    // into parentBranchId — no tab in text — so assert the structural level rose.
    const { controller, state } = loaded('root', 'A', 'B')
    selectLine(state, 2)
    controller.indent()
    expect(getIndentLevel(state.lines, 2)).toBe(1)
    expect(controller.undoManager.canUndo).toBe(true)
  })

  it('unindent lights up canUndo immediately', () => {
    // 'B' starts nested under top-level 'A' (depth from the seeded tab); unindent
    // drops it to top-level.
    const { controller, state } = loaded('root', 'A', '\tB')
    expect(getIndentLevel(state.lines, 2)).toBe(1)
    selectLine(state, 2)
    controller.unindent()
    expect(getIndentLevel(state.lines, 2)).toBe(0)
    expect(controller.undoManager.canUndo).toBe(true)
  })

  it('typing right after a paste is captured as its own undo step', () => {
    const { controller, state } = loaded('hello')
    controller.paste('X')
    expect(controller.undoManager.canUndo).toBe(true)
    const afterPaste = state.lines.map((l) => l.text).join('\n')
    typeAtEnd(controller, state, 'Y')
    controller.undo()
    expect(state.lines.map((l) => l.text).join('\n')).toBe(afterPaste)
  })
})
