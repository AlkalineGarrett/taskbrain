import { describe, it, expect, vi, beforeEach } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { resolveBranchIds } from '../../editor/resolveBranchIds'
import { allocateBranchId } from '../../data/BranchId'
import { isAllocatedBranchId } from '../support/branchId'
import { matchLinesToIds } from '../../data/NoteRepository'
import type { NoteLine } from '../../data/Note'
import { controllerWith, snapshotIds, expectStrictlyPreserved } from './idStabilityHelpers'

/**
 * Regression tests for past line-identity incidents recorded in memories.
 * Each test re-creates the original failure mode and asserts the fix is
 * still in place. If any of these break, the incident has regressed.
 *
 * - `feedback_save_after_switch_gate` (14 days at audit time):
 *   Save round-trip replaced ids by **position** rather than **sentinel match**,
 *   so a mid-save line insert/delete/reorder shifted ids to the wrong lines.
 *   Fix: id replacement matches by sentinel id, not position.
 *
 * - `project_inline_edit_stale_content` (36 days at audit time):
 *   When an inline edit session was rebuilt to apply external content
 *   changes, the focused line's IME InputConnection remained bound to the
 *   stale EditorState, rendering its stale buffer. Fix: update content in
 *   place via `initFromNoteLines(preserveCursor=true)` rather than session
 *   recreation. Also: `launchInlineSave` must call `endInlineEditSession()`
 *   on success, not just failure.
 */

describe('regression: feedback_save_after_switch_gate (id-match-by-sentinel-not-position)', () => {
  it('resolveBranchIds matches duplicate ids by id (longest-content-wins), not by position', () => {
    // Two lines start with the same id (e.g., one was just split from the
    // other; both transitorily claim the original noteId). resolveBranchIds
    // must use id-based matching with longest-content-wins arbitration. The
    // pre-fix bug would have used positional fallback, which would either
    // alias them or assign by position alone.
    const contentLines = ['shortcut', 'much longer content that wins']
    const lineBranchIds = [['shared_real_id'], ['shared_real_id']]
    const result = resolveBranchIds(contentLines, lineBranchIds)
    // Longer content wins the real id.
    expect(result[1]!.branchId).toBe('shared_real_id')
    // Loser gets a fresh `split` sentinel — not a positional reassignment.
    expect(isAllocatedBranchId(result[0]!.branchId)).toBe(true)
  })

  it('resolveBranchIds leaves position-based assignment alone; loser is a fresh sentinel', () => {
    // Even if lineBranchIds[i] is empty/null on one line, no positional
    // fallback is used: that line just gets a fresh sentinel.
    const result = resolveBranchIds(
      ['a', 'b', 'c'],
      [['real_a'], [], ['real_c']],
    )
    expect(result[0]!.branchId).toBe('real_a')
    expect(result[2]!.branchId).toBe('real_c')
    // Middle line had no id; resolveBranchIds gives it a `split` sentinel.
    expect(isAllocatedBranchId(result[1]!.branchId)).toBe(true)
  })

  it('sentinel replacement uses sentinel id, not array index', () => {
    // Simulate the pre-save state: line at index 1 has a sentinel; line at
    // index 0 has the real id. The post-save apply must use the sentinel id
    // as the key, so even if more lines are inserted before applyResult
    // runs, the mapping still goes to the correct line.
    const sentinelId = allocateBranchId()
    const contentLines = ['parent line', 'new line']
    const lineBranchIds = [['parent_real'], [sentinelId]]
    const result = resolveBranchIds(contentLines, lineBranchIds)
    expect(result[1]!.branchId).toBe(sentinelId)
    // Pre-fix: this would have been clobbered to a positional default.
    // Post-fix: the sentinel passes through verbatim.
  })
})

describe('regression: project_inline_edit_stale_content (in-place content update)', () => {
  it('initFromNoteLines preserves head ids on every line', () => {
    // The fix for IME orphaning was to update content **in place** via
    // initFromNoteLines on the EXISTING EditorState rather than constructing
    // a new one. This test verifies initFromNoteLines preserves the head id
    // contract — the head id from the input is what ends up on the line.
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'parent', branchIds: ['parent_real'] },
      { text: 'child A', branchIds: ['child_a_real'] },
      { text: 'child B', branchIds: ['child_b_real'] },
    ])
    expect(state.lines[0]!.branchIds[0]).toBe('parent_real')
    expect(state.lines[1]!.branchIds[0]).toBe('child_a_real')
    expect(state.lines[2]!.branchIds[0]).toBe('child_b_real')
  })

  it('initFromNoteLines with preserveCursor=true keeps cursor on the right line by noteId', () => {
    // The fix preserves cursor by noteId (stable across reorders), not by
    // index (would jump if lines were inserted/deleted in the reload).
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'parent', branchIds: ['parent_real'] },
      { text: 'a', branchIds: ['a_real'] },
      { text: 'b', branchIds: ['b_real'] },
    ])
    state.focusedLineIndex = 2
    state.lines[2]!.updateFull('b', 1) // cursor inside "b"

    // External change inserts a new sibling between parent and a; the
    // focused line ('b') moves from index 2 to index 3.
    state.initFromNoteLines(
      [
        { text: 'parent', branchIds: ['parent_real'] },
        { text: 'new sibling', branchIds: ['new_sib_real'] },
        { text: 'a', branchIds: ['a_real'] },
        { text: 'b', branchIds: ['b_real'] },
      ],
      true,
    )
    // Cursor follows 'b' by noteId, not by old index 2.
    expect(state.focusedLineIndex).toBe(3)
    expect(state.lines[3]!.branchIds[0]).toBe('b_real')
  })

  it('the inline-edit reload path preserves all real ids when content has not changed', () => {
    // This is the load roundtrip the inline-edit reload uses. Any id loss
    // here would manifest as a "disappearing line" symptom from the
    // original incident.
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'child A', branchIds: ['a_id'] },
      { text: 'child B', branchIds: ['b_id'] },
    )
    const before = snapshotIds(c.state)
    // Simulate an external echo arriving with identical content.
    c.state.initFromNoteLines(
      [
        { text: 'parent', branchIds: ['parent_id'] },
        { text: 'child A', branchIds: ['a_id'] },
        { text: 'child B', branchIds: ['b_id'] },
      ],
      true,
    )
    const after = snapshotIds(c.state)
    expectStrictlyPreserved(before, after, 'inline-edit external-echo reload')
  })
})

describe('regression: matchLinesToIds does not alias a sentinel to an existing line with identical content', () => {
  beforeEach(() => {
    vi.spyOn(console, 'warn').mockImplementation(() => {})
  })

  // Cross-check against NoteRepositoryTest's :330 invariant. matchLinesToIds
  // must not let a new line with a sentinel inherit an existing sibling's
  // real id just because the content matches — that would silently merge
  // two distinct lines into one Firestore doc.
  it('sentinel-tagged new line does not alias an existing sibling with matching content', () => {
    // The first-line forced override doesn't apply here because we look at
    // index 1+.
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tDuplicate', branchId: 'dup_id' },
    ]
    // Editor passes a sentinel for the new line at index 2; same content as
    // existing[1]. matchLinesToIds Phase 0 skips sentinels. Phase 1 sees
    // 'dup_id' already consumed by existing[1] for index 1, so it doesn't
    // alias to index 2. Phase 3 positional doesn't apply because index 2 >
    // existing.length. Result: new line gets a fresh sentinel.
    const editorNoteIds = [null, null, allocateBranchId()]
    const result = matchLinesToIds(
      'root_id',
      existing,
      ['Root', '\tDuplicate', '\tDuplicate'],
      editorNoteIds,
    )
    expect(result[0]!.branchId).toBe('root_id')
    expect(result[1]!.branchId).toBe('dup_id')
    // The KEY assertion: result[2] is a sentinel, NOT dup_id.
    expect(result[2]!.branchId).not.toBe('dup_id')
    expect(isAllocatedBranchId(result[2]!.branchId)).toBe(true)
  })
})
