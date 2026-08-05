import { describe, it, expect, vi, beforeEach } from 'vitest'
import { Timestamp } from 'firebase/firestore'
import { NoteStore } from '../../data/NoteStore'
import type { Note } from '../../data/Note'
import { branch, note } from "../factories"

const noteA = note({ id: 'a', text: 'Alpha' })
const noteB = note({ id: 'b', text: 'Beta' })
const noteC = note({ id: 'c', text: 'Charlie' })

/** Helper: pre-populate a store by adding notes directly. */
function populateStore(store: NoteStore, notes: Note[]) {
  for (const n of notes) {
    store.addNote(n)
  }
}

describe('NoteStore', () => {
  let store: NoteStore

  beforeEach(() => {
    store = new NoteStore()
    populateStore(store, [noteA, noteB])
  })

  describe('getSnapshot and addNote', () => {
    it('returns added notes', () => {
      expect(store.getSnapshot()).toEqual([noteA, noteB])
    })

    it('appends new notes', () => {
      store.addNote(noteC)
      expect(store.getSnapshot()).toHaveLength(3)
      expect(store.getSnapshot()[2]).toEqual(noteC)
    })

    it('returns empty array initially', () => {
      const empty = new NoteStore()
      expect(empty.getSnapshot()).toEqual([])
    })
  })

  describe('subscribe', () => {
    it('notifies listeners on addNote', () => {
      const listener = vi.fn()
      store.subscribe(listener)
      store.addNote(noteC)
      expect(listener).toHaveBeenCalledTimes(1)
    })

    it('notifies listeners on updateNote', () => {
      const listener = vi.fn()
      store.subscribe(listener)
      store.updateNote('a', { ...noteA, text: 'Updated' })
      expect(listener).toHaveBeenCalledTimes(1)
    })

    it('unsubscribe stops notifications', () => {
      const listener = vi.fn()
      const unsub = store.subscribe(listener)
      unsub()
      store.updateNote('a', { ...noteA, text: 'Updated' })
      expect(listener).not.toHaveBeenCalled()
    })
  })

  describe('updateNote', () => {
    it('replaces the note with matching ID', () => {
      const updated = { ...noteA, text: 'New content' }
      store.updateNote('a', updated)
      expect(store.getSnapshot()[0]).toEqual(updated)
      expect(store.getSnapshot()[1]).toEqual(noteB)
    })

    it('returns a new array reference', () => {
      const before = store.getSnapshot()
      store.updateNote('a', { ...noteA, text: 'Changed' })
      expect(store.getSnapshot()).not.toBe(before)
    })

    it('does nothing for unknown ID', () => {
      const listener = vi.fn()
      store.subscribe(listener)
      store.updateNote('unknown', note({ id: 'unknown' }))
      expect(listener).not.toHaveBeenCalled()
    })
  })

  describe('removeNote', () => {
    it('removes the note with matching ID', () => {
      store.removeNote('a')
      expect(store.getSnapshot()).toHaveLength(1)
      expect(store.getSnapshot()[0]).toEqual(noteB)
    })

    it('does nothing for unknown ID', () => {
      store.removeNote('unknown')
      expect(store.getSnapshot()).toHaveLength(2)
    })
  })

  describe('enqueueSave', () => {
    it('runs operations sequentially', async () => {
      const order: string[] = []
      let resolveFirst!: () => void
      const firstStarted = store.enqueueSave(async () => {
        order.push('first-start')
        await new Promise<void>((resolve) => { resolveFirst = resolve })
        order.push('first-end')
        return 'A'
      })
      const secondStarted = store.enqueueSave(async () => {
        order.push('second-start')
        order.push('second-end')
        return 'B'
      })
      // first is in flight; second hasn't started yet
      await Promise.resolve()
      await Promise.resolve()
      expect(order).toEqual(['first-start'])
      resolveFirst()
      await expect(firstStarted).resolves.toBe('A')
      await expect(secondStarted).resolves.toBe('B')
      expect(order).toEqual(['first-start', 'first-end', 'second-start', 'second-end'])
    })

    it('continues queue after a failed operation', async () => {
      const failing = store.enqueueSave(async () => {
        throw new Error('boom')
      })
      const next = store.enqueueSave(async () => 'ok')

      await expect(failing).rejects.toThrow('boom')
      await expect(next).resolves.toBe('ok')
    })
  })

  describe('snapshot stability', () => {
    it('returns same reference when no changes', () => {
      const snap1 = store.getSnapshot()
      const snap2 = store.getSnapshot()
      expect(snap1).toBe(snap2)
    })

    it('returns different reference after update', () => {
      const snap1 = store.getSnapshot()
      store.addNote(noteC)
      const snap2 = store.getSnapshot()
      expect(snap1).not.toBe(snap2)
    })
  })

  describe('applyFullPull notifies changed-note-id subscribers (fresh-load view recompute)', () => {
    // Regression: on fresh load the cache hydrate populates the store via a
    // full pull, but view directives only recompute when changedNoteIds fires.
    // Without this notification the view content lagged the core content by the
    // network round-trip; see useDirectives' generation bump.
    it('fires changedNoteIds with every reconstructed note on a full pull', () => {
      const s = new NoteStore()
      const changed = vi.fn()
      s.subscribeChangedNoteIds(changed)

      const rootA = branch({ id: 'a', selfLine: 'Alpha' })
      const rootB = branch({ id: 'b', selfLine: 'Beta', children: ['b1'] })
      const b1 = branch({ id: 'b1', selfLine: 'Beta child', parentId: 'b', rootId: 'b' })
      s.applyFullPullForTest([rootA, rootB, b1])

      expect(changed).toHaveBeenCalledTimes(1)
      // Only the reconstructed roots — children are folded into their root.
      expect(changed).toHaveBeenCalledWith(new Set(['a', 'b']))
    })

    it('does not fire changedNoteIds for an empty full pull', () => {
      const s = new NoteStore()
      const changed = vi.fn()
      s.subscribeChangedNoteIds(changed)
      s.applyFullPullForTest([])
      expect(changed).not.toHaveBeenCalled()
    })
  })

  describe('applyDelta suppresses spurious overlap re-deliveries', () => {
    // The delta query re-fetches with a 5s watermark overlap
    // (DeltaPullEngine.overlapBuffered), so every pull re-delivers the
    // most-recently-updated docs byte-identical. Those must NOT fire
    // changedNoteIds — doing so dirtied a dashboard's cold-start snapshot every
    // session, busted directive caches, and triggered editor reloads. updatedAt
    // is the per-write version marker. Mirrors Android NoteStoreOwnEchoIncrementalTest.
    it('does not fire changedNoteIds when a re-delivered doc has an unchanged updatedAt', () => {
      const s = new NoteStore()
      s.applyDeltaForTest([branch({ id: 'x', selfLine: 'content', updatedAt: new Timestamp(1_700_000_000, 0) })])
      const changed = vi.fn()
      s.subscribeChangedNoteIds(changed)
      // Overlap re-delivery: identical updatedAt.
      s.applyDeltaForTest([branch({ id: 'x', selfLine: 'content', updatedAt: new Timestamp(1_700_000_000, 0) })])
      expect(changed).not.toHaveBeenCalled()
    })

    it('fires changedNoteIds when a re-delivered doc has a newer updatedAt', () => {
      const s = new NoteStore()
      s.applyDeltaForTest([branch({ id: 'x', selfLine: 'v1', updatedAt: new Timestamp(1_700_000_000, 0) })])
      const changed = vi.fn()
      s.subscribeChangedNoteIds(changed)
      s.applyDeltaForTest([branch({ id: 'x', selfLine: 'v2', updatedAt: new Timestamp(1_700_000_100, 0) })])
      expect(changed).toHaveBeenCalledWith(new Set(['x']))
    })
  })

  describe('getNote(id)?.lines (null-on-fix contract)', () => {
    let s: NoteStore

    beforeEach(() => {
      s = new NoteStore()
    })

    it('returns lines for a fully-loaded tree', () => {
      const root = branch({ id: 'root', selfLine: 'Root', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'Child 1', parentId: 'root', rootId: 'root' })
      const c2 = branch({ id: 'c2', selfLine: 'Child 2', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1, c2])

      expect(s.getNote('root')?.lines).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'Child 1', branchId: 'c1', parentBranchId: 'root' },
        { content: 'Child 2', branchId: 'c2', parentBranchId: 'root' },
      ])
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(false)
    })

    it('lines is null when a declared child is missing from branches', () => {
      const root = branch({ id: 'root', selfLine: 'Root', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'Child 1', parentId: 'root', rootId: 'root' })
      // c2 declared but never delivered — mid-pull race or orphan id.
      s.applyDeltaForTest([root, c1])

      expect(s.getNote('root')?.lines).toBeNull()
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(true)
    })

    it('reconstructLinesFromCache returns healed lines from memory even when getNote().lines is null', () => {
      // The orphan-view-note case: getNote().lines is nulled on heal, forcing a
      // Firestore fallback. reconstructLinesFromCache serves the healed lines
      // (orphan dropped) from the in-memory branches instead — no network.
      const root = branch({ id: 'root', selfLine: 'Root', children: ['c1', 'missing'] })
      const c1 = branch({ id: 'c1', selfLine: 'Child 1', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1]) // 'missing' orphan ref never delivered

      expect(s.getNote('root')?.lines).toBeNull() // null-on-fix
      expect(s.reconstructLinesFromCache('root')).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'Child 1', branchId: 'c1', parentBranchId: 'root' },
      ])
    })

    it('reconstructLinesFromCache returns null for a note absent from the store', () => {
      expect(s.reconstructLinesFromCache('nope')).toBeNull()
    })

    it('lines is null when a stray child is appended', () => {
      // Stray: parentId points at root but id not in children.
      const root = branch({ id: 'root', selfLine: 'Root', children: [] })
      const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, stray])

      expect(s.getNote('root')?.lines).toBeNull()
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(true)
    })

    it('getNote returns undefined when the note is missing entirely', () => {
      expect(s.getNote('absent')).toBeUndefined()
      expect(s.getNotesNeedingFixSnapshot().has('absent')).toBe(false)
    })
  })

  // ── Content-shape asymmetry: NoteBranch.selfLine vs Note.text ─────────
  //
  // The root cause of the 581c5a1 regression was conflating two different
  // projections of the same note:
  //
  //   getBranch(id)?.selfLine  → FIRST LINE ONLY (Firestore-stored field)
  //   getNote(id)?.text        → FULL multi-line reconstructed content
  //   getNote(id)?.lines       → list of all reconstructed lines (or null on heal)
  //
  // Landing 1b made these distinct types: `NoteBranch` (raw) and `Note`
  // (reconstructed). Code that compares "the note's content" against the
  // editor's full text uses `Note.text`, not `NoteBranch.selfLine`. These
  // tests pin that contract so a future change can't silently re-introduce
  // the asymmetry.
  describe('content shape: getBranch vs getNote', () => {
    let s: NoteStore

    beforeEach(() => {
      s = new NoteStore()
    })

    it('NoteBranch.selfLine is the first line only (Firestore field semantics)', () => {
      const root = branch({ id: 'root', selfLine: 'First line only', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'second line', parentId: 'root', rootId: 'root' })
      const c2 = branch({ id: 'c2', selfLine: 'third line', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1, c2])
      expect(s.getBranch('root')?.selfLine).toBe('First line only')
    })

    it('Note.text is the full reconstructed multi-line content', () => {
      const root = branch({ id: 'root', selfLine: 'First line only', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'second line', parentId: 'root', rootId: 'root' })
      const c2 = branch({ id: 'c2', selfLine: 'third line', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1, c2])
      expect(s.getNote('root')?.text).toBe('First line only\nsecond line\nthird line')
    })

    it('NoteBranch.selfLine and Note.text diverge for multi-line notes', () => {
      // Pin the divergence explicitly — if these ever return the same
      // thing, either (a) one accessor's semantics changed and downstream
      // code that depended on the difference is now broken, or (b) the
      // test setup got simplified to a single-line note that masks the
      // distinction. Either way, the divergence is load-bearing.
      const root = branch({ id: 'root', selfLine: 'alpha', children: ['c1'] })
      const c1 = branch({ id: 'c1', selfLine: 'beta', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1])
      expect(s.getBranch('root')?.selfLine).not.toBe(s.getNote('root')?.text)
    })

    it('updateNoteText updates reconstructed only — raw unchanged', () => {
      // This is the optimistic-update path: saveAll writes full text to
      // the reconstructed list before Firestore confirms. NoteBranch stays
      // at the first-line-only Firestore field. A future change that
      // routes optimistic updates through branches would break
      // syncExternalChanges' contract; pin it here.
      const root = branch({ id: 'root', selfLine: 'First line only', children: ['c1'] })
      const c1 = branch({ id: 'c1', selfLine: 'second line', parentId: 'root', rootId: 'root' })
      s.applyDeltaForTest([root, c1])
      s.updateNoteText('root', 'First line only\nsecond line edited')
      expect(s.getNote('root')?.text).toBe('First line only\nsecond line edited')
      expect(s.getBranch('root')?.selfLine).toBe('First line only')
    })
  })
})
