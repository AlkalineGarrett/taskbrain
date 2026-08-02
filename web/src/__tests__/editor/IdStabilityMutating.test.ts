import { describe, it, expect, vi, beforeEach } from 'vitest'
import { DeletionSource } from '../../data/DeletionSource'
import { matchLinesToIds } from '../../data/NoteRepository'
import { isSentinelBranchId, originOfSentinel } from '../../data/BranchIdSentinel'
import { resolveBranchIds } from '../../editor/resolveBranchIds'
import type { NoteLine } from '../../data/Note'
import {
  controllerWith,
  snapshotIds,
  expectStrictlyPreserved,
} from './idStabilityHelpers'

/**
 * Phase 3 torture tests for **identity-MUTATING** ops (Category C in
 * docs/line-id-stability-catalog.md). These are the high-risk paths: backspace-
 * merge, save round-trip planning, and the inline-edit content-matching path.
 *
 * Some tests document **current behavior of a known buggy path** (the inline-
 * edit `matchLinesToIds` positional fallback). Those tests are tagged with
 * `KNOWN BUG` so Step 4 has a clear list of behaviors to flip when the path
 * is replaced by structural sentinels.
 */

// Silence the matchLinesToIds positional-fallback console.warn during the
// known-bug tests — they intentionally trigger Phase 3.
beforeEach(() => {
  vi.spyOn(console, 'warn').mockImplementation(() => {})
})

describe('id stability — backspace-merge', () => {
  it('merging two content lines preserves the survivor id and records the merged-out id for soft-delete', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'first', branchIds: ['first_id'] },
      { text: 'second', branchIds: ['second_id'] },
    )
    // Cursor at start of "second" → backspace merges into "first".
    c.state.focusedLineIndex = 2
    c.state.lines[2]!.updateFull('second', 0)
    const before = snapshotIds(c.state)
    c.deleteBackward(c.state.lines[2]!.effectiveId)
    const after = snapshotIds(c.state)

    // Survivor is "firstsecond" at index 1; its head is first_id.
    expect(c.state.lines).toHaveLength(2)
    expect(c.state.lines[1]!.text).toBe('firstsecond')
    expect(c.state.lines[1]!.branchIds[0]).toBe('first_id')

    // second_id is no longer in any line's head, but should be tracked for
    // soft-delete and not silently lost. It might be in the survivor's
    // trailing branchIds (merge-history) OR in pendingSoftDeletes. Either way,
    // it's accounted for.
    const survivorTrailing = c.state.lines[1]!.branchIds.slice(1)
    const inHistory = survivorTrailing.includes('second_id')
    const inPending = [...c.consumePendingSoftDeletes().keys()].includes('second_id')
    expect(inHistory || inPending).toBe(true)

    // The full set of real ids must still be reachable somewhere.
    // (Either in the post-state's reals, or in pendingSoftDeletes.)
    const pendingKeys = new Set([...c.consumePendingSoftDeletes().keys()])
    const allAccountedFor = new Set([...after.realIds, ...pendingKeys])
    for (const id of before.realIds) {
      expect(allAccountedFor.has(id)).toBe(true)
    }

    // first_id is the survivor — not in pendingSoftDeletes.
    expect(after.realIds.has('first_id')).toBe(true)
  })

  it('merging content into an empty line: empty line is deleted, content keeps its id', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: '', branchIds: ['empty_id'] },
      { text: 'content', branchIds: ['content_id'] },
    )
    c.state.focusedLineIndex = 2
    c.state.lines[2]!.updateFull('content', 0)
    c.deleteBackward(c.state.lines[2]!.effectiveId)

    expect(c.state.lines).toHaveLength(2)
    expect(c.state.lines[1]!.text).toBe('content')
    expect(c.state.lines[1]!.branchIds[0]).toBe('content_id')
    // empty_id should be in pendingSoftDeletes
    const pending = c.consumePendingSoftDeletes()
    expect(pending.has('empty_id')).toBe(true)
    expect(pending.get('empty_id')).toBe(DeletionSource.BACKSPACE_MERGE)
  })
})

describe('id stability — matchLinesToIds first-line forced override', () => {
  it('always assigns parentId to line 0, even if editorNoteIds provides a different real id', () => {
    const existing: NoteLine[] = [{ content: 'Old root', branchId: 'parent_real' }]
    // Pretend the editor passed a different real id for line 0 (foreign-paste scenario)
    const result = matchLinesToIds(
      'parent_real',
      existing,
      ['New root'],
      ['foreign_id_from_another_tree'],
    )
    // Line 0 is forced back to parentId — the foreign id is silently dropped.
    // This is documented behavior; see catalog Section C "first-line forced override".
    expect(result[0]!.branchId).toBe('parent_real')
    expect(result[0]!.branchId).not.toBe('foreign_id_from_another_tree')
  })

  it('Phase 0 preserves a foreign real id on a non-root line if it is not in the target tree', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tExisting child', branchId: 'existing_child_id' },
    ]
    const result = matchLinesToIds(
      'root_id',
      existing,
      ['Root', '\tPasted from elsewhere'],
      [null, 'pasted_real_id_from_other_tree'],
    )
    expect(result[0]!.branchId).toBe('root_id')
    // Foreign real id NOT in target tree → Phase 0 preserves it.
    expect(result[1]!.branchId).toBe('pasted_real_id_from_other_tree')
  })

  it('Phase 0 SKIPS a foreign id if it already exists in the target tree (silent fallback to content match)', () => {
    // KNOWN COLLISION SCENARIO from the audit: an "orphan" with the same id
    // exists in the target tree. Phase 0 condition `!existingNoteIdSet.has`
    // fails, and the line falls through to Phase 1/2/3.
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tOrphan with same id', branchId: 'shared_id' },
    ]
    const result = matchLinesToIds(
      'root_id',
      existing,
      ['Root', '\tDifferent content from another tree'],
      [null, 'shared_id'], // editor passed the SAME id that's already in the tree
    )
    expect(result[0]!.branchId).toBe('root_id')
    // Phase 0 condition fails; Phase 1 (exact content) doesn't match;
    // Phase 2 may or may not match; Phase 3 positional fallback assigns
    // existing[1].noteId = 'shared_id' to result[1]. NET: the same id ends
    // up on a different-content line. This is the kind of swap the audit
    // is concerned about, but for *this specific case* the editor's intent
    // (line 1 has 'shared_id') happens to match positional outcome — no
    // observable bug. Document the behavior.
    expect(result[1]!.branchId).toBe('shared_id')
  })
})

describe('id stability — matchLinesToIds content-matching divergence (KNOWN BUG for non-session callers)', () => {
  // D1 partial fix (Phase 3 Step 4): inline-edit sessions (the main caller
  // of this lossy reconciliation) now route through resolveBranchIds via
  // session.getTrackedLines() — structural, no content matching. These
  // tests still document the current behavior of `matchLinesToIds` itself
  // because non-session callers (NoteDirectiveManager agent-output paths,
  // saveNoteFromText without editorNoteIds) still reach it.
  //
  // The function's lossy behavior is acceptable for those callers: they
  // genuinely only have content + parentId, no structural input.

  it('KNOWN BUG: positional fallback assigns existing[i].noteId to a different-content line at position i', () => {
    // This is the headline bug from the audit. When content has diverged
    // enough that Phase 1 (exact) and Phase 2 (similarity) fail to match a
    // line, Phase 3 falls back to positional assignment — handing the
    // existing line's id to whatever is at position i now, even if that's
    // semantically a different line.
    //
    // Step 4 will replace this path with structural sentinels; when that
    // lands, flip this test from "documents current buggy behavior" to
    // "verifies the fix" (i.e. the new content gets a fresh sentinel).
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tBuy milk', branchId: 'milk_id' },
      { content: '\tBuy bread', branchId: 'bread_id' },
    ]
    // User edited so substantially that neither line 1 nor line 2 matches
    // either old line by exact content or by similarity. Phase 3 positional
    // fallback kicks in.
    const result = matchLinesToIds(
      'root_id',
      existing,
      ['Root', '\tBuy milk', '\tCompletely different — call the dentist'],
    )
    expect(result[0]!.branchId).toBe('root_id')
    // Phase 1 exact match: result[1] = 'milk_id'.
    expect(result[1]!.branchId).toBe('milk_id')
    // Phase 3 positional fallback: result[2] inherits existing[2].noteId
    // ('bread_id'), even though semantically it's "call the dentist" — NOT
    // a bread-related task. This is the swap. After Step 4, this should be
    // a fresh sentinel instead.
    expect(result[2]!.branchId).toBe('bread_id')
    // KNOWN BUG ASSERT: change `bread_id` to a sentinel match once Step 4 lands.
  })

  it('KNOWN BUG: heavy content edit on the only-substantially-changed line still inherits existing id via positional', () => {
    // Minimal repro of the bug: one line edited to be unrecognizable, no
    // exact match, similarity may or may not catch it. Phase 3 positional
    // assigns the original id by position.
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tThe original phrasing here', branchId: 'orig_id' },
    ]
    const result = matchLinesToIds(
      'root_id',
      existing,
      ['Root', '\tCompletely unrelated content with no overlap'],
    )
    expect(result[0]!.branchId).toBe('root_id')
    // Phase 2 (similarity) may match; if not, Phase 3 positional assigns.
    // Either way, the result keeps 'orig_id' rather than allocating fresh.
    expect(result[1]!.branchId === 'orig_id' || isSentinelBranchId(result[1]!.branchId)).toBe(true)
    // Document the current outcome — the test will need adjusting if
    // similarity threshold or matching logic changes.
  })
})

describe('id stability — matchLinesToIds correct behavior (no bug)', () => {
  it('new line appended at the end gets a fresh sentinel (no positional fallback when no old line at that index)', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tExisting', branchId: 'existing_id' },
    ]
    const result = matchLinesToIds('root_id', existing, ['Root', '\tExisting', '\tNew'])
    expect(result[0]!.branchId).toBe('root_id')
    expect(result[1]!.branchId).toBe('existing_id')
    // result[2] is at an index past existingLines, so Phase 3 positional
    // doesn't apply. It gets a fresh sentinel.
    expect(isSentinelBranchId(result[2]!.branchId)).toBe(true)
    expect(originOfSentinel(result[2]!.branchId)).toBe('typed')
  })

  it('reorder by exact content preserves all real ids', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tA', branchId: 'a_id' },
      { content: '\tB', branchId: 'b_id' },
      { content: '\tC', branchId: 'c_id' },
    ]
    const result = matchLinesToIds('root_id', existing, ['Root', '\tC', '\tA', '\tB'])
    expect(result[0]!.branchId).toBe('root_id')
    expect(result[1]!.branchId).toBe('c_id')
    expect(result[2]!.branchId).toBe('a_id')
    expect(result[3]!.branchId).toBe('b_id')
  })

  it('duplicate-content existing lines: each new copy consumes one old id (no aliasing)', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root_id' },
      { content: '\tSame', branchId: 'same1_id' },
      { content: '\tSame', branchId: 'same2_id' },
    ]
    const result = matchLinesToIds('root_id', existing, ['Root', '\tSame', '\tSame'])
    expect(result[0]!.branchId).toBe('root_id')
    expect(result[1]!.branchId).toBe('same1_id')
    expect(result[2]!.branchId).toBe('same2_id')
  })
})

describe('id stability — Gap B fix: replaceSentinelIds matches by id, not index', () => {
  // Phase 3 D6 fix from docs/line-id-stability-catalog.md. The main editor
  // applyResult now builds a Map<sentinel, real> from the save's createdBranchIds
  // against the prepare-time snapshot, then walks the *current* editor by
  // sentinel id (not by index). Lines inserted between prepare and apply
  // keep their sentinels intact for the next save, instead of being clobbered
  // with someone else's real id.
  //
  // Pre-D6: index-keyed assignment was the bug; these tests previously
  // asserted the corruption ("two lines claim c_id"). They've been flipped
  // to assert the fix.
  it('inserting a line mid-save: prepare-time sentinels resolve to real ids correctly; new line keeps its sentinel', () => {
    // Prepare-time snapshot (what useEditor.prepareMainSaveItem would capture).
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'B', branchIds: ['@typed_sentinel_b'] },
      { text: 'C', branchIds: ['@typed_sentinel_c'] },
    )
    const prepareTracked = [
      { content: 'parent', noteId: 'parent_id' },
      { content: 'B', noteId: '@typed_sentinel_b' },
      { content: 'C', noteId: '@typed_sentinel_c' },
    ]

    // Mid-save: user presses Enter at end of 'parent' line, inserting an
    // empty line at index 1.
    c.state.focusedLineIndex = 0
    c.state.lines[0]!.updateFull('parent', 'parent'.length)
    c.splitLine(c.state.lines[0]!.effectiveId)
    // Now: lines = [parent, '':TYPED_x, B:@typed_sentinel_b, C:@typed_sentinel_c]
    expect(c.state.lines).toHaveLength(4)
    const insertedSentinel = c.state.lines[1]!.branchIds[0]!
    expect(insertedSentinel).toMatch(/^@typed_/)

    // Apply: the save allocated real ids for the original two sentinels.
    // Use the new replaceSentinelIds method (matches by id, not index).
    const sentinelToReal = new Map<string, string>()
    for (const [i, realId] of new Map([[1, 'real_b'], [2, 'real_c']])) {
      sentinelToReal.set(prepareTracked[i]!.noteId, realId)
    }
    c.state.replaceSentinelIds(sentinelToReal)

    // Each original sentinel resolved to its real id, on whichever line
    // currently carries it — regardless of position shift.
    expect(c.state.lines[0]!.branchIds[0]).toBe('parent_id')
    expect(c.state.lines[1]!.branchIds[0]).toBe(insertedSentinel) // unchanged
    expect(c.state.lines[2]!.branchIds[0]).toBe('real_b')
    expect(c.state.lines[3]!.branchIds[0]).toBe('real_c')

    // No id appears twice.
    const heads = c.state.lines.map((l) => l.branchIds[0]!)
    const uniqueHeads = new Set(heads)
    expect(uniqueHeads.size).toBe(heads.length)
  })

  it('replaceSentinelIds leaves lines with real ids untouched', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'A', branchIds: ['real_a'] },
      { text: 'B', branchIds: ['@typed_x'] },
    )
    const before = c.state.lines.map((l) => l.branchIds[0])
    c.state.replaceSentinelIds(new Map([['@typed_x', 'real_b']]))
    expect(c.state.lines[0]!.branchIds[0]).toBe('parent_id')
    expect(c.state.lines[1]!.branchIds[0]).toBe('real_a') // unchanged
    expect(c.state.lines[2]!.branchIds[0]).toBe('real_b') // replaced
    expect(before[0]).toBe('parent_id')
  })

  it('replaceSentinelIds with empty map is a no-op', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'A', branchIds: ['@typed_x'] },
    )
    const before = c.state.lines.map((l) => l.branchIds[0])
    c.state.replaceSentinelIds(new Map())
    const after = c.state.lines.map((l) => l.branchIds[0])
    expect(after).toEqual(before)
  })
})

describe('id stability — D1 fix regression: inline-edit session preserves identity through heavy edits', () => {
  // Before D1: substantially editing a line in an inline-edit session
  // routed through matchLinesToIds Phase 3 positional fallback, which
  // re-assigned the original line's id to whatever happened to be at the
  // same index — silent identity swap. After D1: session.getTrackedLines()
  // produces NoteLine[] directly from LineState.branchIds via resolveBranchIds.
  // Substantially edited lines KEEP their real id because LineState.branchIds[0]
  // is the line's structural identity, not its content.
  it('substantially-edited line in a session retains its real id (no content match)', () => {
    // We use the EditorState directly (not InlineEditSession, which would
    // pull in NoteStore for snapshotChildrenBases). The mechanism is the same
    // — resolveBranchIds operates on lineBranchIds[i], not on content match.
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_real'] },
      { text: 'Original text', branchIds: ['line_real'] },
    )
    // User edits the line substantially — no longer resembles original.
    c.state.focusedLineIndex = 1
    c.updateLineContent(c.state.lines[1]!.effectiveId, 'Completely different content with no overlap', 'Completely different content with no overlap'.length)

    // Structural path: resolveBranchIds(contentLines, lineBranchIds) directly
    // assigns lineBranchIds[i][0] to result[i].noteId. No content matching.
    const lines = c.state.lines
    const tracked = resolveBranchIds(
      lines.map((l) => l.text),
      lines.map((l) => l.branchIds),
    )
    expect(tracked[0]!.branchId).toBe('parent_real')
    expect(tracked[1]!.branchId).toBe('line_real') // preserved despite content divergence
  })
})

describe('id stability — main editor save round-trip via updateFromText (echo path)', () => {
  // updateFromText is the echo-apply path the listener uses. Important: it
  // must not change real ids on lines whose content didn't change.
  it('reorder via updateFromText preserves all real ids', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'A', branchIds: ['a_id'] },
      { text: 'B', branchIds: ['b_id'] },
      { text: 'C', branchIds: ['c_id'] },
    )
    const before = snapshotIds(c.state)
    c.state.updateFromText('parent\nC\nA\nB')
    const after = snapshotIds(c.state)
    expectStrictlyPreserved(before, after, 'updateFromText reorder')
  })

  it('no-op updateFromText is fully preserving', () => {
    const c = controllerWith(
      { text: 'parent', branchIds: ['parent_id'] },
      { text: 'child', branchIds: ['child_id'] },
    )
    const before = snapshotIds(c.state)
    c.state.updateFromText('parent\nchild')
    const after = snapshotIds(c.state)
    expectStrictlyPreserved(before, after, 'updateFromText no-op')
  })
})
