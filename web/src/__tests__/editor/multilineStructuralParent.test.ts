import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import {
  setStructuralParentOracle,
  deriveParentBranchIds,
} from '../../editor/deriveParentBranchIds'

/**
 * Phase 6: the multi-line boundary ops (surgical replace/delete-selection,
 * paste, agent-rewrite, undo-restore) change line count in bulk. Each must leave
 * `parentBranchId` positionally consistent. Surgical replace/delete keep
 * untouched lines' structural depth and take boundary/new lines' depth from the
 * resulting tabs; paste / agent / undo derive from the (tab-carrying) payload.
 * The oracle is enabled so `notifyChange` throws on any drift.
 */
function parents(c: ReturnType<typeof controllerWith>): (string | null)[] {
  return c.state.lines.map((l) => l.parentBranchId)
}

describe('Phase 6 multi-line boundary ops structural parent', () => {
  afterEach(() => setStructuralParentOracle(false))

  it('surgical replace splitting a line reattaches its child to the after-half', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    setStructuralParentOracle(true)
    // Cursor at end of 'P' (no selection) so the insert splits line 1 in place.
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.lines[1]!.cursorPosition = 1
    c.state.replaceSelectionInternal('X\nY')
    // 'P' → 'PX' / 'Y'; child C's nearest preceding shallower line is now 'Y'.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'PX', 'Y', '\tC'])
    expect(c.state.lines[3]!.parentBranchId).toBe(c.state.lines[2]!.branchIds[0])
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
  })

  it('delete-selection removing a parent promotes its child positionally', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'P', branchIds: ['p'] },
      { text: '\tC', branchIds: ['c'] },
    )
    setStructuralParentOracle(true)
    // Select the whole 'P' line including its trailing newline.
    c.state.setSelection(c.state.getLineStartOffset(1), c.state.getLineStartOffset(2))
    c.state.deleteSelectionInternal()
    // P removed; C survives (keeps its tab) and promotes to the root.
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', '\tC'])
    expect(parents(c)).toEqual([null, 'root'])
  })

  it('multi-line paste keeps parentBranchId consistent with the tab layout', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 1
    c.state.lines[1]!.cursorPosition = 1
    c.paste('\nB')
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
  })

  it('agent-rewrite (updateFromText) re-derives parents from the rewritten text', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
    )
    setStructuralParentOracle(true)
    c.state.updateFromText('Root\nA\n\tA1\n\tA2')
    c.state.notifyChange()
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
    // A2 nests under A alongside A1.
    expect(c.state.lines[1]!.parentBranchId).toBe('root')
    expect(c.state.lines[2]!.parentBranchId).toBe('a')
    expect(c.state.lines[3]!.parentBranchId).toBe('a')
  })

  it('undo after a structural op restores consistent parents', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    setStructuralParentOracle(true)
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.indent() // B nests under A
    c.undo() // back to flat
    expect(c.state.lines.map((l) => l.text)).toEqual(['Root', 'A', 'B'])
    expect(parents(c)).toEqual([null, 'root', 'root'])
    expect(parents(c)).toEqual(deriveParentBranchIds(c.state.lines))
  })
})
