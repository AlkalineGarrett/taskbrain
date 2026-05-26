/**
 * Pure functions for reconstructing top-level note content from Firestore's
 * tree structure. Extracted from NoteStore for testability.
 *
 * Reconstruction walks the parentId tree (not rootId) so it auto-heals
 * data inconsistencies: stray children reachable via parentId that the
 * parent's children forgot about get appended at the end, and orphan
 * references in children (IDs not in branches, deleted, or parented
 * elsewhere) are dropped. Roots whose content required a fix are reported
 * via `RebuildResult.notesNeedingFix`; saving the note writes the healed
 * state back to Firestore.
 */

import type { NoteBranch, NoteLine } from './Note'
import { isLive, NoteState } from './NoteState'

/**
 * Result of a rebuild pass.
 *
 * `notesNeedingFix` holds top-level note IDs whose reconstruction had to
 * auto-heal a discrepancy (orphan ref dropped or stray child appended).
 * These notes display with healed content; the UI should prompt a save.
 */
export interface RebuildResult {
  notes: NoteBranch[]
  notesNeedingFix: Set<string>
}

/**
 * Rebuild all reconstructed notes from a raw notes map.
 */
export function rebuildAllNotes(branches: Map<string, NoteBranch>): RebuildResult {
  const childrenByParent = indexChildrenByParent(branches)
  const needsFix = new Set<string>()
  const notes: NoteBranch[] = []
  for (const note of branches.values()) {
    if (note.parentId != null) continue
    const [reconstructed, fixed] = reconstructNoteContent(note, branches, childrenByParent)
    notes.push(reconstructed)
    if (fixed) needsFix.add(note.id)
  }
  return { notes, notesNeedingFix: needsFix }
}

/**
 * Rebuild only the top-level notes whose trees were affected by changes.
 * Returns a new array with affected notes updated in place. `notesNeedingFix`
 * reflects only the affected roots — callers merge with previously-known
 * needsFix state themselves.
 */
export function rebuildAffectedNotes(
  currentReconstructed: NoteBranch[],
  affectedRootIds: Set<string>,
  branches: Map<string, NoteBranch>
): RebuildResult {
  const childrenByParent = indexChildrenByParent(branches)
  let changed = false
  const newNotes = [...currentReconstructed]
  const needsFix = new Set<string>()

  for (const rootId of affectedRootIds) {
    const rootNote = branches.get(rootId)
    if (!rootNote || rootNote.parentId != null) {
      const idx = newNotes.findIndex(n => n.id === rootId)
      if (idx >= 0) {
        newNotes.splice(idx, 1)
        changed = true
      }
      continue
    }

    const [reconstructed, fixed] = reconstructNoteContent(rootNote, branches, childrenByParent)
    if (fixed) needsFix.add(rootId)
    const idx = newNotes.findIndex(n => n.id === rootId)
    if (idx >= 0) {
      newNotes[idx] = reconstructed
      changed = true
    } else {
      newNotes.push(reconstructed)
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
 * appended or orphan dropped). This is the primitive the live editor uses
 * via `NoteStore.getNoteLinesById`; `reconstructNoteContent` composes it
 * into a joined-content NoteBranch.
 */
export function reconstructNoteLines(
  note: NoteBranch,
  branches: Map<string, NoteBranch>,
  childrenByParent: Map<string, NoteBranch[]>,
): [NoteLine[], boolean] {
  const hasRealChildren = (childrenByParent.get(note.id)?.length ?? 0) > 0
  if (note.children.length === 0 && !hasRealChildren) {
    return [[{ content: note.selfLine, branchId: note.id }], false]
  }

  const lines: NoteLine[] = [
    { content: note.selfLine, branchId: note.id },
  ]
  const visited = new Set<string>([note.id])
  const fixed = renderChildrenOf(note, branches, childrenByParent, lines, 0, visited)
  return [lines, fixed]
}

/**
 * Thin wrapper around `reconstructNoteLines` that joins the lines into a
 * single `note.selfLine` string. Preserves reference identity when the join
 * produces the original content, so callers' change-detection (e.g.,
 * `rebuildAffectedNotes`' unaffected-by-reference check) continues to work.
 */
export function reconstructNoteContent(
  note: NoteBranch,
  branches: Map<string, NoteBranch>,
  childrenByParent: Map<string, NoteBranch[]>,
): [NoteBranch, boolean] {
  const [lines, fixed] = reconstructNoteLines(note, branches, childrenByParent)
  const joined = lines.map(l => l.content).join('\n')
  const result = joined === note.selfLine ? note : { ...note, selfLine: joined }
  return [result, fixed]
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
        `data corruption (post-migration, every line must have a real noteId). ` +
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
    lines.push({ content: childPrefix + child.selfLine, branchId: child.id })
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
    lines.push({ content: childPrefix + stray.selfLine, branchId: stray.id })
    placed.add(stray.id)
    renderChildrenOf(stray, branches, childrenByParent, lines, childDepth + 1, visited)
  }

  return fixed
}

/**
 * Group notes by their parentId. Live children are always included.
 * If [includeDeletedBatchId] is non-null, also include DELETED children
 * whose `deletionBatchId` matches — used by reconstruction so deleted
 * parents can render the children they were deleted with.
 */
export function indexChildrenByParent(
  branches: Map<string, NoteBranch>,
  includeDeletedBatchId: string | null = null,
): Map<string, NoteBranch[]> {
  const result = new Map<string, NoteBranch[]>()
  for (const note of branches.values()) {
    if (note.parentId == null) continue
    const include = isLive(note.state) ||
      (includeDeletedBatchId !== null &&
        note.state === NoteState.DELETED &&
        note.deletionBatchId === includeDeletedBatchId)
    if (!include) continue
    const list = result.get(note.parentId)
    if (list) list.push(note)
    else result.set(note.parentId, [note])
  }
  return result
}
