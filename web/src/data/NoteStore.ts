import {
  collection,
  query,
  where,
  type Firestore,
  type Unsubscribe,
} from 'firebase/firestore'
import { onAuthStateChanged, type Auth } from 'firebase/auth'
import type { Note } from './Note'
import { extractSubtree } from './Note'
import { noteFromFirestore, type NoteBranch } from './NoteBranch'
import { isLive } from './NoteState'
import { DeltaPullEngine, type DeltaPullSink } from './DeltaPullEngine'
import { SignalListener } from './SignalListener'
import { UserDocSignal } from './UserDocSignal'
import {
  rebuildAllNotes,
  rebuildAffectedNotes,
  reconstructNoteLines,
  indexChildrenByParent,
  type RebuildResult,
} from './NoteReconstruction'
import type { NoteLine } from './Note'
import { getCachedUid } from '../firebase/authCache'

/** Cap for waiting on the engine to surface a specific note. Mirrors the
 *  Android NoteStore constant; also reused by NoteRepository.loadNote. */
const NOTE_STORE_AWAIT_MS = 1500

/** Number of leading tab characters (the reconstruction's depth encoding). */
function leadingTabCount(content: string): number {
  let n = 0
  while (n < content.length && content[n] === '\t') n++
  return n
}

/**
 * Thrown when a code path that depends on a fully-loaded NoteStore runs before
 * the live listener has received its first snapshot. Save/delete operations
 * read the descendant set from NoteStore — running them before the snapshot
 * has arrived would silently miss soft-deleting removed descendants, leaving
 * orphaned documents in Firestore.
 *
 * The Error superclass auto-captures `this.stack`, so `console.error(e)` prints
 * the full call chain.
 */
export class NoteStoreNotLoadedError extends Error {
  readonly operation: string
  readonly noteId: string
  constructor(operation: string, noteId: string) {
    super(
      `[NoteStore not loaded] ${operation}(noteId=${noteId}) ran before the ` +
      `live note listener received its first snapshot. ` +
      `Save/delete operations read descendants from the in-memory NoteStore; ` +
      `running them now would silently miss soft-deleting removed descendants, ` +
      `leaving orphaned documents. Try again after the note list has loaded.`
    )
    this.name = 'NoteStoreNotLoadedError'
    this.operation = operation
    this.noteId = noteId
  }
}

/**
 * Singleton reactive store for all notes with reconstructed content.
 * Sync architecture: see `docs/live-cross-platform-sync.md`.
 * - branches: every Firestore doc indexed by id
 * - reconstructedNotes: top-level notes reconstructed from their tree
 */
export class NoteStore {
  /** All notes from Firestore, indexed by ID (including descendants). */
  private branches = new Map<string, NoteBranch>()
  /** Top-level notes with reconstructed multi-line content. */
  private reconstructedNotes: Note[] = []
  /**
   * Set when attach() ran before auth resolved and is waiting for sign-in.
   * Cleared on the auth callback that triggers the real attach, or on detach.
   * Without this, attach silently no-ops at module load (auth state is async)
   * and never retries when the user signs in.
   */
  private pendingAuthUnsub: Unsubscribe | null = null
  private listeners = new Set<() => void>()
  private changeListeners = new Set<(changedIds: Set<string>) => void>()
  private errorListeners = new Set<() => void>()
  private needsFixListeners = new Set<() => void>()
  private pendingSaves = new Map<string, Promise<unknown>>()

  // Tail of the global save queue. Every save is appended via `enqueueSave`,
  // so concurrent saves of different notes (e.g., A's autosave on tab switch
  // racing B's autosave after a cross-note paste) run sequentially rather
  // than overlapping on shared state — see `enqueueSave` for rationale.
  private saveQueueTail: Promise<unknown> = Promise.resolve()
  private enqueueSaveSeq = 0
  private _error: string | null = null
  /**
   * Top-level note IDs whose reconstruction had to auto-heal a discrepancy
   * (orphan ref dropped or stray child appended). The editor shows the healed
   * content; saving the note writes the fix back to Firestore and removes it
   * from this set on the next snapshot (or via `markNoteFixed`).
   */
  private _notesNeedingFix = new Set<string>()

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  getSnapshot = (): Note[] => {
    return this.reconstructedNotes
  }

  /** Subscribe to changed note IDs on each incremental snapshot. */
  subscribeChangedNoteIds = (listener: (changedIds: Set<string>) => void): (() => void) => {
    this.changeListeners.add(listener)
    return () => this.changeListeners.delete(listener)
  }

  subscribeError = (listener: () => void): (() => void) => {
    this.errorListeners.add(listener)
    return () => this.errorListeners.delete(listener)
  }

  getErrorSnapshot = (): string | null => {
    return this._error
  }

  clearError = (): void => {
    if (this._error !== null) {
      this._error = null
      this.emitErrorChange()
    }
  }

  /**
   * Raise a user-visible warning from anywhere in the data layer. Routed to
   * the same save-warning dialog the reconstruction errors flowed through,
   * so the UI surface is consistent.
   */
  raiseWarning = (message: string): void => {
    this._error = message
    this.emitErrorChange()
  }

  subscribeNotesNeedingFix = (listener: () => void): (() => void) => {
    this.needsFixListeners.add(listener)
    return () => this.needsFixListeners.delete(listener)
  }

  getNotesNeedingFixSnapshot = (): Set<string> => {
    return this._notesNeedingFix
  }

  /** Clear a note from needsFix (e.g., after a successful save). */
  markNoteFixed = (noteId: string): void => {
    if (!this._notesNeedingFix.has(noteId)) return
    const next = new Set(this._notesNeedingFix)
    next.delete(noteId)
    this._notesNeedingFix = next
    this.emitNeedsFixChange()
  }

  /** Sink for [DeltaPullEngine]: how to update the NoteStore cache. */
  private readonly noteSink: DeltaPullSink<NoteBranch> = {
    applyFullPull: (items: NoteBranch[]) => {
      this.branches.clear()
      for (const note of items) this.branches.set(note.id, note)
      this.rebuildAll()
      // Notify changed-note-id subscribers on a full pull too — not just on
      // applyDelta. A full pull is how the cache hydrate populates the store on
      // fresh load; without this, view-directive consumers (useDirectives'
      // generation bump keys off changedNoteIds) don't recompute until some
      // later delta arrives, so the view content lags the core content by the
      // network round-trip. The changed set is every reconstructed note.
      if (this.reconstructedNotes.length > 0) {
        this.emitChangedNoteIds(new Set(this.reconstructedNotes.map((n) => n.id)))
      }
    },
    applyDelta: (items: NoteBranch[]) => {
      if (items.length === 0) return
      // The delta query re-fetches with a 5s watermark overlap
      // (DeltaPullEngine.overlapBuffered), so every pull re-delivers the
      // most-recently-updated docs byte-identical. A branch whose updatedAt is
      // unchanged is the same version — its reconstruction can't have changed, so
      // there is nothing to rebuild or notify. Emitting those as "changed"
      // spuriously invalidated cold-start caches and triggered editor reloads.
      // updatedAt is Firestore's per-write version marker. Mirrors Android
      // NoteStore.applyDelta.
      const changedRoots = new Set<string>()
      for (const note of items) {
        const existing = this.branches.get(note.id)
        this.branches.set(note.id, note)
        const changed =
          existing == null ||
          note.updatedAt == null ||
          existing.updatedAt == null ||
          !existing.updatedAt.isEqual(note.updatedAt)
        if (changed) changedRoots.add(note.rootId ?? note.id)
      }
      if (changedRoots.size > 0) {
        this.rebuildAffected(changedRoots)
        this.emitChangedNoteIds(changedRoots)
      }
    },
    localCount: () => this.branches.size,
    raiseSyncWarning: (message: string) => {
      this._error = message
      this.emitErrorChange()
    },
    clearSyncWarning: () => {
      if (this._error !== null) {
        this._error = null
        this.emitErrorChange()
      }
    },
  }

  private readonly pullEngine = new DeltaPullEngine<NoteBranch>(
    'NOTES',
    'NoteStore',
    (db, uid) => query(collection(db, 'notes'), where('userId', '==', uid)),
    (d) => noteFromFirestore(d.id, d.data()),
    (note) => note.updatedAt ?? null,
    this.noteSink,
  )

  /** Idempotent. Wired to FirestoreLifecycle by firebase/bootstrap. Each
   *  attach (which on web fires per visibility-visible cycle, since the SDK
   *  fully tears down on idle) triggers a fresh pull + detection via the
   *  engine's internal start chain. */
  attach(db: Firestore, auth: Auth): void {
    if (this.pullEngine.isAttached()) return
    const userId = auth.currentUser?.uid
    if (!userId) {
      // Auth state is async — at app boot the lifecycle.start handler runs
      // before onAuthStateChanged fires. Rather than block the whole tree on
      // that round-trip, optimistically hydrate the local cache using the
      // last-known uid so the notes paint immediately. Cache reads need only
      // the uid for the query filter, not a live token; the network pull,
      // signal listener, and all writes still wait for real auth below.
      const cachedUid = getCachedUid()
      if (cachedUid) {
        void this.pullEngine.hydrateOnlyFromCache(db, cachedUid)
      }
      this.pendingAuthUnsub?.()
      this.pendingAuthUnsub = onAuthStateChanged(auth, (user) => {
        if (!user) {
          // Auth resolved signed-out: discard the optimistic hydrate (take the
          // notes away) so the login screen shows real state. Keep listening —
          // the user may sign in via the login screen.
          this.resetForSignedOut()
          return
        }
        this.pendingAuthUnsub?.()
        this.pendingAuthUnsub = null
        this.startEngine(db, user.uid)
      })
      return
    }
    this.pendingAuthUnsub?.()
    this.pendingAuthUnsub = null
    this.startEngine(db, userId)
  }

  /** Start the network side of the engine (signal + pull + detection) with a
   *  real authenticated uid. Hydrate is skipped if an optimistic pre-auth
   *  hydrate already populated the store. */
  private startEngine(db: Firestore, userId: string): void {
    this.surfacePersistentCacheError()
    // Create-on-login: belt-and-suspenders alongside `UserDocSignal.bump`'s
    // setDoc(merge=true) so the signal listener's first snapshot has fields.
    void UserDocSignal.ensureExists(db, userId)
    this.pullEngine.start(db, userId)
  }

  /** Discard an optimistic pre-auth hydrate when auth resolves signed-out,
   *  without dropping the auth listener (the user may still sign in). */
  private resetForSignedOut(): void {
    this.pullEngine.clear()
    SignalListener.clear()
    this.branches.clear()
    this.reconstructedNotes = []
    this._error = null
    this._notesNeedingFix = new Set()
    this.emitChange()
    this.emitErrorChange()
    this.emitNeedsFixChange()
  }

  /** Test seam: invoke applyDelta directly without going through the engine's
   *  pull machinery. Used by unit tests that pin the rebuildAffected →
   *  changedNoteIds emission contract. */
  applyDeltaForTest(notes: NoteBranch[]): void {
    this.noteSink.applyDelta(notes)
  }

  /**
   * Apply a just-committed LOCAL write OPTIMISTICALLY — merge [branches] into the
   * raw map and rebuild the affected roots, exactly as the Firestore echo would,
   * so the acting client sees its own create / soft-delete / undelete WITHOUT the
   * network round-trip (the local-first principle; see the memory note). Because
   * the branches live in the map, the note survives a later full-pull (unlike a
   * bare `addNote`), and the real echo (server `updatedAt`) reconciles idempotently
   * via `rebuildAffected`'s replace-by-id. Pass `updatedAt: null` on the branches
   * so the rebuild isn't dedup-skipped.
   */
  applyLocalWrite(branches: NoteBranch[]): void {
    this.noteSink.applyDelta(branches)
  }

  /** Test seam: invoke applyFullPull directly (the cache-hydrate / full-repair
   *  path). Used to pin that a full pull notifies changed-note-id subscribers
   *  so view-directive recomputation fires at hydrate time. */
  applyFullPullForTest(notes: NoteBranch[]): void {
    this.noteSink.applyFullPull(notes)
  }

  /**
   * Remove the given ids from branches locally. Used by hard-delete paths
   * whose vanished docs the delta pull can't observe (the doc is gone, so
   * `updatedAt > lastSync` won't return it). Remote clients catch up via
   * count-detection on their next attach.
   */
  removeFromRawNotes(branchIds: string[]): void {
    if (branchIds.length === 0) return
    const affectedRoots = new Set<string>()
    let changed = false
    for (const id of branchIds) {
      const note = this.branches.get(id)
      if (!note) continue
      affectedRoots.add(note.rootId ?? note.id)
      this.branches.delete(id)
      changed = true
    }
    if (!changed) return
    this.rebuildAffected(affectedRoots)
    this.emitChangedNoteIds(affectedRoots)
  }

  private persistentCacheWarningSurfaced = false
  private surfacePersistentCacheError(): void {
    if (this.persistentCacheWarningSurfaced) return
    this.persistentCacheWarningSurfaced = true
    // Lazy import: pulling @/firebase/config at module init would force
    // every test that imports NoteStore to mock initializeFirestore.
    void import('@/firebase/config').then(({ persistentCacheError }) => {
      if (!persistentCacheError) return
      const stack = new Error().stack ?? '(unavailable)'
      console.error(
        `[Firestore persistence] persistent cache unavailable — every cold ` +
        `start will re-fetch the full notes collection from Firestore.\n` +
        `Reason: ${persistentCacheError}\n` +
        `Stack:\n${stack}`,
      )
      this.raiseWarning(
        `Local note cache is unavailable in this browser; every reload will ` +
        `re-download all notes. Use a different browser or disable private ` +
        `browsing if you want faster startup. (${persistentCacheError})`,
      )
    })
  }

  /** Resolves after the initial pull has completed. */
  ensureLoaded(): Promise<void> {
    return this.pullEngine.ensureLoaded()
  }

  /**
   * Detach the engine and reset in-memory state. Counterpart to attach();
   * called by the FirestoreLifecycle on lifecycle.stop() (tab idle) so the
   * subsequent terminate(db) has nothing to drain. The persistent cache
   * survives — the next attach reloads from it without server reads in the
   * common case.
   */
  detach(): void {
    this.pendingAuthUnsub?.()
    this.pendingAuthUnsub = null
    this.pullEngine.clear()
    SignalListener.clear()
    this.branches.clear()
    this.reconstructedNotes = []
    this._error = null
    this._notesNeedingFix = new Set()
    this.emitChange()
    this.emitErrorChange()
    this.emitNeedsFixChange()
  }

  /** Optimistic update — replace a single reconstructed note by ID. */
  updateNote(noteId: string, updatedNote: Note): void {
    if (this.applyUpdate(noteId, updatedNote)) {
      this.emitChange()
    }
  }

  /**
   * Optimistic text-only update for save paths. Skips when the in-memory
   * text already matches so subscribers don't recompose for no-op writes.
   * Only advances `Note.text`; `Note.lines` stays stale until the next
   * reconstruction (per D6 — `lines` is the save layer's responsibility).
   */
  updateNoteText(noteId: string, text: string): void {
    const existing = this.getNote(noteId)
    if (!existing || existing.text === text) return
    this.updateNote(noteId, { ...existing, text })
  }

  /**
   * Optimistic post-save push of the editor's AUTHORITATIVE post-save lines into
   * the reconstructed store, so readers see the final `.lines` (and tab-bearing
   * `.text`) at the first emit — instead of the stale-`.lines` D6 gap that made
   * consumers (hopper views) depend on the Firestore echo's reconstruction to
   * catch up. Because the editor already holds these lines and this runs once per
   * save (never per keystroke), there's no reconstruction cost — D6's rationale
   * doesn't apply here. The subsequent own-echo rebuild is content-identical, so
   * readers observe ONE transition.
   *
   * [backingId] is the note the editor saved. It may be a root (main editor,
   * normal embedded note, or `hopper(note(...))`) — the whole reconstructed note
   * is replaced — or a CHILD subtree (`hopper(branch(...))`), in which case the
   * lines are spliced back into their root (re-tabbed to root depth, the child's
   * real parent restored) since the hopper builtin re-evaluates against roots.
   *
   * [lines] are TAB-BEARING NoteLines (depth encoded as leading tabs, matching
   * reconstruction), built from the editor's own line states at the save site.
   * No-op if the backing note's root isn't currently reconstructed.
   */
  pushSavedLines(backingId: string, lines: NoteLine[]): void {
    const rootId = this.getBranch(backingId)?.rootId ?? backingId
    const rootNote = this.getNote(rootId)
    if (!rootNote) return

    if (rootId === backingId) {
      this.updateNote(rootId, { ...rootNote, text: lines.map((l) => l.content).join('\n'), lines })
      return
    }

    // Child backing: splice the subtree lines into the root's line list,
    // replacing the old subtree span (backingId + its contiguous descendants).
    const rootLines = rootNote.lines
    if (!rootLines) return
    const startIdx = rootLines.findIndex((l) => l.branchId === backingId)
    if (startIdx < 0) return
    const childTabs = leadingTabCount(rootLines[startIdx]!.content)
    const realParent = rootLines[startIdx]!.parentBranchId ?? null
    const subtreeIds = new Set<string>([backingId])
    let endIdx = startIdx + 1
    while (endIdx < rootLines.length) {
      const p = rootLines[endIdx]!.parentBranchId
      if (p != null && subtreeIds.has(p)) { subtreeIds.add(rootLines[endIdx]!.branchId); endIdx++ } else break
    }
    const spliced: NoteLine[] = lines.map((l, i) => {
      const body = l.content.replace(/^\t+/, '')
      const tabs = i === 0 ? childTabs : leadingTabCount(l.content) + childTabs + 1
      return { content: '\t'.repeat(tabs) + body, branchId: l.branchId, parentBranchId: i === 0 ? realParent : (l.parentBranchId ?? null) }
    })
    const newRootLines = [...rootLines.slice(0, startIdx), ...spliced, ...rootLines.slice(endIdx)]
    this.updateNote(rootId, { ...rootNote, text: newRootLines.map((l) => l.content).join('\n'), lines: newRootLines })
  }

  /**
   * `children` snapshot for [rootId] and every live descendant
   * under it, keyed by id. Editors capture this at edit-session start so the
   * 3-way merge in NoteRepository.planSave runs uniformly at every depth
   * (concurrent additions another client made under any descendant survive,
   * not just additions to the root). Returns an empty Map if the root
   * isn't loaded yet.
   */
  snapshotChildrenBases(rootId: string): Map<string, string[]> {
    const result = new Map<string, string[]>()
    const root = this.getBranch(rootId)
    if (root) result.set(rootId, root.children.slice())
    for (const id of this.getDescendantBranchIds(rootId)) {
      const note = this.getBranch(id)
      if (note) result.set(id, note.children.slice())
    }
    return result
  }

  /**
   * In-memory buffer of lines cut from any editor in this client session.
   * Phase 5 cross-note move identity preservation:
   *
   *   - Cut: editor calls [recordCut] for each cut line that has a real noteId.
   *   - Paste: editor calls [tryReclaim] per pasted text line; on hit, the
   *     line keeps its original noteId instead of getting a fresh sentinel.
   *   - Save: planSave excludes [pendingCutIds] from soft-delete; saveNotes
   *     appends a `state='cut-delete'` write for any unreclaimed entries so
   *     the line is parked rather than orphaned.
   *
   * Keyed by lineId; value is the line's content at cut time (the matcher
   * for reclaim). Buffer survives across saveAll commits — a cut now and a
   * paste in 5 minutes (after any number of auto-saves) still preserves
   * identity, because the cut-delete state on the doc is reclaimable.
   */
  private pendingCuts = new Map<string, string>()

  /** Add a cut line's id + content to the reclaim buffer. */
  recordCut(lineId: string, content: string): void {
    this.pendingCuts.set(lineId, content)
  }

  /**
   * Find a pendingCut with matching content; remove it from the buffer and
   * return its lineId. Returns `null` on miss (the paste then falls back to
   * sentinel allocation). Removal is one-shot so duplicate-content paste
   * doesn't double-claim a single cut line.
   *
   * Match key is `content` exactly. Two cut lines with identical content
   * resolve to one of the buffered ids non-deterministically (Map iteration
   * order = insertion order in JS, but callers shouldn't rely on it).
   */
  tryReclaim(content: string): string | null {
    for (const [lineId, c] of this.pendingCuts) {
      if (c === content) {
        this.pendingCuts.delete(lineId)
        return lineId
      }
    }
    return null
  }

  /** Snapshot of pending cuts for save planning. */
  getPendingCuts(): Map<string, string> {
    return new Map(this.pendingCuts)
  }

  /** Drop a single entry — used after the cut-delete write commits. */
  clearPendingCut(lineId: string): void {
    this.pendingCuts.delete(lineId)
  }

  /**
   * Update a note without notifying subscribers.
   * Use when the caller knows a re-render will happen for other reasons
   * (e.g., during unmount cleanup before a navigation) and doesn't want
   * to trigger a flash on the outgoing screen.
   * The new snapshot is visible via getSnapshot() on the next render.
   */
  updateNoteSilently(noteId: string, updatedNote: Note): void {
    this.applyUpdate(noteId, updatedNote)
  }

  private applyUpdate(noteId: string, updatedNote: Note): boolean {
    const index = this.reconstructedNotes.findIndex(n => n.id === noteId)
    if (index < 0) return false
    this.reconstructedNotes = [...this.reconstructedNotes]
    this.reconstructedNotes[index] = updatedNote
    return true
  }

  /** Add a new note to the reconstructed list. */
  addNote(note: Note): void {
    this.reconstructedNotes = [...this.reconstructedNotes, note]
    this.emitChange()
  }

  /** Remove a note from the reconstructed list by ID. */
  removeNote(noteId: string): void {
    const filtered = this.reconstructedNotes.filter(n => n.id !== noteId)
    if (filtered.length !== this.reconstructedNotes.length) {
      this.reconstructedNotes = filtered
      this.emitChange()
    }
  }

  /**
   * The note as the user sees it — **fully reconstructed** as a `Note`:
   * `text` joins the root branch's first line + every descendant branch's
   * content (with per-depth indents), and `lines` is the per-line list
   * (or `null` when reconstruction had to heal a structural issue —
   * mirrors the legacy null-on-fix contract). Reflects optimistic
   * `updateNoteText` writes that the save path applies before Firestore
   * confirms (only `text` advances; `lines` lags until the next
   * reconstruction).
   *
   * Returns undefined if `noteId` isn't a top-level (root) note —
   * children are only reachable via `getBranch`.
   *
   * **Don't confuse with `getBranch`** — that returns the raw Firestore-
   * stored doc whose `selfLine` field is the first line only. Mixing the
   * two when comparing against an editor's full text was the root of the
   * 581c5a1 regression; the new type distinction in Landing 1b prevents
   * that confusion at the type level.
   */
  getNote(noteId: string): Note | undefined {
    return this.reconstructedNotes.find(n => n.id === noteId)
  }

  /**
   * The reconstructed subtree rooted at `branchId` as a standalone `Note` —
   * works for ANY live branch, including a CHILD deep in a note's tree (unlike
   * `getNote`, which is root-only). Resolves the branch's original root via
   * `getBranch`, reconstructs THAT root's `Note` (so optimistic `updateNoteText`
   * writes are reflected), then slices + re-roots the subtree via
   * `extractSubtree` (real parent/root preserved for save-back). Returns
   * undefined if the branch is unknown/dead or its root isn't currently
   * reconstructable. Backs the `branch(...)` builtin's editable sessions; see
   * `docs/hopper.md`.
   */
  getSubtreeNote(branchId: string): Note | undefined {
    const branch = this.getBranch(branchId)
    if (!branch || !isLive(branch.state)) return undefined
    const rootId = branch.rootId ?? branchId
    const root = this.getNote(rootId)
    return root ? (extractSubtree(root, branchId) ?? undefined) : undefined
  }

  /** All live (non-deleted) descendants of [rootId] keyed by their parentId. */
  getLiveDescendantsByParent(rootId: string): Map<string, NoteBranch[]> {
    const result = new Map<string, NoteBranch[]>()
    for (const note of this.branches.values()) {
      if (note.rootId !== rootId) continue
      if (!isLive(note.state)) continue
      const p = note.parentId
      if (p == null) continue
      const list = result.get(p)
      if (list) list.push(note)
      else result.set(p, [note])
    }
    return result
  }

  /**
   * The raw Firestore doc by ID, **unreconstructed**. The returned
   * `NoteBranch.selfLine` is the doc's `content` field as stored — i.e. the
   * **first line only** for a multi-line note (per the foundational
   * invariant: additional lines are separate child docs). Includes
   * branches filtered from the top-level list (children, deleted, etc.).
   * Does NOT reflect `updateNoteText` optimistic writes —
   * those only mutate the reconstructed list.
   *
   * Use this when you actually need the per-doc Firestore field (e.g.,
   * `children`, `parentId`, deletion state). **Don't use
   * `getBranch().selfLine` as a comparison anchor against an
   * editor's joined multi-line text** — they're different shapes, and
   * (separately) raw branches don't see optimistic writes. That
   * conflation is the 581c5a1 bug; see the data/CLAUDE.md anti-pattern
   * note.
   */
  getBranch(noteId: string): NoteBranch | undefined {
    return this.branches.get(noteId)
  }

  /** IDs of all non-deleted notes whose rootId matches [noteId]. */
  getDescendantBranchIds(noteId: string): Set<string> {
    const result = new Set<string>()
    for (const note of this.branches.values()) {
      if (note.rootId === noteId && isLive(note.state)) result.add(note.id)
    }
    return result
  }

  /**
   * Reconstruct a note's lines from the in-memory branch tree — the same walk
   * `rebuildAll` runs, but for a single note and returning the HEALED result
   * (orphan dropped / stray appended) that `getNote().lines` nulls out per the
   * null-on-fix contract.
   *
   * Used by `NoteRepository.loadNoteFullyAwait` to avoid a redundant Firestore
   * round-trip for a healed note: once the store is loaded, its `branches` are
   * the authoritative full-pull data, so reconstructing from them yields the
   * same lines the Firestore fallback would produce — without the network.
   * Returns null if the note isn't in `branches`. Callers must gate on
   * `isLoaded()` so a mid-load partial tree doesn't produce a spuriously-healed
   * result.
   */
  reconstructLinesFromCache(noteId: string): NoteLine[] | null {
    const branch = this.branches.get(noteId)
    if (!branch) return null
    const childrenByParent = indexChildrenByParent(this.branches)
    const [lines] = reconstructNoteLines(branch, this.branches, childrenByParent)
    return lines
  }

  /**
   * Undo an optimistic `pushSavedLines` / `updateNoteText` by re-deriving the note's
   * reconstructed lines from the authoritative raw branch tree — which a save that
   * aborted (e.g. the flatten guard) never wrote. Restores local state to what's
   * actually persisted instead of leaving the rejected optimistic edit visible.
   */
  revertOptimisticLines(noteId: string): void {
    const lines = this.reconstructLinesFromCache(noteId)
    if (lines != null) this.pushSavedLines(noteId, lines)
  }

  /** IDs of all descendants of [noteId] including soft-deleted ones. */
  getAllDescendantIds(noteId: string): Set<string> {
    const result = new Set<string>()
    for (const note of this.branches.values()) {
      if (note.rootId === noteId) result.add(note.id)
    }
    return result
  }

  /** Whether the first Firestore snapshot has arrived. */
  isLoaded(): boolean {
    return this.pullEngine.isLoaded()
  }

  /** Track an in-flight save so loaders can await it before reading from Firestore. */
  trackSave(noteId: string, promise: Promise<unknown>): void {
    this.pendingSaves.set(noteId, promise)
    void promise.finally(() => {
      if (this.pendingSaves.get(noteId) === promise) {
        this.pendingSaves.delete(noteId)
      }
    })
  }

  /** Await any pending save for a noteId. Call before loading from Firestore. */
  async awaitPendingSave(noteId: string): Promise<void> {
    const pending = this.pendingSaves.get(noteId)
    if (pending) await pending
  }

  /**
   * Resolve once [noteId] AND every doc it references (transitively via
   * `children`) is loaded into branches, or `false` after [timeoutMs].
   * Editors call this at session start so the listener has a chance to
   * deliver the whole tree before we fall through to a Firestore one-shot
   * read.
   *
   * Why walk the full tree, not just the parent: the listener can deliver
   * a parent doc before all its children land in branches. Returning true
   * on parent-only means a session can initialize from a partial tree —
   * the user then edits over children that still exist server-side, and
   * the next save treats them as deletions (content-drop guard catches it,
   * but the editor state is already wrong by then). Genuine orphan refs
   * (referenced ids that never appear in Firestore at all) time out and
   * route through the Firestore-only fallback in `loadNoteAwait`.
   */
  async awaitNoteLoaded(noteId: string, timeoutMs: number = NOTE_STORE_AWAIT_MS): Promise<boolean> {
    const fullyLoaded = (): boolean => {
      const root = this.getBranch(noteId)
      if (root == null) return false
      const visited = new Set<string>([root.id])
      const stack: NoteBranch[] = [root]
      while (stack.length > 0) {
        const current = stack.pop()!
        for (const childId of current.children) {
          if (childId === '') continue
          const child = this.getBranch(childId)
          if (child == null) return false
          if (!visited.has(childId)) {
            visited.add(childId)
            stack.push(child)
          }
        }
      }
      return true
    }

    if (fullyLoaded()) return true
    await this.awaitPendingSave(noteId)
    if (fullyLoaded()) return true
    return new Promise<boolean>((resolve) => {
      const timer = setTimeout(() => {
        unsubscribe()
        resolve(false)
      }, timeoutMs)
      const unsubscribe = this.subscribeChangedNoteIds(() => {
        if (fullyLoaded()) {
          clearTimeout(timer)
          unsubscribe()
          resolve(true)
        }
      })
    })
  }

  /**
   * Run [operation] after every previously enqueued save has settled.
   *
   * Cross-note operations (cut/paste, move) leave shared docs in flight
   * between two trees. Two concurrent `saveNote` transactions
   * computing `existingDescendantIds` / `toDelete`
   * from the same NoteStore snapshot can clobber each other — e.g., A's
   * save soft-deletes the moved doc after B has already reparented it.
   * Serializing through this queue means each save reads NoteStore after
   * the prior save's transaction has committed (and Firestore's local
   * cache reflects it), so the second save sees the up-to-date tree.
   *
   * A failure in one operation does not block subsequent operations.
   */
  enqueueSave<T>(operation: () => Promise<T>): Promise<T> {
    const seq = ++this.enqueueSaveSeq
    console.debug(`[NoteStore] enqueueSave[${seq}]: queued`)
    const next = this.saveQueueTail.catch(() => undefined).then(async () => {
      console.debug(`[NoteStore] enqueueSave[${seq}]: running`)
      try {
        const result = await operation()
        console.debug(`[NoteStore] enqueueSave[${seq}]: completed`)
        return result
      } catch (e) {
        console.warn(`[NoteStore] enqueueSave[${seq}]: operation threw`, e)
        throw e
      }
    })
    this.saveQueueTail = next.catch(() => undefined)
    return next
  }

  // --- Internal reconstruction ---

  /** Rebuild all reconstructed notes from branches. Used on initial load. */
  private rebuildAll(): void {
    const result = rebuildAllNotes(this.branches)
    this.reconstructedNotes = result.notes
    this.emitChange()
    this.setNotesNeedingFix(result.notesNeedingFix)
  }

  /** Rebuild only the top-level notes whose trees were affected by a change. */
  private rebuildAffected(rootIds: Set<string>): void {
    const previous = this.reconstructedNotes
    const result = rebuildAffectedNotes(previous, rootIds, this.branches)
    const defended = this.preservePartialReconstructions(previous, result, rootIds)
    if (defended.notes !== this.reconstructedNotes) {
      this.reconstructedNotes = defended.notes
      this.emitChange()
    }
    this.mergeNotesNeedingFix(rootIds, defended.notesNeedingFix)
  }

  /**
   * Guard against partial-snapshot windows where descendants haven't arrived
   * in branches yet: if reconstruction would shrink a tree from many lines
   * to a near-empty single line, keep the previous reconstructed entry and
   * flag needsFix instead of surfacing empty content to the editor. Mirrors
   * NoteStore.preservePartialReconstructions on Android.
   */
  private preservePartialReconstructions(
    previous: Note[],
    result: RebuildResult,
    affectedRootIds: Set<string>,
  ): RebuildResult {
    if (result.notes === previous) return result

    let defendedNotes: Note[] | null = null
    const needsFix = new Set(result.notesNeedingFix)

    for (const rootId of affectedRootIds) {
      const prev = previous.find(n => n.id === rootId)
      const next = result.notes.find(n => n.id === rootId)
      if (!prev || !next || prev === next) continue

      const prevLineCount = prev.text.split('\n').length
      const nextLineCount = next.text.split('\n').length
      const rootNoteIdDescendantsPresent = Array.from(this.branches.values()).some(
        n => n.rootId === rootId && isLive(n.state),
      )
      const suspicious = prevLineCount >= 3 && nextLineCount <= 1 && rootNoteIdDescendantsPresent
      if (!suspicious) continue

      console.warn(
        `preservePartialReconstructions: keeping previous content for ${rootId} ` +
        `(prev=${prevLineCount} lines, new=${nextLineCount}). ` +
        `rootId descendants present but parentId walk found none — ` +
        `likely partial Firestore sync.`,
      )

      if (!defendedNotes) defendedNotes = [...result.notes]
      const idx = defendedNotes.findIndex(n => n.id === rootId)
      if (idx >= 0) defendedNotes[idx] = prev
      needsFix.add(rootId)
    }

    return {
      notes: defendedNotes ?? result.notes,
      notesNeedingFix: needsFix,
    }
  }

  private setNotesNeedingFix(next: Set<string>): void {
    if (sameSet(this._notesNeedingFix, next)) return
    this._notesNeedingFix = next
    this.emitNeedsFixChange()
  }

  /**
   * Incremental updates see only the affected roots: clear needsFix for any
   * affected root that now reconstructs cleanly, add any that newly need fixing.
   */
  private mergeNotesNeedingFix(affectedRootIds: Set<string>, stillNeedFix: Set<string>): void {
    const next = new Set(this._notesNeedingFix)
    let changed = false
    for (const id of affectedRootIds) {
      if (next.has(id) && !stillNeedFix.has(id)) {
        next.delete(id)
        changed = true
      }
    }
    for (const id of stillNeedFix) {
      if (!next.has(id)) {
        next.add(id)
        changed = true
      }
    }
    if (!changed) return
    this._notesNeedingFix = next
    this.emitNeedsFixChange()
  }

  private emitNeedsFixChange(): void {
    for (const listener of this.needsFixListeners) listener()
  }

  private emitChange(): void {
    for (const listener of this.listeners) {
      listener()
    }
  }

  private emitChangedNoteIds(changedIds: Set<string>): void {
    for (const listener of this.changeListeners) {
      listener(changedIds)
    }
  }

  private emitErrorChange(): void {
    for (const listener of this.errorListeners) {
      listener()
    }
  }
}

function sameSet(a: Set<string>, b: Set<string>): boolean {
  if (a === b) return true
  if (a.size !== b.size) return false
  for (const x of a) if (!b.has(x)) return false
  return true
}

export const noteStore = new NoteStore()
