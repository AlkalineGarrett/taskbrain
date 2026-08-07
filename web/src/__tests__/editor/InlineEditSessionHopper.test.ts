import { describe, it, expect } from 'vitest'
import { InlineEditSession } from '@/editor/InlineEditSession'
import type { NoteLine } from '@/data/Note'
import { hopperVisibleBranchIds } from '@/data/HopperSelection'

/**
 * Editor-authoritative hopper window (deferred fix (A) — the local-first
 * principle), with the correct advance timing: the window is FROZEN while the user
 * checks items and only ADVANCES at save. So checking a line keeps it visible in
 * place (a spurious check is trivially undone before save) and does NOT pop the
 * next unchecked item in; on save the checked items drop and the next rise, in one
 * transition with no save → store → directive re-eval round-trip.
 */

/** Tasks with four unchecked direct children A,B,C,D (real backing ids). */
function backing(): NoteLine[] {
  return [
    { content: 'Tasks', branchId: 'n1', parentBranchId: null },
    { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
    { content: '☐ B', branchId: 'b', parentBranchId: 'n1' },
    { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
    { content: '☐ D', branchId: 'd', parentBranchId: 'n1' },
  ]
}

/** Wire onTextChange as ViewDirectiveRenderer does — updateHiddenIndices, which
 *  does NOT recompute the window (it's frozen until save). */
function hopperSession(lines: NoteLine[], n: number): InlineEditSession {
  const session = new InlineEditSession('n1', lines, hopperVisibleBranchIds(lines, n))
  session.editorState.onTextChange = () => session.updateHiddenIndices()
  return session
}

/** Simulate a save: sort completed to the bottom, then advance the window — the
 *  exact sequence in useSaveCoordinator.saveAll. */
function save(session: InlineEditSession): void {
  session.controller.sortCompletedToBottom()
  session.recomputeHopperVisibleIds()
  session.updateHiddenIndices()
}

describe('InlineEditSession — hopper window (frozen until save)', () => {
  it('seeds the visible window to the first N unchecked children', () => {
    const session = hopperSession(backing(), 2)
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b']))
    expect([...session.controller.hiddenIndices].sort()).toEqual([3, 4]) // C, D hidden
  })

  it('checking a visible item does NOT advance the window or pop the next item in', () => {
    const session = hopperSession(backing(), 2)
    session.controller.toggleCheckboxOnLine('a')
    // Window unchanged; A (index 1) is still in it → still VISIBLE, not hidden; D
    // has NOT popped in (still hidden at index 4).
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b']))
    expect(session.controller.hiddenIndices.has(1)).toBe(false) // A visible
    expect([...session.controller.hiddenIndices].sort()).toEqual([3, 4])
  })

  it('save advances the window — checked item drops, next unchecked rises', () => {
    const session = hopperSession(backing(), 2)
    session.controller.toggleCheckboxOnLine('a')
    save(session)
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'b', 'c']))
  })

  it('advances even when the checked item is the last one (no-op reorder edge)', () => {
    // 3 children, N=3 → all visible. Checking C (the globally-last child) does not
    // reorder, so the explicit recompute — not sortCompletedToBottom's change
    // event — is what drops it.
    const threeChildren: NoteLine[] = [
      { content: 'Tasks', branchId: 'n1', parentBranchId: null },
      { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      { content: '☐ B', branchId: 'b', parentBranchId: 'n1' },
      { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
    ]
    const session = hopperSession(threeChildren, 3)
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b', 'c']))
    session.controller.toggleCheckboxOnLine('c')
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b', 'c'])) // frozen
    save(session)
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b'])) // C dropped
  })

  it('multiple checks before a single save all drop together, next ones rise', () => {
    const session = hopperSession(backing(), 2)
    session.controller.toggleCheckboxOnLine('a')
    session.controller.toggleCheckboxOnLine('b')
    // Both held; window still shows A, B (frozen).
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b']))
    save(session)
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'c', 'd']))
  })

  it('unchecking before save leaves the frozen window intact', () => {
    const session = hopperSession(backing(), 2)
    session.controller.toggleCheckboxOnLine('a') // check
    session.controller.toggleCheckboxOnLine('a') // undo
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b']))
    save(session)
    // Nothing was actually completed, so the window is unchanged after save too.
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'b']))
  })
})
