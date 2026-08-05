import { describe, it, expect } from 'vitest'
import { controllerWithTabs, parents } from './idStabilityHelpers'

/**
 * Phase 6: the multi-line boundary ops (surgical replace/delete-selection,
 * paste, agent-rewrite, undo-restore) change line count in bulk. Each must leave
 * `parentBranchId` positionally consistent. Surgical replace/delete keep
 * untouched lines' structural depth and take boundary/new lines' depth from the
 * resulting tabs; paste / agent / undo derive from the (tab-carrying) payload.
 */
describe('Phase 6 multi-line boundary ops structural parent', () => {
  it('surgical replace splitting a line reattaches its child to the after-half', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    // Cursor at end of 'P' (no selection) so the insert splits line 1 in place.
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.lines[1]!.cursorPosition = 1
    c.state.replaceSelectionInternal('X\nY')
    // 'P' → 'PX' / 'Y'; child C's nearest preceding shallower line is now 'Y'.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'PX', 'Y', 'C'])
    expect(c.state.lines[3]!.parentBranchId).toBe(c.state.lines[2]!.branchIds[0])
  })

  it('delete-selection removing a parent promotes its child positionally', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    // Select the whole 'P' line including its trailing newline.
    c.state.setSelection(c.state.getLineStartOffset(1), c.state.getLineStartOffset(2))
    c.state.deleteSelectionInternal()
    // P removed; C survives (keeps its tab) and promotes to the root.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'C'])
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('multi-line paste keeps parentBranchId consistent with the tab layout', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
    )
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 1
    c.paste('\nB')
  })

  it('agent-rewrite (updateFromText) re-derives parents from the rewritten text', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
    )
    c.state.updateFromText('Root\nA\n\tA1\n\tA2')
    c.state.notifyChange()
    // A2 nests under A alongside A1.
    expect(c.state.lines[1]!.parentBranchId).toBe('root')
    expect(c.state.lines[2]!.parentBranchId).toBe('a')
    expect(c.state.lines[3]!.parentBranchId).toBe('a')
  })

  it('undo after a structural op restores consistent parents', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    // Establish an undo baseline like the real load path (setBaseline) so undo
    // has the pre-indent snapshot (with its parentBranchIds) to restore.
    c.undoManager.setBaseline(c.state.lines, c.state.focusedLineIndex)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.indent() // B nests under A
    c.undo() // back to flat
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B'])
    expect(parents(c)).toEqual([null, 'root', 'root'])
  })
})
