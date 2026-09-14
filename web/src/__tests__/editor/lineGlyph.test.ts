import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { LINE_PREFIXES } from '../../editor/LinePrefixes'

describe('glyph switching', () => {
  for (const from of [...LINE_PREFIXES, '']) for (const to of [...LINE_PREFIXES, '']) {
    it(`switches ${from || 'plain'} to ${to || 'plain'} preserving content and identity`, () => {
      const state = new EditorState()
      const line = new LineState(from + '日本語 task', from.length + 2, ['branch'])
      line.parentBranchId = 'parent'
      state.lines = [line]
      const controller = new EditorController(state)
      controller.setLineGlyph(line.effectiveId, to)
      expect(line.text).toBe(to + '日本語 task')
      expect(line.cursorPosition).toBe(to.length + 2)
      expect(line.branchIds).toEqual(['branch'])
      expect(line.parentBranchId).toBe('parent')
      const snapshot = controller.undo()
      if (from === to) expect(snapshot).toBeNull()
      else expect(state.lines[0]!.text).toBe(from + '日本語 task')
    })
  }
  it('defers recurrence consequences until save when choosing checked', () => {
    const state = new EditorState()
    state.lines = [new LineState('• Ping {recur(after: "1m")}', undefined, ['task'])]
    const controller = new EditorController(state)
    controller.setLineGlyph(state.lines[0]!.effectiveId, '☑ ', 0, 'UTC')
    expect(controller.reconcileOnLoad(59_999, 'UTC')).toHaveLength(0)
    expect(controller.reconcileOnLoad(60_000, 'UTC')).toHaveLength(0)
    controller.prepareForSave(0, 'UTC')
    expect(controller.state.historyChanges.size).toBe(1)
  })
  it('closes and reopens implied descendants without changing explicit completions', () => {
    const state = new EditorState()
    state.lines = ['Note', '☐ Parent', '☐ Child', '☑ Explicit'].map((t,i) => new LineState(t, undefined, [`id${i}`]))
    state.lines[1]!.parentBranchId = 'id0'
    state.lines[2]!.parentBranchId = 'id1'
    state.lines[3]!.parentBranchId = 'id1'
    const controller = new EditorController(state)
    controller.setLineGlyph('id1', '⊘ ')
    expect(state.lines.map(l => l.text)).toEqual(['Note', '⊘ Parent', '▣ Child', '☑ Explicit'])
    controller.setLineGlyph('id1', '• ')
    expect(state.lines.map(l => l.text)).toEqual(['Note', '• Parent', '☐ Child', '☑ Explicit'])
  })
})
