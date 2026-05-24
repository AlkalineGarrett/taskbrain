import { describe, it, expect, vi, beforeEach } from 'vitest'
import { NoteStore } from '../../data/NoteStore'
import type { Note } from '../../data/Note'
import { note } from '../factories'

const noteA = note({ id: 'a', content: 'Alpha' })
const noteB = note({ id: 'b', content: 'Beta' })
const noteC = note({ id: 'c', content: 'Charlie' })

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
      store.updateNote('a', { ...noteA, content: 'Updated' })
      expect(listener).toHaveBeenCalledTimes(1)
    })

    it('unsubscribe stops notifications', () => {
      const listener = vi.fn()
      const unsub = store.subscribe(listener)
      unsub()
      store.updateNote('a', { ...noteA, content: 'Updated' })
      expect(listener).not.toHaveBeenCalled()
    })
  })

  describe('updateNote', () => {
    it('replaces the note with matching ID', () => {
      const updated = { ...noteA, content: 'New content' }
      store.updateNote('a', updated)
      expect(store.getSnapshot()[0]).toEqual(updated)
      expect(store.getSnapshot()[1]).toEqual(noteB)
    })

    it('returns a new array reference', () => {
      const before = store.getSnapshot()
      store.updateNote('a', { ...noteA, content: 'Changed' })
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
      expect(store.getSnapshot()).toEqual([noteB])
    })

    it('does nothing for unknown ID', () => {
      const listener = vi.fn()
      store.subscribe(listener)
      store.removeNote('unknown')
      expect(listener).not.toHaveBeenCalled()
    })
  })

  describe('getNoteById', () => {
    it('returns the note', () => {
      expect(store.getNoteById('b')).toEqual(noteB)
    })

    it('returns undefined for unknown ID', () => {
      expect(store.getNoteById('unknown')).toBeUndefined()
    })
  })

  describe('detach', () => {
    it('empties the store', () => {
      store.detach()
      expect(store.getSnapshot()).toEqual([])
    })

    it('notifies listeners', () => {
      const listener = vi.fn()
      store.subscribe(listener)
      store.detach()
      expect(listener).toHaveBeenCalledTimes(1)
    })
  })

  describe('trackSave and awaitPendingSave', () => {
    it('awaitPendingSave resolves immediately when no pending save', async () => {
      await store.awaitPendingSave('a')
    })

    it('awaitPendingSave waits for tracked save to complete', async () => {
      let resolveSave!: () => void
      const savePromise = new Promise<void>(r => { resolveSave = r })

      store.trackSave('a', savePromise)

      let awaited = false
      const awaitPromise = store.awaitPendingSave('a').then(() => { awaited = true })

      await Promise.resolve()
      expect(awaited).toBe(false)

      resolveSave()
      await awaitPromise
      expect(awaited).toBe(true)
    })

    it('cleans up after save completes', async () => {
      const savePromise = Promise.resolve()
      store.trackSave('a', savePromise)
      await savePromise
      await new Promise(r => setTimeout(r, 0))
      await store.awaitPendingSave('a')
    })

    it('latest save replaces previous', async () => {
      let resolveFirst!: () => void
      const first = new Promise<void>(r => { resolveFirst = r })
      let resolveSecond!: () => void
      const second = new Promise<void>(r => { resolveSecond = r })

      store.trackSave('a', first)
      store.trackSave('a', second)

      resolveFirst()
      let awaited = false
      const awaitPromise = store.awaitPendingSave('a').then(() => { awaited = true })
      await Promise.resolve()
      expect(awaited).toBe(false)

      resolveSecond()
      await awaitPromise
      expect(awaited).toBe(true)
    })
  })

  describe('enqueueSave', () => {
    it('runs operations sequentially in submission order', async () => {
      const order: string[] = []
      let resolveFirst!: () => void
      const firstStarted = store.enqueueSave(async () => {
        order.push('first-start')
        await new Promise<void>(r => { resolveFirst = r })
        order.push('first-end')
        return 'A'
      })

      // The second op must not start until the first finishes.
      const secondStarted = store.enqueueSave(async () => {
        order.push('second-start')
        order.push('second-end')
        return 'B'
      })

      // Let both microtasks run: first-start should be the only entry.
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

  describe('getNoteLinesById', () => {
    let s: NoteStore

    beforeEach(() => {
      s = new NoteStore()
    })

    it('returns lines for a fully-loaded tree', () => {
      const root = note({ id: 'root', content: 'Root', containedNotes: ['c1', 'c2'] })
      const c1 = note({ id: 'c1', content: 'Child 1', parentNoteId: 'root', rootNoteId: 'root' })
      const c2 = note({ id: 'c2', content: 'Child 2', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, c1, c2])

      expect(s.getNoteLinesById('root')).toEqual([
        { content: 'Root', noteId: 'root' },
        { content: 'Child 1', noteId: 'c1' },
        { content: 'Child 2', noteId: 'c2' },
      ])
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(false)
    })

    it('returns undefined when a declared child is missing from rawNotes', () => {
      const root = note({ id: 'root', content: 'Root', containedNotes: ['c1', 'c2'] })
      const c1 = note({ id: 'c1', content: 'Child 1', parentNoteId: 'root', rootNoteId: 'root' })
      // c2 declared but never delivered — mid-pull race or orphan id.
      s.applyDeltaForTest([root, c1])

      expect(s.getNoteLinesById('root')).toBeUndefined()
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(true)
    })

    it('returns undefined when a stray child is appended', () => {
      // Stray: parentNoteId points at root but id not in containedNotes.
      const root = note({ id: 'root', content: 'Root', containedNotes: [] })
      const stray = note({ id: 's', content: 'Stray', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, stray])

      expect(s.getNoteLinesById('root')).toBeUndefined()
      expect(s.getNotesNeedingFixSnapshot().has('root')).toBe(true)
    })

    it('returns undefined when the note is missing entirely', () => {
      expect(s.getNoteLinesById('absent')).toBeUndefined()
      expect(s.getNotesNeedingFixSnapshot().has('absent')).toBe(false)
    })
  })

  // ── Content-shape asymmetry: rawNote.content vs reconstructed ─────────
  //
  // The root cause of the 581c5a1 regression was conflating two different
  // projections of the same note:
  //
  //   getRawNoteById(id)?.content   → FIRST LINE ONLY (Firestore-stored field)
  //   getNoteById(id)?.content      → FULL multi-line reconstructed content
  //   getNoteLinesById(id)          → list of all reconstructed lines
  //
  // Any code that compares "the note's content" against the editor's full
  // text must use the multi-line reconstruction, NOT the raw doc field.
  // These tests pin that contract so a future change can't silently
  // re-introduce the asymmetry.
  describe('content shape: getRawNoteById vs getNoteById', () => {
    let s: NoteStore

    beforeEach(() => {
      s = new NoteStore()
    })

    it('getRawNoteById.content is the first line only (Firestore field semantics)', () => {
      const root = note({ id: 'root', content: 'First line only', containedNotes: ['c1', 'c2'] })
      const c1 = note({ id: 'c1', content: 'second line', parentNoteId: 'root', rootNoteId: 'root' })
      const c2 = note({ id: 'c2', content: 'third line', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, c1, c2])
      expect(s.getRawNoteById('root')?.content).toBe('First line only')
    })

    it('getNoteById.content is the full reconstructed multi-line content', () => {
      const root = note({ id: 'root', content: 'First line only', containedNotes: ['c1', 'c2'] })
      const c1 = note({ id: 'c1', content: 'second line', parentNoteId: 'root', rootNoteId: 'root' })
      const c2 = note({ id: 'c2', content: 'third line', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, c1, c2])
      expect(s.getNoteById('root')?.content).toBe('First line only\nsecond line\nthird line')
    })

    it('getRawNoteById and getNoteById diverge on content for multi-line notes', () => {
      // Pin the divergence explicitly — if these ever return the same
      // thing, either (a) one accessor's semantics changed and downstream
      // code that depended on the difference is now broken, or (b) the
      // test setup got simplified to a single-line note that masks the
      // distinction. Either way, the divergence is load-bearing.
      const root = note({ id: 'root', content: 'alpha', containedNotes: ['c1'] })
      const c1 = note({ id: 'c1', content: 'beta', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, c1])
      expect(s.getRawNoteById('root')?.content).not.toBe(s.getNoteById('root')?.content)
    })

    it('updateContentIfChanged updates reconstructed only — raw unchanged', () => {
      // This is the optimistic-update path: saveAll writes full text to
      // the reconstructed list before Firestore confirms. RawNotes stays
      // at the first-line-only Firestore field. A future change that
      // routes optimistic updates through rawNotes would break
      // syncExternalChanges' contract; pin it here.
      const root = note({ id: 'root', content: 'First line only', containedNotes: ['c1'] })
      const c1 = note({ id: 'c1', content: 'second line', parentNoteId: 'root', rootNoteId: 'root' })
      s.applyDeltaForTest([root, c1])
      s.updateContentIfChanged('root', 'First line only\nsecond line edited')
      expect(s.getNoteById('root')?.content).toBe('First line only\nsecond line edited')
      expect(s.getRawNoteById('root')?.content).toBe('First line only')
    })
  })
})
