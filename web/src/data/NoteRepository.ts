import {
  addDoc,
  collection,
  doc,
  getDoc,
  getDocs,
  query,
  where,
  serverTimestamp,
  writeBatch,
  updateDoc,
  type Firestore,
  type DocumentReference,
} from 'firebase/firestore'
import type { Auth } from 'firebase/auth'
import { type Note, type NoteLine } from './Note'
import { noteFromFirestore, type NoteBranch } from './NoteBranch'
import { reconstructNote, reconstructNoteLines } from './NoteReconstruction'
import { noteStore, NoteStoreNotLoadedError } from './NoteStore'
import { firestoreUsage } from './FirestoreUsage'
import { contentGuardFailureStore } from './ContentGuardFailureStore'
import { isRealBranchId, newSentinelBranchId } from './BranchIdSentinel'
import { isLive, NoteState } from './NoteState'
import { DeletionSource, newDeletionBatchId } from './DeletionSource'
import { UserDocSignal } from './UserDocSignal'
import { performSimilarityMatching } from '@/editor/ContentSimilarity'
import { structuralMismatchStore } from './StructuralMismatchStore'
import { structuralCoverageStore } from './StructuralCoverageStore'
import { structuralWriteWhitelist } from './StructuralWriteWhitelist'
import { isStructuralParentOracleEnabled, type ParentBranchIdViolation } from '@/editor/deriveParentBranchIds'

export interface NoteLoadResult {
  lines: NoteLine[]
  isDeleted: boolean
  showCompleted: boolean
}

/** Assemble a user-facing [Note] from a root [NoteBranch] and its resolved
 *  lines. Shared by the in-memory heal path and the Firestore one-shot in
 *  [loadNoteFullyAwait] so both produce an identically-shaped Note. */
function branchToNote(branch: NoteBranch, lines: NoteLine[]): Note {
  return {
    id: branch.id,
    userId: branch.userId,
    parentId: branch.parentId,
    rootId: branch.rootId,
    path: branch.path,
    text: lines.map((l) => l.content).join('\n'),
    lines,
    state: branch.state,
    showCompleted: branch.showCompleted ?? true,
    tags: branch.tags,
    onceCache: branch.onceCache,
    createdAt: branch.createdAt,
    updatedAt: branch.updatedAt,
    deletionBatchId: branch.deletionBatchId,
  }
}

interface BatchWriteOp {
  ref: DocumentReference
  data: Record<string, unknown>
  merge: boolean
}

interface SavePlan {
  noteId: string
  ops: BatchWriteOp[]
  createdBranchIds: Map<number, string>
  /** Doc ids the plan keeps alive: local survivors + concurrent-subtree
   *  preservation. Used by [NoteRepository.buildCutDeleteOps] to decide
   *  whether a pendingCut is being revived in this batch. */
  survivingBranchIds: Set<string>
  /** Post-write `children` for every saved id (root + each
   *  descendant in the plan), keyed by the post-allocate effective id.
   *  The editor refreshes its `childrenBases` from this so the next save's
   *  3-way merge has an accurate base — independent of the Firestore
   *  listener echo, which races with applyResult and can leave
   *  `branches[noteId].children` stale for a brief window after a
   *  newly-created note's first save. */
  postSaveChildren: Map<string, string[]>
}

/**
 * Outcome of a successful save: the line-index → newly-allocated-id
 * map [createdBranchIds], plus [postSaveChildren] (see [SavePlan])
 * which the editor uses to refresh its childrenBases without going
 * through the listener cache.
 */
export interface SaveResult {
  createdBranchIds: Map<number, string>
  postSaveChildren: Map<string, string[]>
}

/**
 * Per-batch context shared by every [planSave] in a single
 * `saveNote` or `saveNotes` invocation. Bundling these
 * together keeps the planner signatures from sprawling and ensures every plan
 * in the batch sees the same userId / cut-buffer snapshot.
 */
interface SaveContext {
  userId: string
  pendingCuts: Map<string, string>
  /** Real branchIds claimed by ANY session in the same `saveNotes`
   *  batch. A line moved cross-note via paste-with-tryReclaim consumes its
   *  pendingCut entry at paste time, so by save time the cut buffer is
   *  empty — the source's planSave would otherwise add the line to its
   *  toDelete (because it's no longer in source's trackedLines and the
   *  buffer can't tell us it's being kept by another session). Excluding
   *  this set from toDelete prevents the soft-delete from racing against
   *  the destination's reparent write in the same batch. Empty for
   *  single-note saves where cross-session coordination doesn't apply. */
  globalSurvivingBranchIds: Set<string>
  /** Per-line deletion source contributed by the editor (noteId → source).
   *  Lines in this save's toDelete look up their source here; unmatched
   *  ids fall back to UNKNOWN. Empty when the caller didn't instrument
   *  the editor's removal sites. */
  deletionSources: Map<string, DeletionSource>
}

/**
 * One unit of work for [NoteRepository.saveNotes]: the note id, the
 * editor's tracked lines, and the `children` snapshots captured at
 * edit-session start (root + every live descendant, keyed by id). The
 * snapshots anchor a 3-way merge in [planSave] at every depth so concurrent
 * edits from other clients aren't silently overwritten. Null on legacy
 * paths (e.g. RecoverScreen) — planSave then writes through without merging.
 */
export interface SaveItem {
  noteId: string
  trackedLines: NoteLine[]
  childrenBases: Map<string, string[]> | null
  /** Per-line deletion source recorded by the editor (noteId → source).
   *  Used by the save planner to stamp source-tagged deletionBatchIds on
   *  this item's `toDelete` set. Empty when no source-recording removals
   *  happened in this session. */
  deletionSources?: Map<string, DeletionSource>
}

/** Cap for waiting on the listener to surface a specific note. */
const NOTE_STORE_AWAIT_MS = 1500
/**
 * Shorter cap used once the store is already fully loaded. When the initial
 * pull is done, a still-missing child is a genuine orphan (it isn't coming),
 * so waiting the full NOTE_STORE_AWAIT_MS before falling back to the Firestore
 * one-shot is dead time — and it's paid per orphan-bearing note, which a view
 * directive can reference by the dozen. A short grace still covers a delta
 * that's momentarily in flight.
 */
const LOADED_TREE_AWAIT_MS = 250
const MAX_BATCH_SIZE = 500

/**
 * 3-way merge of `children` ID lists. Returns:
 *   (local ∪ remote_added) − remote_removed
 * where remote_added = remote − base and remote_removed = base − remote.
 *
 * Behavior:
 * - [base] is null (legacy / no session tracking): returns [local] unchanged.
 * - [base] equals [remote] (no concurrent edit): returns [local].
 * - Otherwise: keeps everything in [local], appends remote-only additions in
 *   their relative remote order at the end, and drops items removed by remote
 *   even if local still had them.
 */
export function mergeContainedNotes(
  local: string[],
  base: string[] | null,
  remote: string[],
  // Ids that must NOT be treated as remote-removed even when `base` has them and
  // `remote` doesn't. These are live "strays" — a line whose doc is still alive
  // and still parented here, but which a stale-remote write clobbered out of the
  // parent's `children`. That's not a deletion to honor; it's the originator's own
  // line that needs re-linking. Without this, an originator's auto-heal save drops
  // its own line and writes nothing. Empty/absent ⇒ the plain 3-way behavior.
  keep?: ReadonlySet<string>,
): string[] {
  if (base == null) return local
  // Fast path: no concurrent edit since base was captured. Skip the Set
  // construction — this is the dominant case in practice.
  if (stringArraysEqual(base, remote)) return local

  const baseSet = new Set(base)
  const remoteSet = new Set(remote)
  const localSet = new Set(local)

  const remoteRemoved = new Set<string>()
  for (const id of base) if (!remoteSet.has(id) && !keep?.has(id)) remoteRemoved.add(id)

  // Start from local order, minus anything the remote removed.
  const result: string[] = []
  for (const id of local) {
    if (!remoteRemoved.has(id)) result.push(id)
  }
  // Insert each remote-added item at its position RELATIVE TO THE REMOTE ORDER —
  // right after its nearest preceding remote neighbor that's already placed (or at
  // the front if none). This is anchored, not appended-at-end: both clients derive
  // the same anchor from the shared remote list, so concurrent inserts converge in
  // place (non-conflicting) or land adjacent (conflicting), without a position key.
  for (let r = 0; r < remote.length; r++) {
    const id = remote[r]!
    if (baseSet.has(id) || localSet.has(id)) continue // not a remote add
    let insertAt = 0
    for (let k = r - 1; k >= 0; k--) {
      const idx = result.indexOf(remote[k]!)
      if (idx >= 0) {
        insertAt = idx + 1
        break
      }
    }
    result.splice(insertAt, 0, id)
  }
  return result
}

function stringArraysEqual(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false
  return true
}

/**
 * Phase 3 line-id stability chokepoint. Throws on:
 *   1. Two lines resolving to the same effective doc id (collision).
 *   2. A real id present in both linesToSave and toDelete (would
 *      simultaneously claim and soft-delete the same doc).
 * See `docs/line-id-stability-catalog.md`. `feedback_surface_errors`:
 * surface invariant violations rather than logging and continuing.
 */
function assertPlanInvariants(
  noteId: string,
  linesToSave: NoteLine[],
  toDelete: Set<string>,
  effectiveId: (index: number) => string,
): void {
  const seenEffective = new Set<string>()
  for (let i = 0; i < linesToSave.length; i++) {
    const eid = effectiveId(i)
    if (seenEffective.has(eid)) {
      throw new Error(
        `planSave invariant violation [collision]: two lines in note ${noteId} ` +
        `resolve to the same effective id '${eid}'.`,
      )
    }
    seenEffective.add(eid)
    const declared = linesToSave[i]!.branchId
    if (declared != null && isRealBranchId(declared) && toDelete.has(declared)) {
      throw new Error(
        `planSave invariant violation [save-vs-delete]: line ${i} of note ${noteId} ` +
        `has real id '${declared}' but the same id is in toDelete.`,
      )
    }
  }
}

/**
 * IDs of every doc whose ancestor chain reaches a `children` entry
 * added by a concurrent client at any anchored parent in [bases] — i.e. an
 * item present in that parent's remote `children` but not in its
 * recorded base. Used to extend [survivingBranchIds] in [planSave] so the
 * soft-delete pass doesn't wipe subtrees a different client just created.
 *
 * The BFS walks within [existingDescendantIds] so survivors are bounded to
 * the current subtree. Returns an empty set when [bases] is null/empty.
 */
function findConcurrentSubtree(
  bases: Map<string, string[]> | null,
  existingDescendantIds: Set<string>,
  getNote: (id: string) => NoteBranch | undefined,
): Set<string> {
  if (bases == null || bases.size === 0) return new Set()

  // Index the live existing descendants by their `parentId`. This is the same
  // tree-membership source of truth reconstruction uses — deliberately NOT the
  // parent's `children` list, which a stale-remote merge can clobber (dropping a
  // concurrently-added child out of it while its `parentId` still points into the
  // tree). Keying off `children` here is exactly what let such a "stray" get
  // soft-deleted even though reconstruction still shows it.
  const childrenByParent = new Map<string, string[]>()
  for (const id of existingDescendantIds) {
    const parent = getNote(id)?.parentId
    if (parent == null) continue
    const list = childrenByParent.get(parent)
    if (list) list.push(id)
    else childrenByParent.set(parent, [id])
  }

  const result = new Set<string>()
  const queue: string[] = []
  // Seed: any existing child (by `parentId`) of a base-tracked parent that the
  // base snapshot didn't contain is a concurrent addition — or a stray dropped
  // from that parent's `children` by a prior stale merge. Either way it must
  // survive. A child that IS in the base but absent from trackedLines is a
  // genuine user deletion, so it's excluded here and falls through to toDelete.
  for (const [parentId, base] of bases) {
    const baseSet = new Set(base)
    for (const id of childrenByParent.get(parentId) ?? []) {
      if (!baseSet.has(id) && !result.has(id)) {
        result.add(id)
        queue.push(id)
      }
    }
  }
  // A protected concurrent parent's whole subtree survives with it.
  while (queue.length > 0) {
    const id = queue.shift()!
    for (const child of childrenByParent.get(id) ?? []) {
      if (!result.has(child)) {
        result.add(child)
        queue.push(child)
      }
    }
  }
  return result
}

/**
 * Phase 6 flip (F1): read the structural parent (positional index) threaded onto
 * each NoteLine. Returns null unless EVERY line carries one — a single missing
 * `parentIndex` means a non-editor caller (RecoverScreen / legacy) produced the
 * lines, so the pointer path is skipped entirely and the save writes from tabs.
 */
function pointerParentIndices(linesToSave: NoteLine[]): number[] | null {
  const out = new Array<number>(linesToSave.length).fill(0)
  for (let i = 0; i < linesToSave.length; i++) {
    const p = linesToSave[i]!.parentIndex
    if (p === undefined) return null
    // `structuralParentIndices` already clamps unresolvable/forward refs to 0, so
    // p is a valid preceding index; guard defensively against a hand-built line.
    out[i] = p >= 0 && p < i ? p : 0
  }
  return out
}

/**
 * F1 flip: record which save-path shapes a canary write exercised (Admin →
 * Coverage). Detection is purely from the plan locals — no history needed:
 *  - nested:           a grandchild exists (parent chain depth ≥ 2)
 *  - new-parent-alloc: a child's parent is a brand-new (sentinel) line — the
 *                      sentinel→real allocation the oracle never saw
 *  - concurrent-merge: the 3-way children merge pulled in a remote addition
 *  - skip-resave:      every descendant was unchanged (pointer parent matched
 *                      the stored parent — the diff/skip path)
 *  - child-delete:     a descendant doc got soft-deleted (promotion / move)
 */
function recordF1SaveCoverage(
  noteId: string,
  linesToSave: NoteLine[],
  parentOfLine: number[],
  childrenOfLine: string[][],
  mergedContained: string[][],
  descendantSkipped: Set<number>,
  toDelete: Set<string>,
): void {
  structuralCoverageStore.record('f1-canary-save', noteId)
  const n = linesToSave.length
  const nested = parentOfLine.some((p, i) => i > 0 && p > 0 && parentOfLine[p]! > 0)
  if (nested) structuralCoverageStore.record('f1-nested', noteId)
  const newParentAlloc = parentOfLine.some(
    (p, i) => i > 0 && p > 0 && !isRealBranchId(linesToSave[p]!.branchId),
  )
  if (newParentAlloc) structuralCoverageStore.record('f1-new-parent-alloc', noteId)
  const concurrentMerge = childrenOfLine.some((local, i) => !stringArraysEqual(local, mergedContained[i]!))
  if (concurrentMerge) structuralCoverageStore.record('f1-concurrent-merge', noteId)
  if (n > 1 && descendantSkipped.size === n - 1) structuralCoverageStore.record('f1-skip-resave', noteId)
  if (toDelete.size > 0) structuralCoverageStore.record('f1-child-delete', noteId)
}

/**
 * Repository for managing composable notes in Firestore.
 *
 * Notes form a tree: parentId points to immediate parent, rootId enables
 * single-query loading of all descendants. Indentation is derived from tree depth
 * (no tabs stored in Firestore content).
 *
 * Indentation is derived from tree depth (no tabs stored in Firestore content).
 */
export class NoteRepository {
  private readonly notesRef

  constructor(
    private readonly db: Firestore,
    private readonly auth: Auth,
  ) {
    this.notesRef = collection(db, 'notes')
  }

  private async logged<T>(operation: string, fn: () => Promise<T>): Promise<T> {
    try {
      return await fn()
    } catch (e) {
      console.error(`NoteRepository.${operation} failed:`, e)
      throw e
    }
  }

  private requireUserId(): string {
    const uid = this.auth.currentUser?.uid
    if (!uid) throw new Error('User not signed in')
    return uid
  }

  private noteRef(noteId: string): DocumentReference {
    return doc(this.notesRef, noteId)
  }

  /**
   * Mints a fresh note doc id client-side, no Firestore write. Used by the
   * copy-line-reference UI to resolve a sentinel head id to a real id at
   * copy time, so the clipboard never holds a sentinel that would dangle
   * if the user pastes before the originating line saves.
   */
  allocateNewBranchId(): string {
    return doc(this.notesRef).id
  }

  private baseNoteData(userId: string, content: string) {
    return {
      userId,
      content,
      updatedAt: serverTimestamp(),
    }
  }

  private newNoteData(userId: string, content: string, parentId?: string) {
    return {
      userId,
      content,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
      parentNoteId: parentId ?? null,
    }
  }

  // ── Load operations ─────────────────────────────────────────────────

  /**
   * Shared load path for [loadNoteAwait] and [loadNote].
   * Awaits [noteStore.awaitNoteLoaded] (which walks the full
   * `children` tree); on miss or timeout, falls through to a
   * one-shot Firestore read that bypasses NoteStore so an in-flight
   * partial tree can't poison the load.
   *
   * Orphan-bearing notes pay one extra `DOC_GET` per session-init
   * until the next save heals `children`. Tag:
   * `firestoreUsage.recordRead('loadNoteFullyAwait.firestoreOneShot')`.
   */
  private async loadNoteFullyAwait(noteId: string): Promise<Note> {
    // NB: requireUserId() is deferred to the Firestore fallback below, not
    // called here — the in-memory store-serve path needs no auth token, so a
    // note can be served during the optimistic pre-auth cache hydrate.

    if (!noteStore.isLoaded()) {
      let timer: ReturnType<typeof setTimeout> | undefined
      await Promise.race([
        noteStore.ensureLoaded().finally(() => clearTimeout(timer)),
        new Promise<void>((resolve) => { timer = setTimeout(resolve, NOTE_STORE_AWAIT_MS) }),
      ])
    }

    // Serve from the in-memory store whenever it holds the note. Only wait
    // (briefly) when the branch isn't present yet — a just-referenced id may be
    // arriving via a concurrent delta; a complete tree is served immediately.
    if (noteStore.isLoaded()) {
      if (!noteStore.getBranch(noteId)) {
        await noteStore.awaitNoteLoaded(noteId, LOADED_TREE_AWAIT_MS)
      }
      const rawNote = noteStore.getBranch(noteId)
      if (rawNote) {
        const storeNote = noteStore.getNote(noteId)
        if (storeNote?.lines) return storeNote
        // Reconstruction healed (lines null) or noteId isn't a top-level root,
        // so getNote() can't hand us per-line data. Reconstruct the healed
        // lines from the in-memory branch tree rather than re-reading Firestore:
        // once isLoaded(), `branches` is the authoritative full-pull data, so
        // this yields the same result the one-shot below would — without the
        // network round-trip. This was the recurring per-load cost paid by
        // every orphan-bearing note referenced by a view directive.
        const healedLines = noteStore.reconstructLinesFromCache(noteId)
        if (healedLines && healedLines.length > 0) {
          return branchToNote(rawNote, healedLines)
        }
      }
    }

    // The note isn't in the local cache — this is the only path that needs the
    // network, and thus a real authenticated uid.
    const userId = this.requireUserId()
    const docSnap = await getDoc(this.noteRef(noteId))
    firestoreUsage.recordRead('loadNoteFullyAwait.firestoreOneShot', 'DOC_GET')
    if (!docSnap.exists()) {
      return {
        id: noteId,
        userId,
        parentId: null,
        rootId: null,
        path: '',
        text: '',
        lines: [{ content: '', branchId: noteId }],
        state: null,
        showCompleted: true,
        tags: [],
        onceCache: {},
        createdAt: null,
        updatedAt: null,
        deletionBatchId: null,
      }
    }

    const branch = noteFromFirestore(docSnap.id, docSnap.data())
    const lines = await this.loadNoteLines(branch)
    return branchToNote(branch, lines)
  }

  /**
   * Editor session-init entry point. Returns the full [Note] — see
   * [loadNoteFullyAwait] for the wait + Firestore-bypass semantics.
   * Callers that only need lines pull `.lines` from the returned Note.
   */
  async loadNoteAwait(noteId: string): Promise<Note> {
    return this.logged('loadNoteAwait', async () => {
      return this.loadNoteFullyAwait(noteId)
    })
  }

  /**
   * Main editor load entry point. Returns the slim [NoteLoadResult]
   * (lines + isDeleted + showCompleted) — see [loadNoteFullyAwait] for
   * the wait + Firestore-bypass semantics.
   */
  async loadNote(noteId: string): Promise<NoteLoadResult> {
    return this.logged('loadNote', async () => {
      const note = await this.loadNoteFullyAwait(noteId)
      return {
        lines: note.lines ?? [{ content: '', branchId: noteId }],
        isDeleted: note.state === NoteState.DELETED,
        showCompleted: note.showCompleted,
      }
    })
  }

  /**
   * Loads note lines via the same parentId walk used by `reconstructNoteLines`.
   * Shares heal semantics with the reconstruction the store runs: orphans are
   * dropped, strays linked by parentId are appended, so the Firestore-fallback
   * load stays consistent with the reconstructed snapshot.
   */
  private async loadNoteLines(note: NoteBranch): Promise<NoteLine[]> {
    const userId = this.requireUserId()
    const descendantQuery = query(this.notesRef, where('rootNoteId', '==', note.id), where('userId', '==', userId))
    const descendantSnap = await getDocs(descendantQuery)
    firestoreUsage.recordRead('loadNoteLines', 'GET_DOCS', descendantSnap.size)

    const parsed = descendantSnap.docs.map((d) => noteFromFirestore(d.id, d.data()))
    // Include same-batch deleted descendants when the note itself is
    // deleted, mirroring the reconstruction the store runs. Live notes only
    // see live descendants.
    const noteDeleted = !isLive(note.state)
    const noteBatchId = note.deletionBatchId
    const descendants = parsed.filter(
      (n) =>
        isLive(n.state) ||
        (noteDeleted &&
          n.state === NoteState.DELETED &&
          noteBatchId !== null &&
          n.deletionBatchId === noteBatchId),
    )

    if (descendants.length === 0) {
      return [{ content: note.selfLine, branchId: note.id }]
    }

    const rawById = new Map<string, NoteBranch>([[note.id, note]])
    const childrenByParent = new Map<string, NoteBranch[]>()
    for (const d of descendants) {
      rawById.set(d.id, d)
      if (d.parentId != null) {
        const list = childrenByParent.get(d.parentId)
        if (list) list.push(d)
        else childrenByParent.set(d.parentId, [d])
      }
    }
    const [lines] = reconstructNoteLines(note, rawById, childrenByParent)
    return lines
  }

  /**
   * Loads all top-level notes with full content reconstructed.
   */
  async loadNotesWithFullContent(): Promise<Note[]> {
    return this.logged('loadNotesWithFullContent', async () => {
      const userId = this.requireUserId()
      const q = query(this.notesRef, where('userId', '==', userId))
      const snapshot = await getDocs(q)
      firestoreUsage.recordRead('loadNotesWithFullContent', 'GET_DOCS', snapshot.size)

      const allNotes = snapshot.docs
        .map((d) => noteFromFirestore(d.id, d.data()))
        .filter((n) => isLive(n.state))

      const topLevelNotes = allNotes.filter((n) => n.parentId == null)
      const rawById = new Map<string, NoteBranch>()
      const childrenByParent = new Map<string, NoteBranch[]>()
      for (const n of allNotes) {
        rawById.set(n.id, n)
        if (n.parentId != null) {
          const list = childrenByParent.get(n.parentId)
          if (list) list.push(n)
          else childrenByParent.set(n.parentId, [n])
        }
      }

      return topLevelNotes.map((branch) => {
        const [note] = reconstructNote(branch, rawById, childrenByParent)
        return note
      })
    })
  }

  async loadUserNotes(): Promise<NoteBranch[]> {
    return this.logged('loadUserNotes', async () => {
      const userId = this.requireUserId()
      const q = query(this.notesRef, where('userId', '==', userId))
      const snapshot = await getDocs(q)
      firestoreUsage.recordRead('loadUserNotes', 'GET_DOCS', snapshot.size)

      return snapshot.docs
        .map((d) => noteFromFirestore(d.id, d.data()))
        .filter((n) => n.parentId == null && isLive(n.state))
    })
  }

  async loadAllUserNotes(): Promise<NoteBranch[]> {
    return this.logged('loadAllUserNotes', async () => {
      const userId = this.requireUserId()
      const q = query(this.notesRef, where('userId', '==', userId))
      const snapshot = await getDocs(q)
      firestoreUsage.recordRead('loadAllUserNotes', 'GET_DOCS', snapshot.size)

      return snapshot.docs
        .map((d) => noteFromFirestore(d.id, d.data()))
        .filter((n) => n.parentId == null)
    })
  }

  async loadNoteById(noteId: string): Promise<NoteBranch | null> {
    return this.logged('loadNoteById', async () => {
      this.requireUserId()
      const docSnap = await getDoc(this.noteRef(noteId))
      firestoreUsage.recordRead('loadNoteById', 'DOC_GET')
      if (!docSnap.exists()) return null
      return noteFromFirestore(docSnap.id, docSnap.data())
    })
  }

  async isNoteDeleted(noteId: string): Promise<boolean> {
    return this.logged('isNoteDeleted', async () => {
      this.requireUserId()
      const docSnap = await getDoc(this.noteRef(noteId))
      firestoreUsage.recordRead('isNoteDeleted', 'DOC_GET')
      if (!docSnap.exists()) return false
      return docSnap.data().state === NoteState.DELETED
    })
  }

  // ── Save operations ─────────────────────────────────────────────────

  /**
   * Saves a note with tree structure derived from tab-indented lines.
   * Returns a map of line indices to newly created note IDs.
   *
   * [childrenBases] is the `children` snapshot the editor captured at
   * edit-session start (root + every live descendant, keyed by id), used by
   * [planSave] for a 3-way merge at every depth so concurrent edits from
   * other clients aren't silently overwritten. Pass `null` only at startup
   * paths that have no edit-session anchor (no merges happen).
   */
  async saveNote(
    noteId: string,
    trackedLines: NoteLine[],
    childrenBases: Map<string, string[]> | null,
    deletionSources: Map<string, DeletionSource> = new Map(),
  ): Promise<SaveResult> {
    return this.logged('saveNote', async () => {
      console.debug(`[NoteRepository] saveNote(${noteId}): start (${trackedLines.length} lines)`)
      if (trackedLines.length === 0) {
        return { createdBranchIds: new Map(), postSaveChildren: new Map() }
      }
      const userId = this.requireUserId()
      // Single-note save: no cross-session reparent coordination needed.
      const ctx: SaveContext = {
        userId,
        pendingCuts: noteStore.getPendingCuts(),
        globalSurvivingBranchIds: new Set(),
        deletionSources,
      }
      const plan = this.planSave({ noteId, trackedLines, childrenBases: childrenBases }, ctx)
      const cutDeleteOps = this.buildCutDeleteOps([plan.survivingBranchIds], ctx)
      await this.commitInBatches('saveNote', [...plan.ops, ...cutDeleteOps.ops])
      for (const id of cutDeleteOps.committedCutIds) noteStore.clearPendingCut(id)
      return {
        createdBranchIds: plan.createdBranchIds,
        postSaveChildren: plan.postSaveChildren,
      }
    })
  }

  /**
   * Saves multiple notes atomically as a single Firestore batch (chunked at
   * 500 ops). Use when more than one note has unsaved edits — e.g. main
   * editor + dirty inline view-directive sessions — so partial commits can't
   * leave the user with stale content in some notes and saved content in
   * others. Returns per-noteId line-index→new-id maps.
   */
  async saveNotes(
    items: SaveItem[],
  ): Promise<Map<string, SaveResult>> {
    return this.logged('saveNotes', async () => {
      console.debug(`[NoteRepository] saveNotes: start (${items.length} items: ${items.map(i => i.noteId).join(',')})`)
      if (items.length === 0) return new Map()
      const userId = this.requireUserId()
      // Pre-compute the union of real branchIds claimed across every session's
      // trackedLines so each session's planSave can exclude them from
      // toDelete — see SaveContext.globalSurvivingBranchIds for the race this
      // prevents.
      const globalSurvivingBranchIds = new Set<string>()
      for (const item of items) {
        for (const line of item.trackedLines) {
          if (isRealBranchId(line.branchId)) globalSurvivingBranchIds.add(line.branchId!)
        }
      }
      const baseCtx: SaveContext = {
        userId,
        pendingCuts: noteStore.getPendingCuts(),
        globalSurvivingBranchIds: globalSurvivingBranchIds,
        deletionSources: new Map(),
      }
      const plans = items
        .filter((item) => item.trackedLines.length > 0)
        .map((item) =>
          this.planSave(item, {
            ...baseCtx,
            deletionSources: item.deletionSources ?? new Map(),
          }),
        )
      const cutDeleteOps = this.buildCutDeleteOps(plans.map((p) => p.survivingBranchIds), baseCtx)
      const allOps = plans.flatMap((p) => p.ops).concat(cutDeleteOps.ops)
      await this.commitInBatches('saveNotes', allOps)
      for (const id of cutDeleteOps.committedCutIds) noteStore.clearPendingCut(id)
      const result = new Map<string, SaveResult>()
      for (const plan of plans) {
        result.set(plan.noteId, {
          createdBranchIds: plan.createdBranchIds,
          postSaveChildren: plan.postSaveChildren,
        })
      }
      return result
    })
  }

  /**
   * For each pendingCut whose lineId isn't a survivor in any of [survivingIdSets]
   * (i.e., not being revived as a child of some destination note in this batch),
   * append a `state='cut-delete'` write so the line is parked rather than left
   * orphaned in its old parent's tree. Returns every input id in
   * [committedCutIds] — including ids whose underlying doc has vanished from
   * NoteStore (where [buildStateChangeOps] silently skipped the write) — so
   * the cut buffer is fully drained on commit and doesn't leak phantoms.
   */
  private buildCutDeleteOps(
    survivingIdSets: Set<string>[],
    ctx: SaveContext,
  ): { ops: BatchWriteOp[]; committedCutIds: string[] } {
    // Partition pendingCuts: ids being revived in this batch (skip the
    // cut-delete write but still clear from buffer) vs ids needing parking.
    const idsToPark: string[] = []
    const committedCutIds: string[] = []
    for (const [lineId] of ctx.pendingCuts) {
      committedCutIds.push(lineId)
      const reviving = survivingIdSets.some((s) => s.has(lineId))
      // The destination's planSave writes state=null for revived ids; we
      // only need to schedule the cut-delete write for the rest.
      if (!reviving) idsToPark.push(lineId)
    }
    const ops = this.buildStateChangeOps(idsToPark, NoteState.CUT_DELETE)
    return { ops, committedCutIds }
  }

  /**
   * Phase 6 flip (F1) save-boundary shadow check. Compares the pointer-derived
   * parent (threaded from the editor's `parentBranchId` chain) against the tab
   * derivation `planSave` reads today, on a real save, AFTER `resolveBranchIds`.
   * Throws when the throwing oracle is enabled (tests — fail fast); otherwise
   * records to the mismatch store (real-data soak; never crashes a live save).
   * Removed with the tab derivation at the reader flip (F2).
   */
  private crossCheckSaveBoundaryParents(
    noteId: string,
    linesToSave: NoteLine[],
    tabParentOfLine: number[],
    pointerParentOfLine: number[],
  ): void {
    const violations: ParentBranchIdViolation[] = []
    for (let i = 1; i < linesToSave.length; i++) {
      if (tabParentOfLine[i] !== pointerParentOfLine[i]) {
        violations.push({
          index: i,
          text: linesToSave[i]!.content,
          expected: `line ${tabParentOfLine[i]}`,
          actual: `line ${pointerParentOfLine[i]}`,
        })
      }
    }
    if (violations.length === 0) return
    if (isStructuralParentOracleEnabled()) {
      const v = violations[0]!
      throw new Error(
        `[save-boundary] note ${noteId} line ${v.index} (${JSON.stringify(v.text)}): ` +
          `pointer parent ${v.actual} disagrees with tab derivation ${v.expected}`,
      )
    }
    structuralMismatchStore.record(noteId, violations, 'save-boundary')
  }

  /**
   * Builds the writes for a single-note save without committing them. Shared
   * by [saveNote] (single note) and [saveNotes] (combined
   * batch). Assertions throw inline so a bad item in a multi-note save aborts
   * the whole batch before any commit.
   *
   * [item.childrenBases], when non-null, is the `children` snapshot the
   * editor observed at edit-session start (root + every live descendant);
   * used to 3-way merge against the current remote at every depth so
   * concurrent edits from other clients aren't silently overwritten.
   * [ctx.pendingCuts] is the editor's cut buffer; planSave excludes its
   * keys from soft-delete so cross-note moves aren't lost when this note's
   * save runs ahead of the destination's.
   */
  private planSave(
    item: SaveItem,
    ctx: SaveContext,
  ): SavePlan {
    const { userId, pendingCuts } = ctx
    const { noteId, trackedLines, childrenBases } = item
    this.assertNoteStoreLoaded('saveNote', noteId)
    this.warnIfDescendantsLikelyStale('saveNote', noteId)

    const parentRef = this.noteRef(noteId)
    const rootContent = trackedLines[0]!.content.replace(/^\t+/, '')
    const linesToSave = trackedLines

    // Pre-allocate refs for sentinel lines — they mark "new doc, needs
    // allocation" (typed/paste/split). Real ids refer to existing docs.
    const newRefs = new Map<number, DocumentReference>()
    for (let i = 1; i < linesToSave.length; i++) {
      if (!isRealBranchId(linesToSave[i]!.branchId)) {
        newRefs.set(i, doc(this.notesRef))
      }
    }

    function effectiveId(lineIndex: number): string {
      if (lineIndex === 0) return noteId
      if (isRealBranchId(linesToSave[lineIndex]!.branchId)) return linesToSave[lineIndex]!.branchId!
      return newRefs.get(lineIndex)!.id
    }

    // Empty lines don't push the indent stack — indented children below
    // them attach to the last content-bearing ancestor.
    const tabParentOfLine = new Array<number>(linesToSave.length).fill(0)
    const stack: { depth: number; lineIndex: number }[] = [{ depth: 0, lineIndex: 0 }]

    for (let i = 1; i < linesToSave.length; i++) {
      const tabMatch = linesToSave[i]!.content.match(/^\t*/)
      const depth = tabMatch ? tabMatch[0]!.length : 0
      const content = linesToSave[i]!.content.replace(/^\t+/, '')

      while (stack.length > 1 && stack[stack.length - 1]!.depth >= depth) {
        stack.pop()
      }
      tabParentOfLine[i] = stack[stack.length - 1]!.lineIndex
      if (content !== '') {
        stack.push({ depth, lineIndex: i })
      }
    }

    // Phase 6 flip (F1). The editor threads each line's structural parent as a
    // positional index (`NoteLine.parentIndex`) from its `parentBranchId` chain.
    // When present on every line, cross-check it against the tab derivation on
    // THIS real save — the one surface the per-mutation `notifyChange` oracle
    // can't see (it runs pre-`resolveBranchIds`, on `LineState` not `NoteLine`).
    // For whitelisted canary notes, WRITE parents from the pointer; every other
    // note keeps writing from tabs (byte-identical). `childrenOfLine` is built
    // from whichever source we write, so the two stay internally consistent.
    const pointerParentOfLine = pointerParentIndices(linesToSave)
    if (pointerParentOfLine) {
      this.crossCheckSaveBoundaryParents(noteId, linesToSave, tabParentOfLine, pointerParentOfLine)
    }
    const parentOfLine =
      pointerParentOfLine && structuralWriteWhitelist.has(noteId)
        ? pointerParentOfLine
        : tabParentOfLine

    const childrenOfLine = linesToSave.map(() => [] as string[])
    for (let i = 1; i < linesToSave.length; i++) {
      childrenOfLine[parentOfLine[i]!]!.push(effectiveId(i))
    }

    // Pull existing descendants from in-memory NoteStore — the listener
    // already mirrors Firestore truth, so the save no longer pays a
    // descendant-collection read on every commit.
    const existingDescendantIds = noteStore.getDescendantBranchIds(noteId)

    // Compute surviving IDs upfront so the content-drop guard can run
    // before any batch work; matches the Android save path.
    const survivingBranchIds = new Set<string>()
    for (let i = 1; i < linesToSave.length; i++) {
      survivingBranchIds.add(effectiveId(i))
    }
    // Subtrees a concurrent client added — at any depth — since the editor
    // captured [childrenBases] aren't represented in our trackedLines. Without
    // this, the soft-delete pass would wipe their work. Captured for reuse below:
    // the same set drives both survival AND the stray re-link (self-heal).
    const concurrentSurvivors = findConcurrentSubtree(childrenBases, existingDescendantIds, (n) => noteStore.getBranch(n))
    for (const id of concurrentSurvivors) {
      survivingBranchIds.add(id)
    }
    // Cut lines awaiting paste in this session aren't local survivors here,
    // but their destination's planSave (or saveNotes' cut-delete pass)
    // handles them — exclude from toDelete so this save doesn't soft-delete
    // a line that's being moved cross-note. globalSurvivingBranchIds covers the
    // case where the cut buffer was already drained by tryReclaim at paste
    // time but the destination still claims the line in this batch.
    const toDelete = new Set<string>()
    for (const id of existingDescendantIds) {
      if (survivingBranchIds.has(id)) continue
      if (pendingCuts.has(id)) continue
      if (ctx.globalSurvivingBranchIds.has(id)) continue
      toDelete.add(id)
    }

    this.assertNotContentDrop(noteId, trackedLines, linesToSave, existingDescendantIds, survivingBranchIds, toDelete)

    // Fix parent cycles: if this note's parent chain loops back
    // to itself, clear parentId/rootId to make it a root note.
    const hasCycle = this.hasParentCycle(noteId)

    // Pre-compute skips: any merge write whose payload already matches
    // in-memory state would be a no-op write. Skipping it saves the doc
    // write AND the listener echo/fresh reads it would trigger across
    // all clients listening to the notes collection.
    // 3-way merge of `children` runs uniformly at the root and every
    // real-id descendant: combine our local children list with the doc's
    // remote `children` using its base from edit-session start. Picks
    // up concurrent additions by other clients and respects their removals.
    // Sentinel (new) lines have no remote — fall through to the local list.
    const mergedContained: string[][] = childrenOfLine.map((local, i) => {
      if (i > 0 && !isRealBranchId(linesToSave[i]!.branchId)) return local
      const id = effectiveId(i)
      const base = childrenBases?.get(id) ?? null
      const remote = noteStore.getBranch(id)?.children ?? []
      // Keep our own live strays: a local child whose doc is still alive and still
      // parented here was clobbered out of remote by a stale write, not deleted —
      // the merge must not drop it (that's how the originator re-links it in place).
      const keep = new Set(local.filter((c) => existingDescendantIds.has(c) && noteStore.getBranch(c)?.parentId === id))
      return mergeContainedNotes(local, base, remote, keep)
    })

    // NOTE: a concurrent survivor that isn't one of our tracked lines (a "stray"
    // dropped from its parent's `children` by a stale-remote merge) is deliberately
    // NOT re-linked here. Under the concurrent-edit protocol the client that saved
    // over it (the "winner") leaves it alone; the ORIGINATOR — whose editor still
    // holds the line in its correct position — re-saves and re-links it in place
    // (ownership-gated auto-heal in the editor layer). Re-linking it here would
    // append it in the wrong spot. It stays a live orphan (survival above keeps it
    // from being soft-deleted) until its originator heals it.
    const existingRoot = noteStore.getBranch(noteId)
    const rootUnchanged =
      !hasCycle &&
      existingRoot != null &&
      existingRoot.selfLine === rootContent &&
      stringArraysEqual(existingRoot.children, mergedContained[0]!) &&
      existingRoot.state == null
    const descendantSkipped = new Set<number>()
    for (let i = 1; i < linesToSave.length; i++) {
      if (!isRealBranchId(linesToSave[i]!.branchId)) continue
      const existing = noteStore.getBranch(effectiveId(i))
      const newContent = linesToSave[i]!.content.replace(/^\t+/, '')
      const newParentId = effectiveId(parentOfLine[i]!)
      if (
        existing != null &&
        existing.selfLine === newContent &&
        existing.parentId === newParentId &&
        existing.rootId === noteId &&
        stringArraysEqual(existing.children, mergedContained[i]!) &&
        existing.state == null
      ) {
        descendantSkipped.add(i)
      }
    }

    // F1 flip: on a canary write, record which save-path shapes were exercised so
    // Admin → Coverage doubles as the F1 checklist. Only runs when this note is
    // whitelisted (pointer was the write source) — i.e. dev/debug only.
    if (pointerParentOfLine && structuralWriteWhitelist.has(noteId)) {
      recordF1SaveCoverage(noteId, linesToSave, parentOfLine, childrenOfLine, mergedContained, descendantSkipped, toDelete)
    }

    const skippedUnchanged = (rootUnchanged ? 1 : 0) + descendantSkipped.size
    if (skippedUnchanged > 0) {
      const writeCount =
        (rootUnchanged ? 0 : 1) +
        (linesToSave.length - 1 - descendantSkipped.size) +
        toDelete.size
      console.log(
        `saveNote(${noteId}): skipped ${skippedUnchanged} unchanged docs of ${linesToSave.length}, writing ${writeCount}`,
      )
    }
    if (typeof localStorage !== 'undefined' && localStorage.getItem('taskbrainDebugSaves') === '1') {
      const lineDump = linesToSave.map((l, i) => {
        const eid = effectiveId(i)
        const skipped = i === 0 ? rootUnchanged : descendantSkipped.has(i)
        return `  [${i}] eid=${eid} content=${JSON.stringify(l.content.slice(0, 40))} ` +
          `parentLine=${parentOfLine[i]} children=[${childrenOfLine[i]!.join(',')}] skip=${skipped}`
      }).join('\n')
      const existingContained = existingDescendantIds.size > 0
        ? Array.from(existingDescendantIds).slice(0, 20).join(',') + (existingDescendantIds.size > 20 ? `+${existingDescendantIds.size - 20}` : '')
        : '(none)'
      console.log(
        `[debugSave] saveNote(${noteId})\n` +
        lineDump + '\n' +
        `  existingDescendants=[${existingContained}]\n` +
        `  toDelete=[${Array.from(toDelete).join(',')}]`
      )
    }

    const ops: BatchWriteOp[] = []

    if (!rootUnchanged) {
      const rootBase = childrenBases?.get(noteId) ?? null
      const rootData: Record<string, unknown> = {
        ...this.baseNoteData(userId, rootContent),
        containedNotes: mergedContained[0]!,
      }
      // Stamp containedNotesBase only when an anchor was recorded — skipping
      // when null avoids writing a tautological field on legacy paths that
      // don't track an edit-session anchor.
      if (rootBase != null) rootData.containedNotesBase = rootBase
      if (hasCycle) {
        rootData.parentNoteId = null
        rootData.rootNoteId = null
      }
      ops.push({ ref: parentRef, data: rootData, merge: true })
    }

    for (let i = 1; i < linesToSave.length; i++) {
      if (descendantSkipped.has(i)) continue
      const content = linesToSave[i]!.content.replace(/^\t+/, '')
      const id = effectiveId(i)
      const parentId = effectiveId(parentOfLine[i]!)

      if (isRealBranchId(linesToSave[i]!.branchId)) {
        const base = childrenBases?.get(id) ?? null
        const data: Record<string, unknown> = {
          content,
          parentNoteId: parentId,
          rootNoteId: noteId,
          containedNotes: mergedContained[i]!,
          state: null, // Clear deleted state for reparented notes
          updatedAt: serverTimestamp(),
        }
        if (base != null) data.containedNotesBase = base
        // A real id whose doc doesn't exist yet was pre-allocated without a save
        // (e.g. copy-reference on an unsaved line: newNoteRef().id). This merge
        // write CREATES the doc, so it must carry userId (+createdAt) or the
        // Firestore `create` rule denies it in prod. Genuinely-existing docs
        // already own their userId and take the plain update.
        if (noteStore.getBranch(id) == null) {
          data.userId = userId
          data.createdAt = serverTimestamp()
        }
        ops.push({ ref: this.noteRef(id), data, merge: true })
      } else {
        ops.push({
          ref: newRefs.get(i)!,
          data: {
            userId,
            content,
            parentNoteId: parentId,
            rootNoteId: noteId,
            containedNotes: mergedContained[i]!,
            createdAt: serverTimestamp(),
            updatedAt: serverTimestamp(),
          },
          merge: false,
        })
      }
    }

    // Soft-delete removed notes. Preserve parentId/rootId so the
    // deleted-notes view can distinguish removed child lines (have a parent)
    // from deleted top-level notes (don't). Group by deletion source so each
    // source within this save gets its own batchId; lines without a recorded
    // source fall back to UNKNOWN (an `unknown_*` batchId in the data flags
    // an uninstrumented removal path — drive to zero).
    const batchIdsBySource = new Map<DeletionSource, string>()
    for (const id of toDelete) {
      const source = ctx.deletionSources.get(id) ?? DeletionSource.UNKNOWN
      let batchId = batchIdsBySource.get(source)
      if (!batchId) {
        batchId = newDeletionBatchId(source)
        batchIdsBySource.set(source, batchId)
      }
      ops.push({
        ref: this.noteRef(id),
        data: {
          state: NoteState.DELETED,
          deletionBatchId: batchId,
          updatedAt: serverTimestamp(),
        },
        merge: true,
      })
    }

    const createdBranchIds = new Map<number, string>()
    for (const [lineIndex, ref] of newRefs) {
      createdBranchIds.set(lineIndex, ref.id)
    }
    const postSaveChildren = new Map<string, string[]>()
    postSaveChildren.set(noteId, mergedContained[0]!)
    for (let i = 1; i < linesToSave.length; i++) {
      postSaveChildren.set(effectiveId(i), mergedContained[i]!)
    }

    assertPlanInvariants(noteId, linesToSave, toDelete, effectiveId)
    return { noteId, ops, createdBranchIds: createdBranchIds, survivingBranchIds: survivingBranchIds, postSaveChildren: postSaveChildren }
  }

  /**
   * Build merge writes that flip `state` for each id. Skips ids absent
   * from NoteStore (defends against the doc being hard-deleted between
   * caller's id-collection and write). Shared by softDeleteNote,
   * undeleteNote, restoreCutDeletedNotes, and buildCutDeleteOps.
   */
  private buildStateChangeOps(
    ids: Iterable<string>,
    newState: string | null,
    deletionBatchId: string | null = null,
  ): BatchWriteOp[] {
    // Stamp `deletionBatchId` only when entering DELETED; clear it on any
    // other transition (LIVE on undelete, CUT_DELETE on park) so a
    // subsequent re-delete starts a fresh batch.
    const data: Record<string, unknown> =
      newState === NoteState.DELETED && deletionBatchId != null
        ? {
            state: newState,
            deletionBatchId,
            updatedAt: serverTimestamp(),
          }
        : newState === NoteState.DELETED
          ? {
              state: newState,
              updatedAt: serverTimestamp(),
            }
          : {
              state: newState,
              deletionBatchId: null,
              updatedAt: serverTimestamp(),
            }
    const ops: BatchWriteOp[] = []
    for (const id of ids) {
      if (!noteStore.getBranch(id)) continue
      ops.push({ ref: this.noteRef(id), data, merge: true })
    }
    return ops
  }

  private async commitInBatches(operation: string, ops: BatchWriteOp[]): Promise<void> {
    if (ops.length === 0) return
    for (let i = 0; i < ops.length; i += MAX_BATCH_SIZE) {
      const chunk = ops.slice(i, i + MAX_BATCH_SIZE)
      const batch = writeBatch(this.db)
      for (const op of chunk) {
        if (op.merge) {
          batch.set(op.ref, op.data, { merge: true })
        } else {
          batch.set(op.ref, op.data)
        }
      }
      await batch.commit()
      firestoreUsage.recordWrite(operation, 'BATCH_COMMIT', chunk.length)
    }
    // One bump per logical batch — fire-and-forget; the save returns
    // without waiting on the user-doc write to land.
    void UserDocSignal.bump(this.db, this.requireUserId(), 'NOTES')
  }

  /**
   * Hard guard for ops that read descendants from NoteStore. Throws a
   * `NoteStoreNotLoadedError` (with auto-captured stack) when violated; the
   * `logged()` wrapper prints message+stack to the console and the message
   * propagates to the caller's error UI (saveError banner / list error row).
   */
  private assertNoteStoreLoaded(operation: string, noteId: string): void {
    if (noteStore.isLoaded()) return
    throw new NoteStoreNotLoadedError(operation, noteId)
  }

  /**
   * Content-drop guard: aborts the save if it would soft-delete more than
   * half of the note's directly-declared `children` children. Mirrors
   * the Android guard. Defends against an editor bug or partial-sync window
   * dropping line identities and accidentally wiping the user's content.
   *
   * Compares against `children ∩ existingDescendants`, ignoring orphan
   * refs (declared but not in branches) so a save of an auto-healed note
   * doesn't false-trip.
   */
  private assertNotContentDrop(
    noteId: string,
    originalTrackedLines: NoteLine[],
    linesToSave: NoteLine[],
    existingDescendantIds: Set<string>,
    survivingBranchIds: Set<string>,
    toDelete: Set<string>,
  ): void {
    const storeNote = noteStore.getNote(noteId)
    const rootBranch = noteStore.getBranch(noteId)
    const declaredContainedNotes = new Set(rootBranch?.children ?? [])
    const realContainedNotes = new Set<string>()
    for (const id of declaredContainedNotes) {
      if (existingDescendantIds.has(id)) realContainedNotes.add(id)
    }
    const orphanRefs: string[] = []
    for (const id of declaredContainedNotes) {
      if (!existingDescendantIds.has(id)) orphanRefs.push(id)
    }
    if (orphanRefs.length > 0) {
      console.warn(
        `saveNote(${noteId}): ignoring ${orphanRefs.length} orphan ` +
        `children refs for content-drop guard (no live child): ` +
        `[${orphanRefs.join(', ')}]`,
      )
    }
    // Count children this save will ACTUALLY soft-delete — i.e. those in the
    // real `toDelete` set. Using `children − survivors` instead over-counts:
    // a child that's parked in the cut buffer (pendingCuts) or preserved as a
    // concurrent subtree is not a survivor here, yet it's excluded from
    // `toDelete` and won't be deleted. Cutting a majority of a note's top-level
    // children (a legitimate move, pending paste) was tripping this guard and
    // hard-blocking every autosave of the source note. `toDelete` already
    // encodes every "this line is safe" exclusion, so intersect with it.
    const directToDelete = new Set<string>()
    for (const id of realContainedNotes) {
      if (toDelete.has(id)) directToDelete.add(id)
    }
    if (realContainedNotes.size < 3) return
    if (directToDelete.size <= realContainedNotes.size / 2) return

    const diagnostics = buildContentDropDiagnostics(
      noteId, originalTrackedLines, linesToSave, existingDescendantIds, survivingBranchIds, toDelete, storeNote, rootBranch,
    )
    console.error(diagnostics)
    const summary =
      `would delete ${toDelete.size} of ${existingDescendantIds.size} child notes ` +
      `(saving ${linesToSave.length} lines)`
    // Persist the failure (dev/debug only) so it survives a reload and can be
    // read from Admin → Guard failures long after the console is gone. The
    // guard itself runs in every build; only this diagnostic capture is
    // dev-gated. Mirror: Android planSave.
    if (import.meta.env.DEV) {
      contentGuardFailureStore.record(noteId, summary, diagnostics)
    }
    throw new ContentDropAbortError(
      `Save aborted: ${summary}. ` +
      `This was blocked to prevent data loss. ` +
      `Your note content is still safe — please save again. ` +
      `Open devtools console for full diagnostics.`,
    )
  }

  /**
   * Soft guard: detect the brief race window where a note's `children`
   * declares children whose docs haven't arrived in the listener's snapshot
   * yet. Save would proceed with an incomplete descendant set, so we warn the
   * user (banner via `noteStore.raiseWarning`) and log a full diagnostic with
   * stack to the console for debugging.
   */
  private warnIfDescendantsLikelyStale(operation: string, noteId: string): void {
    const rawNote = noteStore.getBranch(noteId)
    if (!rawNote) return
    const declared = rawNote.children ?? []
    if (declared.length === 0) return

    const missing: string[] = []
    for (const id of declared) {
      if (!noteStore.getBranch(id)) missing.push(id)
    }
    if (missing.length === 0) return

    const stack = new Error().stack ?? '(stack unavailable)'
    const sampleIds = missing.slice(0, 5).join(', ')
    const ellipsis = missing.length > 5 ? `, ... (+${missing.length - 5} more)` : ''
    console.warn(
      `[NoteStore stale] ${operation}(noteId=${noteId}): ${rawNote.id} declares ` +
      `${declared.length} child note(s) but ${missing.length} are not in the ` +
      `local store yet: [${sampleIds}${ellipsis}]. The descendant set used ` +
      `for soft-delete tracking may be incomplete; if any of these were ` +
      `removed in this save, their old docs will remain active until the ` +
      `next save after the listener catches up.\n\nStack:\n${stack}`,
    )
    noteStore.raiseWarning(
      `Note has ${missing.length} child note(s) not yet visible in the local ` +
      `store; recent edits may not be fully synced. ` +
      `Open devtools console for full diagnostic.`,
    )
  }

  private hasParentCycle(noteId: string): boolean {
    const visited = new Set<string>()
    let current: string | null = noteId
    while (current) {
      if (visited.has(current)) return true
      visited.add(current)
      current = noteStore.getBranch(current)?.parentId ?? null
    }
    return false
  }

  /**
   * Saves a note with full multi-line content.
   * Used for inline editing of notes within view directives.
   */
  async saveNoteFromText(
    noteId: string,
    text: string,
    editorBranchIds?: (string | null)[],
  ): Promise<Map<number, string>> {
    return this.logged('saveNoteFromText', async () => {
      console.debug(`[NoteRepository] saveNoteFromText(${noteId}): start (${text.length} chars)`)
      const trackedLines = await this.prepareInlineEditTrackedLines(
        noteId, text, 'saveNoteFromText', editorBranchIds,
      )
      // No edit-session anchor on this legacy path — skip the 3-way merge.
      const result = await this.saveNote(noteId, trackedLines, null)
      return result.createdBranchIds
    })
  }

  /**
   * Builds tracked lines for an inline-edited note by matching its flat
   * editor content against the existing tree (preserving grandchild
   * relationships). Mirrors the load+match step inside [saveNoteFromText].
   * Exposed so callers can pre-build planning input for [saveNotes]
   * without committing each session separately. Falls back to a Firestore
   * read when the note isn't in NoteStore yet (post-create, pre-listener).
   */
  async prepareInlineEditTrackedLines(
    noteId: string,
    newContent: string,
    operation: string,
    editorBranchIds?: (string | null)[],
  ): Promise<NoteLine[]> {
    this.requireUserId()
    this.assertNoteStoreLoaded(operation, noteId)
    this.warnIfDescendantsLikelyStale(operation, noteId)

    const existingLines = noteStore.getNote(noteId)?.lines
      ?? (await this.loadNote(noteId)).lines

    return matchLinesToIds(noteId, existingLines, newContent.split('\n'), editorBranchIds)
  }

  async createNote(): Promise<string> {
    return this.logged('createNote', async () => {
      const userId = this.requireUserId()
      const data = this.newNoteData(userId, '')
      const ref = await addDoc(this.notesRef, data)
      firestoreUsage.recordWrite('createNote', 'SET')
      void UserDocSignal.bump(this.db, userId, 'NOTES')
      return ref.id
    })
  }

  /**
   * Creates a new multi-line note with tree structure derived from indentation.
   */
  async createMultiLineNote(content: string): Promise<string> {
    return this.logged('createMultiLineNote', async () => {
      const userId = this.requireUserId()
      return this.createMultiLineNoteInner(userId, content)
    })
  }

  private async createMultiLineNoteInner(
    userId: string,
    content: string,
  ): Promise<string> {
      const lines = content.split('\n')
      const firstLine = (lines[0] ?? '').replace(/^\t+/, '')
      const childLines = lines.slice(1)

      if (childLines.length === 0 || childLines.every((l) => l.replace(/^\t+/, '') === '')) {
        const data = this.newNoteData(userId, firstLine)
        const ref = await addDoc(this.notesRef, data)
        firestoreUsage.recordWrite('createMultiLineNote', 'SET')
        void UserDocSignal.bump(this.db, userId, 'NOTES')
        return ref.id
      }

      const parentRef = doc(this.notesRef)

      interface NodeInfo {
        ref: DocumentReference
        content: string
        parentId: string
        children: string[]
      }

      const nodes: NodeInfo[] = []
      const rootChildren: string[] = []

      const stack: { depth: number; id: string; children: string[] }[] = [
        { depth: 0, id: parentRef.id, children: rootChildren },
      ]

      for (let i = 1; i < lines.length; i++) {
        const tabMatch = lines[i]!.match(/^\t*/)
        const depth = tabMatch ? tabMatch[0]!.length : 0
        const lineContent = lines[i]!.replace(/^\t+/, '')

        while (stack.length > 1 && stack[stack.length - 1]!.depth >= depth) {
          stack.pop()
        }
        const parent = stack[stack.length - 1]!

        // Empty lines don't push the indent stack — children below attach
        // to the last content-bearing ancestor.
        const ref = doc(this.notesRef)
        const nodeChildren: string[] = []
        nodes.push({ ref, content: lineContent, parentId: parent.id, children: nodeChildren })
        parent.children.push(ref.id)
        if (lineContent !== '') {
          stack.push({ depth, id: ref.id, children: nodeChildren })
        }
      }

      const batch = writeBatch(this.db)

      batch.set(parentRef, {
        ...this.newNoteData(userId, firstLine),
        containedNotes: rootChildren,
      })

      for (const node of nodes) {
        batch.set(node.ref, {
          userId,
          content: node.content,
          parentNoteId: node.parentId,
          rootNoteId: parentRef.id,
          containedNotes: node.children,
          createdAt: serverTimestamp(),
          updatedAt: serverTimestamp(),
        })
      }

      await batch.commit()
      // Root note + N descendants written in a single batch.
      firestoreUsage.recordWrite('createMultiLineNote', 'BATCH_COMMIT', nodes.length + 1)
      void UserDocSignal.bump(this.db, userId, 'NOTES')
      return parentRef.id
  }

  // ── Delete/restore operations ───────────────────────────────────────

  /**
   * Soft-deletes a note and all its descendants.
   */
  async softDeleteNote(noteId: string): Promise<void> {
    return this.logged('softDeleteNote', async () => {
      console.debug(`[NoteRepository] softDeleteNote(${noteId}): start`)
      this.requireUserId()
      this.assertNoteStoreLoaded('softDeleteNote', noteId)
      this.warnIfDescendantsLikelyStale('softDeleteNote', noteId)
      const idsToDelete = new Set([noteId, ...noteStore.getDescendantBranchIds(noteId)])
      const batchId = newDeletionBatchId(DeletionSource.WHOLE_NOTE)
      const ops = this.buildStateChangeOps(idsToDelete, NoteState.DELETED, batchId)
      await this.commitInBatches('softDeleteNote', ops)
    })
  }

  /**
   * Hard-deletes every note already in soft-deleted state (root + descendant
   * docs are all flagged when softDeleteNote runs, so a single
   * `state == "deleted"` query catches the whole tree). Returns the number of
   * docs removed. Chunks at the 500-op Firestore batch limit.
   *
   * Irreversible — callers should confirm before invoking.
   */
  async hardDeleteAllSoftDeleted(): Promise<number> {
    return this.logged('hardDeleteAllSoftDeleted', async () => {
      const userId = this.requireUserId()
      const q = query(
        this.notesRef,
        where('state', '==', NoteState.DELETED),
        where('userId', '==', userId),
      )
      const snap = await getDocs(q)
      firestoreUsage.recordRead('hardDeleteAllSoftDeleted', 'GET_DOCS', snap.size)
      if (snap.empty) return 0

      for (let i = 0; i < snap.docs.length; i += MAX_BATCH_SIZE) {
        const chunk = snap.docs.slice(i, i + MAX_BATCH_SIZE)
        const batch = writeBatch(this.db)
        for (const d of chunk) {
          batch.delete(d.ref)
        }
        await batch.commit()
        firestoreUsage.recordWrite('hardDeleteAllSoftDeleted', 'BATCH_COMMIT', chunk.length)
      }
      // Hard-deleted docs vanish — the delta pull can't observe their absence
      // (it filters by `updatedAt > lastSync` and the docs are gone). Remove
      // them from this client's local branches so the UI updates immediately;
      // other clients pick up the divergence at the next count() detection.
      noteStore.removeFromRawNotes(snap.docs.map((d) => d.id))
      // Bump for consistency with the "every notes write triggers a pull"
      // contract; remote clients' pulls return empty for these ids (cheap),
      // and the resulting count-detection on their next foreground catches
      // the divergence.
      void UserDocSignal.bump(this.db, userId, 'NOTES')
      return snap.size
    })
  }

  /**
   * Restores a deleted note and the descendants from the same delete batch.
   * Older-deleted descendants (different deletionBatchId) stay deleted —
   * they weren't part of this delete operation, so bringing them back
   * would resurrect notes the user removed earlier on purpose. Legacy
   * deleted notes with no batchId fall back to restoring all descendants
   * so behavior pre-batchId is preserved.
   *
   * Reads root + descendants from Firestore — NOT from NoteStore. The
   * Firestore listener that updates NoteStore can lag the actual Firestore
   * state by a snapshot tick. A user clicking Restore right after Delete
   * can observe a stale NoteStore where the just-committed softDelete
   * hasn't propagated; rootBatchId would read as null, falling into the
   * legacy "restore everything" path and resurrecting older-deleted
   * descendants. One extra doc read + one descendant query per restore is
   * a fine cost for race-free correctness.
   */
  async undeleteNote(noteId: string): Promise<void> {
    return this.logged('undeleteNote', async () => {
      console.debug(`[NoteRepository] undeleteNote(${noteId}): start`)
      const userId = this.requireUserId()
      this.assertNoteStoreLoaded('undeleteNote', noteId)
      // Skip warnIfDescendantsLikelyStale: a deleted note's children
      // only lists active children, so it can't detect missing soft-deleted
      // descendants — the heuristic doesn't apply here.
      const rootSnap = await getDoc(this.noteRef(noteId))
      firestoreUsage.recordRead('undeleteNote', 'DOC_GET')
      const rootBatchId = (rootSnap.data()?.deletionBatchId as string | undefined) ?? null
      const idsToRestore = new Set<string>([noteId])
      if (rootBatchId !== null) {
        // Scope the restore to descendants from the same delete batch.
        const descendantQuery = query(
          this.notesRef,
          where('userId', '==', userId),
          where('rootNoteId', '==', noteId),
          where('deletionBatchId', '==', rootBatchId),
        )
        const descendantSnap = await getDocs(descendantQuery)
        firestoreUsage.recordRead('undeleteNote', 'GET_DOCS', descendantSnap.size)
        for (const d of descendantSnap.docs) idsToRestore.add(d.id)
      } else {
        // Legacy deletes pre-batchId have no `deletionBatchId`. Restore
        // every descendant — preserves pre-feature behavior. NoteStore is
        // fine here: a legacy deletion is not racing with a just-fired
        // softDelete.
        for (const id of noteStore.getAllDescendantIds(noteId)) idsToRestore.add(id)
      }
      const ops = this.buildStateChangeOps(idsToRestore, null)
      await this.commitInBatches('undeleteNote', ops)
    })
  }

  /**
   * Restores parked cut-delete docs by flipping `state` back to null. The
   * stray-child healing inside reconstruction picks each restored doc up
   * under its preserved parentId; the next save of that root writes the
   * healed `children` back to Firestore.
   */
  async restoreCutDeletedNotes(branchIds: string[]): Promise<void> {
    return this.logged('restoreCutDeletedNotes', async () => {
      this.requireUserId()
      if (branchIds.length === 0) return
      const ops = this.buildStateChangeOps(branchIds, null)
      await this.commitInBatches('restoreCutDeletedNotes', ops)
    })
  }

  // ── Utility operations ──────────────────────────────────────────────

  async updateShowCompleted(noteId: string, showCompleted: boolean): Promise<void> {
    return this.logged('updateShowCompleted', async () => {
      const userId = this.requireUserId()
      await updateDoc(this.noteRef(noteId), {
        showCompleted,
        updatedAt: serverTimestamp(),
      })
      firestoreUsage.recordWrite('updateShowCompleted', 'UPDATE')
      void UserDocSignal.bump(this.db, userId, 'NOTES')
    })
  }

}


/**
 * Thrown when [NoteRepository.saveNote] aborts because the save
 * would soft-delete an unreasonable number of declared child notes,
 * indicating either an editor bug that wiped line identities or a partial-
 * sync race. Mirrors the Android `ContentDropAbortException`.
 */
export class ContentDropAbortError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'ContentDropAbortError'
  }
}

function buildContentDropDiagnostics(
  noteId: string,
  originalTrackedLines: NoteLine[],
  linesToSave: NoteLine[],
  existingDescendantIds: Set<string>,
  survivingBranchIds: Set<string>,
  toDelete: Set<string>,
  storeNote: Note | undefined,
  rootBranch: NoteBranch | undefined,
): string {
  const lines: string[] = []
  lines.push('=== CONTENT DROP GUARD TRIGGERED ===')
  lines.push(`noteId: ${noteId}`)
  lines.push(`originalTrackedLines: ${originalTrackedLines.length}`)
  lines.push(`linesToSave: ${linesToSave.length}`)
  lines.push(`existingDescendants (rootId in NoteStore): ${existingDescendantIds.size} ${[...existingDescendantIds].join(', ')}`)
  lines.push(`survivingBranchIds: ${survivingBranchIds.size} ${[...survivingBranchIds].join(', ')}`)
  lines.push(`toDelete: ${toDelete.size} ${[...toDelete].join(', ')}`)

  lines.push('--- children guard ---')
  const children = rootBranch?.children ?? []
  lines.push(`  children: ${children.length} [${children.join(', ')}]`)
  // The guard keys on children actually in `toDelete`; `children − surviving` is
  // shown too because the gap between them is usually the tell (cut-buffer /
  // concurrent-subtree lines that are non-surviving but not deleted).
  const directToDelete = children.filter((id) => toDelete.has(id))
  const nonSurviving = children.filter((id) => !survivingBranchIds.has(id))
  lines.push(`  directToDelete (children ∩ toDelete): ${directToDelete.length} [${directToDelete.join(', ')}]`)
  lines.push(`  nonSurviving (children − surviving): ${nonSurviving.length} [${nonSurviving.join(', ')}]`)

  lines.push('--- trackedLines detail ---')
  for (let i = 0; i < originalTrackedLines.length; i++) {
    const line = originalTrackedLines[i]!
    const preview = line.content.slice(0, 60).replace(/\n/g, '\\n')
    lines.push(`  [${i}] branchId=${line.branchId} content='${preview}'`)
  }

  lines.push('--- NoteStore state ---')
  if (storeNote) {
    lines.push(`  parentId: ${storeNote.parentId ?? 'null'}`)
    lines.push(`  rootId: ${storeNote.rootId ?? 'null'}`)
    lines.push(`  state: ${storeNote.state ?? 'active'}`)
    const storeLines = storeNote.text.split('\n')
    lines.push(`  content lines: ${storeLines.length}`)
    for (let i = 0; i < storeLines.length; i++) {
      lines.push(`  [${i}] '${storeLines[i]!.slice(0, 60)}'`)
    }
  } else {
    lines.push(`  NoteStore has NO entry for ${noteId}`)
  }

  lines.push('--- Stack trace ---')
  lines.push(new Error().stack?.split('\n').slice(2, 17).join('\n') ?? '(unavailable)')
  lines.push('=== END CONTENT DROP GUARD ===')
  return lines.join('\n')
}


/**
 * Two-phase line matching: exact content match first, then positional fallback.
 */
export function matchLinesToIds(
  parentId: string,
  existingLines: NoteLine[],
  newLinesContent: string[],
  editorBranchIds?: (string | null)[],
): NoteLine[] {
  if (existingLines.length === 0 && !editorBranchIds) {
    return newLinesContent.map((content, index) => ({
      content,
      branchId: index === 0 ? parentId : newSentinelBranchId('typed'),
    }))
  }

  const contentToOldIndices = new Map<string, number[]>()
  existingLines.forEach((line, index) => {
    const indices = contentToOldIndices.get(line.content)
    if (indices) {
      indices.push(index)
    } else {
      contentToOldIndices.set(line.content, [index])
    }
  })

  // Build set of branchIds known to this tree so we can detect foreign (reparented) IDs
  const existingNoteIdSet = new Set(existingLines.map(l => l.branchId))

  const newIds: (string | null)[] = new Array(newLinesContent.length).fill(null) as (string | null)[]
  const oldConsumed = new Array(existingLines.length).fill(false) as boolean[]

  // Phase 0: Use editor-provided branchIds for foreign notes (reparented from another tree).
  // Only trust real ids that aren't already in this tree's existing lines —
  // existing notes are matched more reliably by content in phases 1-3, and
  // sentinels are per-allocation unique so they'd spuriously pass the set
  // check; the save planner resolves them.
  if (editorBranchIds) {
    for (let i = 0; i < newLinesContent.length; i++) {
      const editorId = editorBranchIds[i]
      if (editorId && isRealBranchId(editorId) && !existingNoteIdSet.has(editorId)) {
        newIds[i] = editorId
      }
    }
  }

  // Phase 1: Exact matches (skip lines already assigned by editor branchIds)
  newLinesContent.forEach((content, index) => {
    if (newIds[index] != null) return
    const indices = contentToOldIndices.get(content)
    if (indices && indices.length > 0) {
      const oldIdx = indices.shift()!
      newIds[index] = existingLines[oldIdx]!.branchId
      oldConsumed[oldIdx] = true
    }
  })

  // Phase 2: Similarity-based matching for modifications and splits.
  performSimilarityMatching(
    new Set(newLinesContent.map((_, i) => i).filter((i) => newIds[i] == null)),
    existingLines.map((_, i) => i).filter((i) => !oldConsumed[i]),
    (idx) => existingLines[idx]!.content,
    (idx) => newLinesContent[idx]!,
    (oldIdx, newIdx) => {
      newIds[newIdx] = existingLines[oldIdx]!.branchId
      oldConsumed[oldIdx] = true
    },
  )

  // Phase 3: Positional fallback for lines that changed too much for similarity matching.
  // Reaching this phase means similarity matching failed, which is a signal that
  // the caller passed a content string that diverges heavily from existingLines.
  const positionalIdx: number[] = []
  for (let i = 0; i < newLinesContent.length; i++) {
    if (newIds[i] == null && i < existingLines.length && !oldConsumed[i]) {
      newIds[i] = existingLines[i]!.branchId
      oldConsumed[i] = true
      positionalIdx.push(i)
    }
  }

  const stillNullIdx: number[] = []
  for (let i = 0; i < newLinesContent.length; i++) {
    if (newIds[i] == null && newLinesContent[i]!.length > 0) stillNullIdx.push(i)
  }

  if (positionalIdx.length > 0 || stillNullIdx.length > 0) {
    console.warn(buildMatchLinesToIdsDiagnostics(
      parentId, existingLines, newLinesContent, editorBranchIds,
      positionalIdx.map(i => ({
        newIdx: i,
        oldIdx: i,
        content: newLinesContent[i]!,
        boundId: existingLines[i]!.branchId,
      })),
      stillNullIdx.map(i => ({ i, content: newLinesContent[i]! })),
    ))
  }

  const trackedLines = newLinesContent.map((content, index) => ({
    content,
    branchId: newIds[index] ?? newSentinelBranchId('typed'),
  }))

  if (trackedLines.length > 0 && trackedLines[0]!.branchId !== parentId) {
    trackedLines[0] = { ...trackedLines[0]!, branchId: parentId }
  }

  return trackedLines
}

function buildMatchLinesToIdsDiagnostics(
  parentId: string,
  existingLines: NoteLine[],
  newLinesContent: string[],
  editorNoteIds: (string | null)[] | undefined,
  positionalBindings: Array<{ newIdx: number; oldIdx: number; content: string; boundId: string | null }>,
  stillNull: Array<{ i: number; content: string }>,
): string {
  const lines: string[] = []
  lines.push('=== MATCH LINES TO IDS (LOSSY FALLBACK) ===')
  lines.push(`parentId: ${parentId}`)
  lines.push(`existingLines: ${existingLines.length}`)
  lines.push(`newLines: ${newLinesContent.length}`)
  lines.push(`editorNoteIds provided: ${editorNoteIds != null} (${editorNoteIds?.length ?? 0})`)
  lines.push(`positional-fallback bindings: ${positionalBindings.length}`)
  lines.push(`unmatched non-empty lines: ${stillNull.length}`)

  lines.push('--- positional fallback detail ---')
  for (const b of positionalBindings.slice(0, 20)) {
    lines.push(`  new[${b.newIdx}] ↔ old[${b.oldIdx}] boundId=${b.boundId ?? 'null'} content='${b.content.slice(0, 60)}'`)
  }
  if (positionalBindings.length > 20) lines.push(`  ... (${positionalBindings.length - 20} more)`)

  lines.push('--- unmatched non-empty lines ---')
  for (const e of stillNull.slice(0, 20)) {
    lines.push(`  new[${e.i}] content='${e.content.slice(0, 60)}'`)
  }
  if (stillNull.length > 20) lines.push(`  ... (${stillNull.length - 20} more)`)

  lines.push('--- existingLines ---')
  for (let i = 0; i < Math.min(existingLines.length, 40); i++) {
    const line = existingLines[i]!
    const preview = line.content.slice(0, 60).replace(/\n/g, '\\n')
    lines.push(`  [${i}] branchId=${line.branchId} content='${preview}'`)
  }
  if (existingLines.length > 40) lines.push(`  ... (${existingLines.length - 40} more)`)

  lines.push('--- Stack trace ---')
  lines.push(new Error().stack?.split('\n').slice(2, 17).join('\n') ?? '(unavailable)')
  lines.push('=== END MATCH LINES TO IDS ===')
  return lines.join('\n')
}
