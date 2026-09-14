import { Timestamp } from 'firebase/firestore'

/**
 * One Firestore document — the persistence-layer record. A multi-line note
 * is stored as a tree of `NoteBranch` documents (one document per line);
 * the user-facing whole is `Note` (see Note.ts), which is reconstructed
 * from a root branch and its descendants.
 *
 * `selfLine` is **always the first line only** — it is the on-disk
 * `content` field as Firestore stores it. For joined multi-line content,
 * use `Note.text` (the reconstructed projection from `noteStore.getNote`).
 *
 * IMPORTANT: Keep in sync with Kotlin NoteBranch.kt and docs/schema.md.
 */
export interface NoteBranch {
  id: string
  userId: string
  parentId: string | null
  /** The first line of the user-visible note. Additional lines live in child docs. */
  selfLine: string
  createdAt: Timestamp | null
  updatedAt: Timestamp | null
  tags: string[]
  children: string[]
  state: string | null
  /** Unique path identifier for this note (URL-safe: alphanumeric, -, _, /). */
  path: string
  /** Root note ID for tree queries. Null for root notes, set on all descendants. */
  rootId: string | null
  /** Whether completed (checked) lines are shown. Per-note toggle, defaults to true. */
  showCompleted: boolean
  showActive?: boolean
  showFuture?: boolean
  showHidden?: boolean
  /** Persistent cache for once{...} expression results. Keys are normalized AST strings, values are serialized DslValues. */
  onceCache: Record<string, Record<string, unknown>>
  /**
   * Snapshot of children as the saving client read it before applying
   * its diff. Receiving clients use this for 3-way merge: base = this field,
   * local = client's current view, remote = the new children. `null`
   * when the writing save didn't stage a merge-eligible change.
   */
  childrenBase: string[] | null
  /**
   * Source-tagged batch identifier stamped when this note's `state` flips
   * to a removed state (DELETED). Format: `<source>_<uuid>` — e.g.
   * `whole-note_<uuid>` for `softDeleteNote`, `selection-delete_<uuid>`
   * for an editor selection-delete. Notes deleted as part of the same
   * operation share the same id; later operations get fresh ids. Used by
   * reconstruction (children with matching id are part of the same delete
   * batch), by undelete (scope the restore set), and by forensics
   * (`unknown_*` flags an uninstrumented removal path). Cleared on
   * undelete so a re-delete starts a fresh batch.
   */
  deletionBatchId: string | null
  /**
   * Derived query cache — a flat projection of the task-scheduling *directive*
   * values parsed from `selfLine` (`{.due}` / `{.start}` / `{.prominence}` /
   * `{.resolved_at}` / `{.canceled_at}`), so the server can index e.g. `attrs.due` and history can
   * page by it without reading `content`. See `docs/unified-schedule.md`.
   *
   * **Strictly derived, never hand-edited.** Regenerated from text and written
   * **atomically with `content`** on every save (merge writes delete the field
   * when empty; new-document writes omit it), so it converges wherever the text
   * converges. Not projected into `Note` — it lives only on the raw branch.
   */
  attrs: Record<string, unknown>
}

/**
 * Project a single `NoteBranch` into a `Note` shape for DSL/mutation
 * consumers. This is the **single-branch lossy projection** — the resulting
 * `Note.text` is just the branch's `selfLine`, and `lines` is `null` because
 * we don't have the rest of the tree on hand to reconstruct authoritative
 * per-line structure. Callers that need true reconstructed `lines` should
 * read via `noteStore.getNote(branch.id)`.
 */
export function branchToNote(branch: NoteBranch): import('./Note').Note {
  return {
    id: branch.id,
    userId: branch.userId,
    parentId: branch.parentId,
    rootId: branch.rootId,
    path: branch.path,
    text: branch.selfLine,
    lines: null,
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
}

export function noteFromFirestore(id: string, data: Record<string, unknown>): NoteBranch {
  return {
    id,
    userId: (data.userId as string) ?? '',
    parentId: (data.parentNoteId as string) ?? null,
    selfLine: (data.content as string) ?? '',
    createdAt: (data.createdAt as Timestamp) ?? null,
    updatedAt: (data.updatedAt as Timestamp) ?? null,
    tags: (data.tags as string[]) ?? [],
    children: (data.containedNotes as string[]) ?? [],
    state: (data.state as string) ?? null,
    path: (data.path as string) ?? '',
    rootId: (data.rootNoteId as string) ?? null,
    showCompleted: (data.showCompleted as boolean) ?? true,
    showActive: (data.showActive as boolean) ?? true,
    showFuture: (data.showFuture as boolean) ?? true,
    showHidden: (data.showHidden as boolean) ?? true,
    onceCache: (data.onceCache as Record<string, Record<string, unknown>>) ?? {},
    childrenBase: (data.containedNotesBase as string[]) ?? null,
    deletionBatchId: (data.deletionBatchId as string) ?? null,
    attrs: (data.attrs as Record<string, unknown>) ?? {},
  }
}
