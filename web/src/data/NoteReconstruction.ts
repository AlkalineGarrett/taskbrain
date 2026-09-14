/**
 * Pure functions for reconstructing top-level user-facing `Note` values
 * from Firestore's tree of `NoteBranch` documents. Extracted from NoteStore
 * for testability.
 *
 * Reconstruction walks the parentId tree (not rootId) so it auto-heals
 * data inconsistencies: stray children reachable via parentId that the
 * parent's children forgot about get appended at the end, and orphan
 * references in children (IDs not in branches, deleted, or parented
 * elsewhere) are dropped. Roots whose content required a fix are reported
 * via `RebuildResult.notesNeedingFix`; saving the note writes the healed
 * state back to Firestore.
 */

import type { Note, NoteLine } from './Note'
import type { NoteBranch } from './NoteBranch'
import { isLive, NoteState } from './NoteState'

/**
 * Result of a rebuild pass.
 *
 * `notesNeedingFix` holds top-level note IDs whose reconstruction had to
 * auto-heal a discrepancy (orphan ref dropped or stray child appended).
 * These notes display with healed content; the UI should prompt a save.
 */
export interface RebuildResult {
  notes: Note[]
  notesNeedingFix: Set<string>
}

/**
 * Rebuild all reconstructed notes from a raw branches map.
 */
export function rebuildAllNotes(branches: Map<string, NoteBranch>): RebuildResult {
  const childrenByParent = indexChildrenByParent(branches)
  const needsFix = new Set<string>()
  const notes: Note[] = []
  for (const branch of branches.values()) {
    if (branch.parentId != null) continue
    const [note, fixed] = reconstructNote(branch, branches, childrenByParent)
    notes.push(note)
    if (fixed) needsFix.add(branch.id)
  }
  return { notes, notesNeedingFix: needsFix }
}

/**
 * Rebuild only the top-level notes whose trees were affected by changes. Returns a new array with affected
 * notes updated in place.
 */
export function rebuildAffectedNotes(
  currentReconstructed: Note[],
  affectedRootIds: Set<string>,
  branches: Map<string, NoteBranch>
): RebuildResult {
  const childrenByParent = indexChildrenByParent(branches)
  let changed = false
  const newNotes = [...currentReconstructed]
  const needsFix = new Set<string>()

  for (const rootId of affectedRootIds) {
    const rootBranch = branches.get(rootId)
    if (!rootBranch || rootBranch.parentId != null) {
      const idx = newNotes.findIndex(n => n.id === rootId)
      if (idx >= 0) {
        newNotes.splice(idx, 1)
        changed = true
      }
      continue
    }

    const [note, fixed] = reconstructNote(rootBranch, branches, childrenByParent)
    if (fixed) needsFix.add(rootId)
    const idx = newNotes.findIndex(n => n.id === rootId)
    if (idx >= 0) {
      newNotes[idx] = note
      changed = true
    } else {
      newNotes.push(note)
      changed = true
    }
  }

  return {
    notes: changed ? newNotes : currentReconstructed,
    notesNeedingFix: needsFix,
  }
}

/**
 * Reconstruct a note by walking the parentId tree.
 *
 * Ordering: each parent renders its children entries in declared
 * order. Stray children (same parentId but absent from children)
 * are appended after declared entries — the parent has no ordering
 * information for them. Orphan children entries (IDs not in branches,
 * deleted, or parented elsewhere) are dropped.
 *
 * Returns `[lines, fixed]`: `fixed` is `true` iff a fix was applied (stray
 * appended or orphan dropped). The primitive that `reconstructNote`
 * composes into a `Note` (with `text` joining the lines and `lines`
 * nulled out when `fixed` is true).
 */
export function reconstructNoteLines(
  branch: NoteBranch,
  branches: Map<string, NoteBranch>,
  childrenByParent: Map<string, NoteBranch[]>,
): [NoteLine[], boolean] {
  const hasRealChildren = (childrenByParent.get(branch.id)?.length ?? 0) > 0
  if (branch.children.length === 0 && !hasRealChildren) {
    return [[{ content: branch.selfLine, branchId: branch.id, parentBranchId: null }], false]
  }

  const lines: NoteLine[] = [
    { content: branch.selfLine, branchId: branch.id, parentBranchId: null },
  ]
  const visited = new Set<string>([branch.id])
  const fixed = renderChildrenOf(branch, branches, childrenByParent, lines, 0, visited)
  return [lines, fixed]
}

/**
 * Build a user-facing `Note` from a root `NoteBranch`. `text` is the joined
 * multi-line content (always populated, even when healing was required).
 * `lines` is the per-line list (null when reconstruction had to heal a
 * structural issue — mirrors the legacy `getNoteLinesById` null-on-fix
 * contract so editor / save callers can route to the authoritative
 * Firestore one-shot path).
 */
export function reconstructNote(
  branch: NoteBranch,
  branches: Map<string, NoteBranch>,
  childrenByParent: Map<string, NoteBranch[]>,
): [Note, boolean] {
  const [lines, fixed] = reconstructNoteLines(branch, branches, childrenByParent)
  const text = lines.map(l => l.content).join('\n')
  const note: Note = {
    id: branch.id,
    userId: branch.userId,
    parentId: branch.parentId,
    rootId: branch.rootId,
    path: branch.path,
    text,
    lines: fixed ? null : lines,
    state: branch.state,
    showCompleted: branch.showCompleted,
    showActive: branch.showActive ?? true,
    showFuture: branch.showFuture ?? true,
    showHidden: branch.showHidden ?? true,
    tags: branch.tags,
    onceCache: branch.onceCache,
    createdAt: branch.createdAt,
    updatedAt: branch.updatedAt,
    deletionBatchId: branch.deletionBatchId,
  }
  return [note, fixed]
}

function renderChildrenOf(
  parent: NoteBranch,
  branches: Map<string, NoteBranch>,
  childrenByParent: Map<string, NoteBranch[]>,
  lines: NoteLine[],
  childDepth: number,
  visited: Set<string>,
): boolean {
  let fixed = false
  const childPrefix = '\t'.repeat(childDepth)
  const placed = new Set<string>()

  // When the parent is itself deleted, accept children that were deleted
  // in the same batch — they were live at the moment of the delete and
  // are part of this note's structure-as-it-was. Older-deleted children
  // (different batchId) are excluded since they weren't in the note when
  // it was deleted. When the parent is live, only LIVE children render.
  const parentDeleted = !isLive(parent.state)
  const parentBatchId = parent.deletionBatchId
  const acceptable = (child: NoteBranch): boolean => {
    if (isLive(child.state)) return true
    if (!parentDeleted) return false
    if (child.state !== NoteState.DELETED) return false
    return parentBatchId != null && child.deletionBatchId === parentBatchId
  }

  for (const childId of parent.children) {
    if (childId.length === 0) {
      fixed = true
      console.error(
        `reconstructNoteLines: empty-string entry in children of ${parent.id} — ` +
        `data corruption (post-migration, every line must have a real branchId). ` +
        `parentContent='${parent.selfLine.slice(0, 40)}'`
      )
      continue
    }
    const child = branches.get(childId)
    if (!child || !acceptable(child) || child.parentId !== parent.id) {
      fixed = true
      console.warn(
        `reconstructNoteLines: dropping orphan ref ${childId} from parent ${parent.id} ` +
        `(missing/deleted/cut-deleted/mis-parented). parentContent='${parent.selfLine.slice(0, 40)}'`
      )
      continue
    }
    if (visited.has(child.id)) {
      fixed = true
      continue
    }
    visited.add(child.id)
    // Defensive strip-on-read: depth comes from the tree (childPrefix); a
    // legacy/buggy tab-prefixed selfLine would otherwise render double-tabbed.
    // Saves already strip tabs from selfLine, so live data should be clean.
    lines.push({ content: childPrefix + child.selfLine.replace(/^\t+/, ''), branchId: child.id, parentBranchId: parent.id })
    placed.add(child.id)
    if (renderChildrenOf(child, branches, childrenByParent, lines, childDepth + 1, visited)) {
      fixed = true
    }
  }

  const direct = childrenByParent.get(parent.id) ?? []
  for (const stray of direct) {
    if (placed.has(stray.id)) continue
    if (!acceptable(stray)) continue
    if (visited.has(stray.id)) continue
    visited.add(stray.id)
    fixed = true
    console.warn(
      `reconstructNoteLines: appending stray child ${stray.id} to parent ${parent.id} ` +
      `(parentId points here but id not in children). ` +
      `strayContent='${stray.selfLine.slice(0, 40)}'`
    )
    lines.push({ content: childPrefix + stray.selfLine.replace(/^\t+/, ''), branchId: stray.id, parentBranchId: parent.id })
    placed.add(stray.id)
    renderChildrenOf(stray, branches, childrenByParent, lines, childDepth + 1, visited)
  }

  return fixed
}

/**
 * Group branches by their parentId. Live children are always included.
 * If [includeDeletedBatchId] is non-null, also include DELETED children
 * whose `deletionBatchId` matches — used by reconstruction so deleted
 * parents can render the children they were deleted with.
 */
export function indexChildrenByParent(
  branches: Map<string, NoteBranch>,
  includeDeletedBatchId: string | null = null,
): Map<string, NoteBranch[]> {
  const result = new Map<string, NoteBranch[]>()
  for (const branch of branches.values()) {
    if (branch.parentId == null) continue
    const include = isLive(branch.state) ||
      (includeDeletedBatchId !== null &&
        branch.state === NoteState.DELETED &&
        branch.deletionBatchId === includeDeletedBatchId)
    if (!include) continue
    const list = result.get(branch.parentId)
    if (list) list.push(branch)
    else result.set(branch.parentId, [branch])
  }
  return result
}
