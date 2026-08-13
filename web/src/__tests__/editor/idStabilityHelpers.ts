import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'

/**
 * Phase 3 line-id stability torture-test helpers. The goal: given any
 * line-mutation op, take a snapshot of every line's branchIds before, run the
 * op, take a snapshot after, and assert which ids must be preserved, which
 * may be deleted, and which newly-allocated ids are acceptable.
 *
 * Every id is a real Firestore doc id from creation (see `allocateBranchId`);
 * there is no sentinel/real distinction. A "newly allocated" id is simply one
 * present in the after-snapshot but not the before-snapshot.
 *
 * See docs/line-id-stability-catalog.md for the categorization of ops and
 * their id-preservation contracts.
 */

export interface IdSnapshot {
  /** branchIds[0] (head id) per line, undefined if a line has empty branchIds. */
  head: (string | undefined)[]
  /** Full branchIds arrays per line, cloned (so mutations don't pollute the snapshot). */
  all: string[][]
  /** Every noteId reachable from any line, head or trailing. */
  realIds: Set<string>
}

export function snapshotIds(state: EditorState): IdSnapshot {
  const head = state.lines.map((l) => l.branchIds[0])
  const all = state.lines.map((l) => [...l.branchIds])
  const realIds = new Set<string>()
  for (const ids of all) {
    for (const id of ids) {
      if (id != null) realIds.add(id)
    }
  }
  return { head, all, realIds }
}

export function realIdsRemoved(before: IdSnapshot, after: IdSnapshot): string[] {
  return [...before.realIds].filter((id) => !after.realIds.has(id))
}

export function realIdsAdded(before: IdSnapshot, after: IdSnapshot): string[] {
  return [...after.realIds].filter((id) => !before.realIds.has(id))
}

/** Newly-allocated ids: present after the op but not before. */
export function idsAdded(before: IdSnapshot, after: IdSnapshot): string[] {
  return realIdsAdded(before, after)
}

/**
 * Strict assertion for identity-preserving ops: every id present before must
 * still be present after, and no new ids can appear (preserving ops never
 * allocate).
 */
export function expectStrictlyPreserved(
  before: IdSnapshot,
  after: IdSnapshot,
  opName: string,
): void {
  const removed = realIdsRemoved(before, after)
  const added = realIdsAdded(before, after)
  const problems: string[] = []
  if (removed.length > 0) problems.push(`vanished ids: [${removed.join(', ')}]`)
  if (added.length > 0) problems.push(`unexpected new ids: [${added.join(', ')}]`)
  if (problems.length > 0) {
    throw new Error(`${opName}: id set must be preserved exactly. ${problems.join('; ')}`)
  }
}

/**
 * Assertion for ops with a controlled id-set delta. Use when the op is
 * expected to remove specific ids (e.g. an op that recreates a delete) or add
 * specific ids.
 *
 * Allocating ops mint random new ids that the test can't name in advance; pass
 * `allowNewIds: true` to accept any number of freshly-allocated ids.
 */
export function expectIdSetMatches(
  before: IdSnapshot,
  after: IdSnapshot,
  opts: {
    opName: string
    expectedRemovedReals?: string[]
    expectedAddedReals?: string[]
    allowNewIds?: boolean
  },
): void {
  const expectedRemoved = new Set(opts.expectedRemovedReals ?? [])
  const expectedAdded = new Set(opts.expectedAddedReals ?? [])
  const removed = realIdsRemoved(before, after).filter((id) => !expectedRemoved.has(id))
  const added = opts.allowNewIds
    ? []
    : realIdsAdded(before, after).filter((id) => !expectedAdded.has(id))
  const problems: string[] = []
  if (removed.length > 0) problems.push(`unexpectedly removed ids: [${removed.join(', ')}]`)
  if (added.length > 0) problems.push(`unexpectedly added ids: [${added.join(', ')}]`)
  for (const id of expectedRemoved) {
    if (after.realIds.has(id)) problems.push(`expected id [${id}] to be removed but it survived`)
  }
  for (const id of expectedAdded) {
    if (!after.realIds.has(id)) problems.push(`expected id [${id}] to be added but it's absent`)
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

/** Convenience: build a state + controller from {text, branchIds} entries. */
export function controllerWith(
  ...entries: Array<{ text: string; branchIds: string[]; parentBranchId?: string | null }>
): EditorController {
  const state = new EditorState()
  state.initFromNoteLines(entries)
  return new EditorController(state)
}

/**
 * Like `controllerWith`, but the fixture expresses outline depth as leading tabs
 * (the pre-flip authoring convention). Derives each line's `parentBranchId` from
 * those tabs and strips them, so the resulting state matches runtime: tab-free
 * text + structural pointers. Use for structural-parent tests where the fixture
 * shape (tabs) is the concise way to express the tree.
 */
export function controllerWithTabs(
  ...entries: Array<{ text: string; branchIds: string[] }>
): EditorController {
  const tabParents = deriveParentsFromDepths(
    entries.map((e) => ({ text: e.text, branchIds: e.branchIds })),
    entries.map((e) => tabDepth(e.text)),
  )
  const state = new EditorState()
  state.initFromNoteLines(
    entries.map((e, i) => ({
      text: e.text.replace(/^\t+/, ''),
      branchIds: e.branchIds,
      parentBranchId: tabParents[i],
    })),
  )
  return new EditorController(state)
}

/** Phase 6: each line's structural parent head, in line order. */
export function parents(c: EditorController): (string | null)[] {
  return c.state.lines.map((l) => l.parentBranchId)
}
