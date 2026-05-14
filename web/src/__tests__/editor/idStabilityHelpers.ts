import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { isSentinelNoteId, isRealNoteId } from '../../data/NoteIdSentinel'

/**
 * Phase 3 line-id stability torture-test helpers. The goal: given any
 * line-mutation op, take a snapshot of every line's noteIds before, run the
 * op, take a snapshot after, and assert which ids must be preserved, which
 * may be deleted, and what new sentinels are acceptable.
 *
 * See docs/line-id-stability-catalog.md for the categorization of ops and
 * their id-preservation contracts.
 */

export interface IdSnapshot {
  /** noteIds[0] (head id) per line, undefined if a line has empty noteIds. */
  head: (string | undefined)[]
  /** Full noteIds arrays per line, cloned (so mutations don't pollute the snapshot). */
  all: string[][]
  /** Every real (non-sentinel) noteId reachable from any line, head or trailing. */
  realIds: Set<string>
  /** Every sentinel noteId reachable from any line, head or trailing. */
  sentinels: Set<string>
}

export function snapshotIds(state: EditorState): IdSnapshot {
  const head = state.lines.map((l) => l.noteIds[0])
  const all = state.lines.map((l) => [...l.noteIds])
  const realIds = new Set<string>()
  const sentinels = new Set<string>()
  for (const ids of all) {
    for (const id of ids) {
      if (id == null) continue
      if (isSentinelNoteId(id)) sentinels.add(id)
      else if (isRealNoteId(id)) realIds.add(id)
    }
  }
  return { head, all, realIds, sentinels }
}

export function realIdsRemoved(before: IdSnapshot, after: IdSnapshot): string[] {
  return [...before.realIds].filter((id) => !after.realIds.has(id))
}

export function realIdsAdded(before: IdSnapshot, after: IdSnapshot): string[] {
  return [...after.realIds].filter((id) => !before.realIds.has(id))
}

export function sentinelsAdded(before: IdSnapshot, after: IdSnapshot): string[] {
  return [...after.sentinels].filter((id) => !before.sentinels.has(id))
}

/**
 * Strict assertion for identity-preserving ops: every real id present before
 * must still be present after; no new real ids can appear; new sentinels are
 * a violation (preserving ops never allocate).
 */
export function expectStrictlyPreserved(
  before: IdSnapshot,
  after: IdSnapshot,
  opName: string,
): void {
  const removed = realIdsRemoved(before, after)
  const added = realIdsAdded(before, after)
  const newSentinels = sentinelsAdded(before, after)
  const problems: string[] = []
  if (removed.length > 0) problems.push(`vanished real ids: [${removed.join(', ')}]`)
  if (added.length > 0) problems.push(`unexpected new real ids: [${added.join(', ')}]`)
  if (newSentinels.length > 0) problems.push(`unexpected new sentinels: [${newSentinels.join(', ')}]`)
  if (problems.length > 0) {
    throw new Error(`${opName}: id set must be preserved exactly. ${problems.join('; ')}`)
  }
}

/**
 * Assertion for ops with a controlled id-set delta. Use when the op is
 * expected to remove specific real ids (e.g. an op that recreates a delete)
 * or add specific real ids (rare — only at apply-result time post-save).
 *
 * New sentinels are *allowed* by default for allocating ops; pass
 * `forbidNewSentinels: true` for stricter checks.
 */
export function expectIdSetMatches(
  before: IdSnapshot,
  after: IdSnapshot,
  opts: {
    opName: string
    expectedRemovedReals?: string[]
    expectedAddedReals?: string[]
    forbidNewSentinels?: boolean
  },
): void {
  const expectedRemoved = new Set(opts.expectedRemovedReals ?? [])
  const expectedAdded = new Set(opts.expectedAddedReals ?? [])
  const removed = realIdsRemoved(before, after).filter((id) => !expectedRemoved.has(id))
  const added = realIdsAdded(before, after).filter((id) => !expectedAdded.has(id))
  const problems: string[] = []
  if (removed.length > 0) problems.push(`unexpectedly removed real ids: [${removed.join(', ')}]`)
  if (added.length > 0) problems.push(`unexpectedly added real ids: [${added.join(', ')}]`)
  if (opts.forbidNewSentinels) {
    const sentinels = sentinelsAdded(before, after)
    if (sentinels.length > 0) problems.push(`unexpected new sentinels: [${sentinels.join(', ')}]`)
  }
  for (const id of expectedRemoved) {
    if (after.realIds.has(id)) problems.push(`expected real id [${id}] to be removed but it survived`)
  }
  for (const id of expectedAdded) {
    if (!after.realIds.has(id)) problems.push(`expected real id [${id}] to be added but it's absent`)
  }
  if (problems.length > 0) {
    throw new Error(`${opts.opName}: id-set diverged. ${problems.join('; ')}`)
  }
}

/**
 * Specific head-id assertion for re-ordering ops: the line that *was* at
 * `fromIndex` must now be at `toIndex` with its head id unchanged. Optionally
 * verify a list of (fromIndex, toIndex) mappings for multi-line moves.
 */
export function expectHeadIdMoved(
  before: IdSnapshot,
  after: IdSnapshot,
  mapping: Array<{ fromIndex: number; toIndex: number }>,
  opName: string,
): void {
  for (const { fromIndex, toIndex } of mapping) {
    const expected = before.head[fromIndex]
    const actual = after.head[toIndex]
    if (expected !== actual) {
      throw new Error(
        `${opName}: head id moved from index ${fromIndex} (was ${expected}) ` +
        `should now be at index ${toIndex} but is ${actual}`,
      )
    }
  }
}

/** Convenience: build a state + controller from {text, noteIds} entries. */
export function controllerWith(
  ...entries: Array<{ text: string; noteIds: string[] }>
): EditorController {
  const state = new EditorState()
  state.initFromNoteLines(entries)
  return new EditorController(state)
}
