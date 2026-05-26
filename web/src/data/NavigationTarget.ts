import type { NoteBranch } from './NoteBranch'
import { isLive } from './NoteState'

export interface NavigationTarget {
  /** The top-level note's id — what the editor screen loads. */
  readonly rootId: string
  /** The note within the root's tree the caller wants to scroll/focus.
   *  Equal to [rootId] when the target is itself a top-level note. */
  readonly targetId: string
}

export class InvalidNavigationTargetError extends Error {
  readonly noteId: string
  constructor(message: string, noteId: string) {
    super(message)
    this.name = 'InvalidNavigationTargetError'
    this.noteId = noteId
  }
}

/**
 * Resolve a note id to a navigation target: the top-level ancestor to load
 * and the specific line to scroll to. Raises when either the target or its
 * root is missing or soft-deleted — both are user-visible "broken link"
 * conditions, so callers should surface the error rather than no-op.
 *
 * NoteBranch: every descendant stores `rootId` directly, so this is a constant
 * pair of map lookups rather than a parent-chain walk.
 */
export function resolveNavigationTarget(
  noteId: string,
  lookup: (id: string) => NoteBranch | undefined,
): NavigationTarget {
  const target = lookup(noteId)
  if (!target) throw new InvalidNavigationTargetError(`Invalid note reference: ${noteId}`, noteId)
  if (!isLive(target.state)) throw new InvalidNavigationTargetError(`Reference to deleted note: ${noteId}`, noteId)
  const rootId = target.rootId ?? target.id
  if (rootId === noteId) return { rootId, targetId: noteId }
  const root = lookup(rootId)
  if (!root) throw new InvalidNavigationTargetError(`Reference root missing: ${rootId} (target ${noteId})`, noteId)
  if (!isLive(root.state)) throw new InvalidNavigationTargetError(`Reference root deleted: ${rootId} (target ${noteId})`, noteId)
  return { rootId, targetId: noteId }
}
