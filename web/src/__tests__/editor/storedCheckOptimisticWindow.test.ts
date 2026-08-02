import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { noteStore } from '../../data/NoteStore'
import { structuralMismatchStore } from '../../data/StructuralMismatchStore'
import { setStructuralParentOracleLogging } from '../../editor/deriveParentBranchIds'
import { branch } from '../factories'

/**
 * Regression for the ~1s transient STORED false positive observed on device
 * (2026-08-02, note UkqmojmuQ9r0U4Ut321C): an unindent's optimistic editor lines
 * were compared against the not-yet-synced stored `parentId`, recording a drift
 * that healed one second later when the save echoed.
 *
 * The fix: `verifyStoredHierarchyAgainstTabs` compares the two STORED
 * representations (children-tree via `reconstructLinesFromCache` vs each branch's
 * stored `parentId`) — both from settled raw branches — and ignores the editor's
 * live lines. These tests drive the check through `initFromNoteLines` with live
 * lines that diverge from the store.
 */
describe('stored-check ignores optimistic editor lines', () => {
  beforeEach(() => {
    localStorage.clear()
    structuralMismatchStore.clear()
    setStructuralParentOracleLogging(true)
    vi.spyOn(noteStore, 'isLoaded').mockReturnValue(true)
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })
  afterEach(() => {
    vi.restoreAllMocks()
    structuralMismatchStore.clear()
    setStructuralParentOracleLogging(false)
  })

  it('does NOT record when the editor is ahead of an unsynced store (the transient window)', () => {
    // Stored tree: F ('f') is nested under X ('x'); consistent by construction.
    noteStore.applyFullPullForTest([
      branch({ id: 'root', selfLine: 'R', children: ['x'] }),
      branch({ id: 'x', selfLine: 'X', parentId: 'root', rootId: 'root', children: ['f'] }),
      branch({ id: 'f', selfLine: 'F', parentId: 'x', rootId: 'root', children: [] }),
    ])

    // Editor lines reflect an OPTIMISTIC unindent of F to top-level (no tab) —
    // the save hasn't synced, so the store still nests F under X.
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'R', branchIds: ['root'] },
      { text: 'X', branchIds: ['x'] },
      { text: 'F', branchIds: ['f'] }, // no tab: diverges from the stored tree
    ])

    // Old behavior compared these live lines (F→root) against stored parentId
    // (F→x) and recorded a false positive. The fix sources from the cache.
    expect(structuralMismatchStore.distinctCount).toBe(0)
  })

  it('STILL records the genuine empty-line-parent gap (a real flip blocker)', () => {
    // Stored tree parents C directly onto an EMPTY branch e. Reconstruction is
    // parentId-authoritative, so it places C under e (one tab). But the tab
    // derivation refuses to make an empty line a parent, so it reattaches C to
    // root — a disagreement flipping the readers would resolve by MOVING C.
    noteStore.applyFullPullForTest([
      branch({ id: 'root', selfLine: 'R', children: ['e'] }),
      branch({ id: 'e', selfLine: '', parentId: 'root', rootId: 'root', children: ['c'] }),
      branch({ id: 'c', selfLine: 'C', parentId: 'e', rootId: 'root', children: [] }),
    ])

    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'R', branchIds: ['root'] },
      { text: '', branchIds: ['e'] },
      { text: '\tC', branchIds: ['c'] },
    ])

    expect(structuralMismatchStore.distinctCount).toBe(1)
    const rec = structuralMismatchStore.getAll()[0]!
    expect(rec.source).toBe('stored')
  })
})
