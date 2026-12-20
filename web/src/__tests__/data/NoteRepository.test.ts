import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { NoteRepository, matchLinesToIds } from '../../data/NoteRepository'
import { noteStore } from '../../data/NoteStore'
import type { Firestore, DocumentReference } from 'firebase/firestore'
import type { Auth } from 'firebase/auth'
import type { NoteLine } from '../../data/Note'
import type { NoteBranch } from '../../data/NoteBranch'
import { branch } from "../factories"
import { NoteState } from '../../data/NoteState'
import { occurrenceId, occurrenceToDoc } from '../../data/LineHistoryRepository'

// Mock firebase/firestore
vi.mock('firebase/firestore', () => {
  const mockCollection = vi.fn()
  const mockDoc = vi.fn()
  const mockGetDoc = vi.fn()
  const mockGetDocs = vi.fn()
  const mockQuery = vi.fn()
  const mockWhere = vi.fn()
  const mockAddDoc = vi.fn()
  const mockServerTimestamp = vi.fn(() => 'SERVER_TIMESTAMP')
  const mockWriteBatch = vi.fn()
  const mockUpdateDoc = vi.fn()
  const mockDeleteField = vi.fn(() => 'DELETE_FIELD')

  return {
    collection: mockCollection,
    doc: mockDoc,
    getDoc: mockGetDoc,
    getDocs: mockGetDocs,
    query: mockQuery,
    where: mockWhere,
    addDoc: mockAddDoc,
    serverTimestamp: mockServerTimestamp,
    writeBatch: mockWriteBatch,
    updateDoc: mockUpdateDoc,
    deleteField: mockDeleteField,
    setDoc: vi.fn().mockResolvedValue(undefined),
  }
})

const USER_ID = 'test_user_id'

let mockDb: Firestore
let mockAuth: Auth
let repository: NoteRepository

// Access mocked firebase functions
const {
  doc: mockDoc,
  getDoc: mockGetDoc,
  getDocs: mockGetDocs,
  addDoc: mockAddDoc,
  writeBatch: mockWriteBatch,
  collection: mockCollection,
} = await import('firebase/firestore')

/** Mock getDocs to return empty results (no tree-format descendants). */
function mockEmptyTreeQuery() {
  vi.mocked(mockGetDocs).mockResolvedValue({ docs: [], empty: true } as any)
}

/**
 * Installs a writeBatch mock that records all set/update calls. Default for
 * save tests; helper tests use the returned spies to inspect individual writes.
 */
function setupSaveBatch(): {
  batch: { set: ReturnType<typeof vi.fn>; update: ReturnType<typeof vi.fn>; commit: ReturnType<typeof vi.fn> }
  setSpy: ReturnType<typeof vi.fn>
} {
  const setSpy = vi.fn()
  const batch = {
    set: setSpy,
    update: vi.fn(),
    commit: vi.fn().mockResolvedValue(undefined),
  }
  vi.mocked(mockWriteBatch).mockReturnValue(batch as any)
  return { batch, setSpy }
}

beforeEach(async () => {
  vi.restoreAllMocks()
  vi.resetAllMocks()
  noteStore.clearAccount()
  const { setDoc, serverTimestamp, deleteField } = await import('firebase/firestore')
  vi.mocked(setDoc).mockResolvedValue(undefined)
  vi.mocked(serverTimestamp).mockReturnValue('SERVER_TIMESTAMP' as any)
  vi.mocked(deleteField).mockReturnValue('DELETE_FIELD' as any)

  mockDb = {} as Firestore
  mockAuth = {
    currentUser: { uid: USER_ID },
  } as unknown as Auth

  vi.mocked(mockCollection).mockReturnValue('notesCollection' as any)

  // Default: no tree-format descendants
  mockEmptyTreeQuery()

  // Save/delete ops require NoteStore to be loaded; default to loaded for
  // tests that aren't exercising the load guard. Tests for the guard itself
  // override this.
  vi.spyOn(noteStore, 'isLoaded').mockReturnValue(true)

  // Mirror isLoaded → true: real impl waits a 1.5s SharedFlow timeout tests
  // can't drive. Tests exercising the Firestore-bypass path override to false.
  vi.spyOn(noteStore, 'awaitNoteLoaded').mockResolvedValue(true)

  // Default batch mock for save paths; tests that need to inspect writes
  // call setupSaveBatch() to grab spies.
  setupSaveBatch()

  repository = new NoteRepository(mockDb, mockAuth)
})

function signOut() {
  ;(mockAuth as any).currentUser = null
}

describe('NoteRepository', () => {
  // region Auth Tests

  describe('auth checks', () => {
    it('loadNote fails when user is not signed in', async () => {
      signOut()
      await expect(repository.loadNote('note_1')).rejects.toThrow('User not signed in')
    })

    it('createNote fails when user is not signed in', async () => {
      signOut()
      await expect(repository.createNote()).rejects.toThrow('User not signed in')
    })

    it('createMultiLineNote fails when user is not signed in', async () => {
      signOut()
      await expect(repository.createMultiLineNote('Line 1\nLine 2')).rejects.toThrow('User not signed in')
    })
  })

  // endregion

  // region Load Tests

  describe('loadNote', () => {
    it('returns empty line when document does not exist', async () => {
      vi.mocked(mockDoc).mockReturnValue({ id: 'note_1' } as any)
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => false,
        data: () => null,
        id: 'note_1',
      } as any)

      const { lines } = await repository.loadNote('note_1')

      expect(lines).toEqual([{ content: '', branchId: 'note_1' }])
    })

    it('does not add trailing empty line when note is single empty line', async () => {
      vi.mocked(mockDoc).mockReturnValue({ id: 'note_1' } as any)
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: '', containedNotes: [] }),
        id: 'note_1',
      } as any)

      const { lines } = await repository.loadNote('note_1')

      expect(lines).toHaveLength(1)
      expect(lines[0]!.content).toBe('')
      expect(lines[0]!.branchId).toBe('note_1')
    })

    it('returns just parent content when no children', async () => {
      vi.mocked(mockDoc).mockReturnValue({ id: 'note_1' } as any)
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Parent content', containedNotes: [] }),
        id: 'note_1',
      } as any)

      const { lines } = await repository.loadNote('note_1')

      expect(lines).toHaveLength(1)
      expect(lines[0]!.content).toBe('Parent content')
      expect(lines[0]!.branchId).toBe('note_1')
    })

    it('never reads the out-of-tree lineHistory collection (Phase 4: history is not hydrated on load)', async () => {
      vi.mocked(mockDoc).mockReturnValue({ id: 'note_1' } as any)
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Parent content', containedNotes: [] }),
        id: 'note_1',
      } as any)

      await repository.loadNote('note_1')

      // The load / reconstruction path touches only `notes`. If a future change ever
      // wires per-branch history into load, this fails.
      expect(mockCollection).not.toHaveBeenCalledWith(
        expect.anything(), 'lineHistory', expect.anything(), expect.anything(),
      )
    })

  })

  describe('loadUserNotes', () => {
    it('filters out children and deleted notes', async () => {
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'note_1', data: () => ({ userId: USER_ID }) },
          { id: 'note_2', data: () => ({ userId: USER_ID, state: 'deleted' }) },
          { id: 'note_3', data: () => ({ userId: USER_ID, parentNoteId: 'parent' }) },
        ],
      } as any)

      const notes = await repository.loadUserNotes()

      expect(notes).toHaveLength(1)
      expect(notes[0]!.id).toBe('note_1')
    })
  })

  describe('loadNotesWithFullContent', () => {
    it('reconstructs content from tree descendants', async () => {
      // getDocs returns ALL user notes — parent and children with rootId
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          {
            id: 'parent_note',
            data: () => ({
              content: 'First line',
              containedNotes: ['child_1', 'child_2'],
            }),
          },
          {
            id: 'child_1',
            data: () => ({
              content: 'Second line',
              parentNoteId: 'parent_note',
              rootNoteId: 'parent_note',
            }),
          },
          {
            id: 'child_2',
            data: () => ({
              content: 'Third line',
              parentNoteId: 'parent_note',
              rootNoteId: 'parent_note',
            }),
          },
        ],
      } as any)

      const notes = await repository.loadNotesWithFullContent()

      expect(notes).toHaveLength(1)
      expect(notes[0]!.id).toBe('parent_note')
      expect(notes[0]!.text).toBe('First line\nSecond line\nThird line')
    })

    it('returns notes without children as-is', async () => {
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          {
            id: 'simple_note',
            data: () => ({
              content: 'Single line content',
              containedNotes: [],
            }),
          },
        ],
      } as any)

      const notes = await repository.loadNotesWithFullContent()

      expect(notes).toHaveLength(1)
      expect(notes[0]!.id).toBe('simple_note')
      expect(notes[0]!.text).toBe('Single line content')
    })
  })

  // endregion

  // region Save Tests

  describe('saveNote', () => {
    it('saves parent content via batch commit', async () => {
      const { batch } = setupSaveBatch()
      vi.mocked(mockDoc).mockReturnValue({ id: 'note_1' } as any)

      await repository.saveNote('note_1', [
        { content: 'Content', branchId: 'note_1' },
      ], null)

      expect(batch.commit).toHaveBeenCalled()
    })

    it('creates new child docs under their pre-allocated ids', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)

      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tNew child', branchId: 'new_child' },
      ], null)

      const childWrite = setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'new_child')
      expect(childWrite).toBeDefined()
      expect(childWrite![1].content).toBe('New child')
      expect(childWrite![1].userId).toBe(USER_ID)
    })

    it('writes the derived attrs bag atomically with content (a {.due} line)', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tPay rent {.due: parse_datetime("2026-04-15 17:00")}', branchId: 'child_due' },
      ], null)

      const write = setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'child_due')!
      // attrs is in the SAME data object as content — one merge op, so the bag can't diverge.
      expect(write[1].content).toContain('{.due:')
      expect(write[1].attrs).toEqual({ due: '2026-04-15T17:00:00' })
    })

    it('clears the attrs bag (delete sentinel) on a line with no task attributes', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tplain line', branchId: 'child_plain' },
      ], null)

      const write = setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'child_plain')!
      // deleteField() sentinel (mocked to 'DELETE_FIELD') so removing a directive clears stale attrs.
      expect(write[1].attrs).toBe('DELETE_FIELD')
    })

    it('persists trailing empty lines as docs', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)

      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tChild content', branchId: 'new_1' },
        { content: '', branchId: 'new_2' },
      ], null)

      for (const id of ['new_1', 'new_2']) {
        expect(setSpy.mock.calls.find((c: any[]) => c[0]?.id === id)).toBeDefined()
      }
    })

    it('persists multiple trailing empty lines as docs', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)

      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tChild', branchId: 'new_1' },
        { content: '', branchId: 'new_2' },
        { content: '', branchId: 'new_3' },
        { content: '', branchId: 'new_4' },
      ], null)

      // Child + 3 trailing empties = 4 new docs written.
      for (const id of ['new_1', 'new_2', 'new_3', 'new_4']) {
        expect(setSpy.mock.calls.find((c: any[]) => c[0]?.id === id)).toBeDefined()
      }
    })

    it('a new line whose doc does not exist yet is created with userId', async () => {
      // A new line carries a pre-allocated real id but no doc yet. The save's
      // create-if-absent merge write must carry userId (+createdAt) or the
      // Firestore `create` rule rejects it as PERMISSION_DENIED.
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)

      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tPasted line', branchId: 'fresh_id' },
      ], null)

      const writeToFresh = setSpy.mock.calls.find((c) => c[0]?.id === 'fresh_id')
      expect(writeToFresh).toBeDefined()
      expect(writeToFresh![1].userId).toBe(USER_ID)
      expect(writeToFresh![1].content).toBe('Pasted line')
      expect(writeToFresh![1].createdAt).toBeDefined()
    })

    it('does not alias a new line to an existing line with identical content', async () => {
      // A new line carries its own fresh id. Even when its content happens to
      // match an existing sibling under the same parent, the save writes a
      // FRESH doc — never aliases to the existing id.
      // Identity is preserved through proper line tracking, not through
      // content matching at save time. (Cut/paste identity preservation is
      // handled separately via the cut-delete state in.)
      const existingChild: NoteBranch = branch({
        id: 'c1',
        userId: USER_ID,
        parentId: 'note_1',
        rootId: 'note_1',
        selfLine: '• Item A',
      })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1']))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'c1' ? existingChild : undefined,
      )
      vi.spyOn(noteStore, 'getLiveDescendantsByParent').mockReturnValue(
        new Map([['note_1', [existingChild]]]),
      )
      const raiseWarningSpy = vi.spyOn(noteStore, 'raiseWarning').mockImplementation(() => {})

      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '• Item A', branchId: 'fresh_id' },
      ], null)

      // The new line writes to its OWN fresh id, never aliased onto 'c1'.
      expect(setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'fresh_id')).toBeDefined()
      // A real branchId carries no null-id signal, so no user-facing warning is raised.
      expect(raiseWarningSpy).not.toHaveBeenCalled()
    })

    it('saving a CHILD-rooted subtree keeps descendants at the ORIGINAL root, not the child id', async () => {
      // Regression: an editable session rooted at a child branch (opened via the
      // `branch(...)` builtin) saves with noteId = the child id. Descendants must
      // keep rootNoteId = the original tree root; rooting them at the child would
      // orphan them from the real root's incremental rebuild + descendant walks.
      // Line 0 (the child) keeps its own parent/root — baseNoteData omits them.
      const projx = branch({
        id: 'projx',
        userId: USER_ID,
        parentId: 'w1', // real parent in the full tree
        rootId: 'w1', // the ORIGINAL root
        selfLine: '☐ ProjX',
        children: ['task1'],
      })
      const task1 = branch({
        id: 'task1',
        userId: USER_ID,
        parentId: 'projx',
        rootId: 'w1',
        selfLine: '☐ Task1',
        children: [],
      })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['task1']))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'projx' ? projx : id === 'task1' ? task1 : undefined,
      )
      vi.spyOn(noteStore, 'getLiveDescendantsByParent').mockReturnValue(
        new Map([['projx', [task1]]]),
      )
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: 'fresh' } as any
        return { id: args[args.length - 1] } as any
      })
      const { setSpy } = setupSaveBatch()

      // Check Task1 so it's a genuine change and gets written (not skipped).
      await repository.saveNote('projx', [
        { content: '☐ ProjX', branchId: 'projx' },
        { content: '\t☑ Task1', branchId: 'task1' },
      ], null)

      const task1Write = setSpy.mock.calls.find((c) => c[0]?.id === 'task1')
      expect(task1Write).toBeDefined()
      // THE FIX: original root 'w1', NOT the editor root 'projx'.
      expect(task1Write![1].rootNoteId).toBe('w1')
      expect(task1Write![1].parentNoteId).toBe('projx') // structural parent is correct

      // Line 0 (the child branch itself) is either skipped (unchanged) or written
      // via baseNoteData — either way its parent/root are never rewritten.
      const projxWrite = setSpy.mock.calls.find((c) => c[0]?.id === 'projx')
      if (projxWrite) {
        expect(projxWrite[1].rootNoteId).toBeUndefined()
        expect(projxWrite[1].parentNoteId).toBeUndefined()
      }
    })

    it('treats whitespace-only lines as content', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)

      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\t   ', branchId: 'new_child' }, // Tab + whitespace — whitespace is content
      ], null)

      const childWrite = setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'new_child')
      expect(childWrite).toBeDefined()
      expect(childWrite![1].content).toBe('   ')
    })

    it('stamps userId + createdAt when a real-id line has no existing doc (pre-allocated)', async () => {
      // copy-reference on an unsaved line pre-allocates a real id (newNoteRef().id)
      // WITHOUT creating the doc. On save the line looks "existing" (real id) so it
      // took the update path with no userId — but the doc doesn't exist, so the
      // merge CREATES it, and prod rules deny a create with no userId. It must be
      // stamped.
      vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined) // no doc exists yet
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
      const { setSpy } = setupSaveBatch()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tChild', branchId: 'preAllocatedRealId' }, // real id, doc never created
      ], null)

      const childWrite = setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'preAllocatedRealId')
      expect(childWrite?.[1]?.userId).toBe(USER_ID)
      expect(childWrite?.[1]?.createdAt).toBeDefined()
    })
  })

  // Mirror of the Android NoteRepositoryTest "Save diff/skip" region.
  describe('saveNote - diff/skip', () => {
    function setupStore(notes: NoteBranch[], descendantIdsByRoot: Record<string, string[]>) {
      const byId = new Map(notes.map((n) => [n.id, n]))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id: string) => byId.get(id))
      // Reconstructed-shape projection for getNote: callers read .text, .parentId, .rootId, .state.
      vi.spyOn(noteStore, "getNote").mockImplementation((id: string) => {
        const b = byId.get(id)
        if (!b) return undefined
        return { ...b, text: b.selfLine, lines: null } as any
      })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockImplementation(
        (id: string) => new Set(descendantIdsByRoot[id] ?? []),
      )
    }

    function captureWrites(): { setSpy: ReturnType<typeof vi.fn> } {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: 'unexpected_new_doc' } as any
        return { id: args[args.length - 1] } as any
      })
      const { setSpy } = setupSaveBatch()
      return { setSpy }
    }

    function mergeCalls(setSpy: ReturnType<typeof vi.fn>) {
      // Merge writes use the 3-arg overload (ref, data, { merge: true }).
      // Soft-delete writes also go through merge with `state: 'deleted'` —
      // exclude them so the count reflects only re-writes of live docs.
      return setSpy.mock.calls.filter((c: unknown[]) =>
        c.length === 3 && (c[1] as { state?: string }).state !== 'deleted',
      )
    }

    it('skips all merge writes when nothing changed', async () => {
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['c1'] })
      const child = branch({
        id: 'c1',
        selfLine: 'Untouched',
        parentId: 'note_1',
        rootId: 'note_1',
      })
      setupStore([rootNote, child], { note_1: ['c1'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tUntouched', branchId: 'c1' },
      ], null)

      expect(mergeCalls(setSpy).length).toBe(0)
    })

    // The derived attrs bag is part of what a save writes: a doc whose stored attrs are stale
    // (written before a key existed, or by older extraction) is rewritten even though its text
    // is unchanged, and one whose attrs match is still skipped.
    it('writes an unchanged-text line whose stored attrs are stale; skips one whose attrs match', async () => {
      const due = '☐ Task {.due: parse_date("2026-12-10")}'
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['c1', 'c2'] })
      const stale = branch({ id: 'c1', selfLine: due, parentId: 'note_1', rootId: 'note_1' })
      const fresh = { ...branch({ id: 'c2', selfLine: due, parentId: 'note_1', rootId: 'note_1' }), attrs: { due: '2026-12-10' } }
      setupStore([rootNote, stale, fresh], { note_1: ['c1', 'c2'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: `\t${due}`, branchId: 'c1' },
        { content: `\t${due}`, branchId: 'c2' },
      ], null)

      const writes = mergeCalls(setSpy)
      expect(writes.length).toBe(1)
      expect(writes[0]![1]).toMatchObject({ attrs: { due: '2026-12-10' } })
    })

    // A parent cycle is broken by making the saved note a root: explicit nulls, the same shape a
    // root is created with (a field delete would not match a `parentNoteId == null` query).
    it('breaks a parent cycle by writing explicit null parent and root ids', async () => {
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: [], parentId: 'x', rootId: 'x' })
      const other = branch({ id: 'x', selfLine: 'X', parentId: 'note_1', rootId: 'note_1' })
      setupStore([rootNote, other], { note_1: [] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [{ content: 'Parent', branchId: 'note_1' }], null)

      const rootWrite = mergeCalls(setSpy).find((c: unknown[]) => 'containedNotes' in (c[1] as object))!
      expect(rootWrite[1]).toMatchObject({ parentNoteId: null, rootNoteId: null })
    })

    it('writes only the changed child when one of many is edited', async () => {
      const rootNote = branch({
        id: 'note_1', selfLine: 'Parent', children: ['c1', 'c2', 'c3'],
      })
      const c1 = branch({ id: 'c1', selfLine: 'First', parentId: 'note_1', rootId: 'note_1' })
      const c2 = branch({ id: 'c2', selfLine: 'Second', parentId: 'note_1', rootId: 'note_1' })
      const c3 = branch({ id: 'c3', selfLine: 'Third', parentId: 'note_1', rootId: 'note_1' })
      setupStore([rootNote, c1, c2, c3], { note_1: ['c1', 'c2', 'c3'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tFirst', branchId: 'c1' },
        { content: '\tSecond EDITED', branchId: 'c2' },
        { content: '\tThird', branchId: 'c3' },
      ], null)

      // Root: children still [c1,c2,c3] → skip. c1, c3 unchanged → skip.
      // c2 content differs → exactly one merge write.
      expect(mergeCalls(setSpy).length).toBe(1)
    })

    it('writes root when content changes but skips unchanged child', async () => {
      const rootNote = branch({ id: 'note_1', selfLine: 'Old parent', children: ['c1'] })
      const c1 = branch({
        id: 'c1', selfLine: 'Untouched', parentId: 'note_1', rootId: 'note_1',
      })
      setupStore([rootNote, c1], { note_1: ['c1'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'New parent', branchId: 'note_1' },
        { content: '\tUntouched', branchId: 'c1' },
      ], null)

      expect(mergeCalls(setSpy).length).toBe(1)
    })

    it('writes root when children order changes', async () => {
      // Reordering siblings flips the parent's children — root must
      // write even when neither child's content changed.
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['a', 'b'] })
      const a = branch({ id: 'a', selfLine: 'A', parentId: 'note_1', rootId: 'note_1' })
      const b = branch({ id: 'b', selfLine: 'B', parentId: 'note_1', rootId: 'note_1' })
      setupStore([rootNote, a, b], { note_1: ['a', 'b'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tB', branchId: 'b' },
        { content: '\tA', branchId: 'a' },
      ], null)

      // Root flipped → write. Children unchanged → skip.
      expect(mergeCalls(setSpy).length).toBe(1)
    })

    it('writes parent and child when child is reparented', async () => {
      // Indenting B under A flips the root's children (drops B), A's
      // children (gains B), and B's parentId. All three must
      // write; nothing else exists to skip.
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['a', 'b'] })
      const a = branch({
        id: 'a', selfLine: 'A', parentId: 'note_1', rootId: 'note_1', children: [],
      })
      const b = branch({ id: 'b', selfLine: 'B', parentId: 'note_1', rootId: 'note_1' })
      setupStore([rootNote, a, b], { note_1: ['a', 'b'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tA', branchId: 'a' },
        { content: '\t\tB', branchId: 'b' },
      ], null)

      expect(mergeCalls(setSpy).length).toBe(3)
    })

    it('writes child whose existing state is non-null', async () => {
      // A child whose existing doc carries state (e.g., a soft-deleted line
      // being restored) must always be written so the merge can reset state
      // to null. Without this guard the doc would stay marked deleted.
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['c1'] })
      const deletedChild = branch({
        id: 'c1', selfLine: 'Same', parentId: 'note_1', rootId: 'note_1',
        state: 'deleted',
      })
      setupStore([rootNote, deletedChild], { note_1: ['c1'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tSame', branchId: 'c1' },
      ], null)

      expect(mergeCalls(setSpy).length).toBe(1)
    })

    it('writes child whose existing parentId differs', async () => {
      // Edge case: NoteStore says the child currently lives under a
      // different parent than the editor places it. Must write to reconcile.
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['c1'] })
      const orphan = branch({
        id: 'c1', selfLine: 'Same', parentId: 'stranger', rootId: 'note_1',
      })
      setupStore([rootNote, orphan], { note_1: ['c1'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tSame', branchId: 'c1' },
      ], null)

      expect(mergeCalls(setSpy).length).toBe(1)
    })

    it('soft-deletes removed child without clearing parentId/rootId', async () => {
      // The deleted-section view distinguishes deleted parent notes (no
      // parentId) from removed child lines (parentId set). Clearing
      // those fields here would make the child indistinguishable from a
      // top-level deletion and surface it incorrectly.
      const rootNote = branch({ id: 'note_1', selfLine: 'Parent', children: ['c1'] })
      const child = branch({
        id: 'c1', selfLine: 'Doomed', parentId: 'note_1', rootId: 'note_1',
      })
      setupStore([rootNote, child], { note_1: ['c1'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
      ], null)

      const deleteCall = setSpy.mock.calls.find(
        (c: any[]) => c[1]?.state === 'deleted',
      )
      expect(deleteCall).toBeDefined()
      const payload = deleteCall![1] as Record<string, unknown>
      expect(payload).not.toHaveProperty('parentId')
      expect(payload).not.toHaveProperty('rootId')
    })

    // Mirror of the Android emulator tests (NonLeafDeleteBehaviorTest, MoveAcrossParentSaveTest).

    function writeFor(
      setSpy: ReturnType<typeof vi.fn>,
      id: string,
    ): Record<string, unknown> | undefined {
      const call = setSpy.mock.calls.find((c: unknown[]) => (c[0] as { id?: string })?.id === id)
      return call?.[1] as Record<string, unknown> | undefined
    }

    it('characterization: deleting a non-leaf parent promotes its child to root (not orphan/cascade)', async () => {
      // R -> P -> C. Delete only line P; C keeps its tabs in the editor.
      const root = branch({ id: 'note_1', selfLine: 'R', children: ['P'] })
      const p = branch({ id: 'P', selfLine: 'P', parentId: 'note_1', rootId: 'note_1', children: ['C'] })
      const c = branch({ id: 'C', selfLine: 'C', parentId: 'P', rootId: 'note_1' })
      setupStore([root, p, c], { note_1: ['P', 'C'] })
      const { setSpy } = captureWrites()

      await repository.saveNote('note_1', [
        { content: 'R', branchId: 'note_1' },
        { content: '\t\tC', branchId: 'C' },
      ], null)

      const cWrite = writeFor(setSpy, 'C')
      expect(cWrite?.parentNoteId).toBe('note_1')   // promoted to root
      expect(cWrite?.state ?? null).toBeNull()       // survives — not cascade-deleted

      expect(writeFor(setSpy, 'P')?.state).toBe('deleted') // parent soft-deleted
    })

    it('characterization: moving a line across a parent boundary reparents it on save', async () => {
      // root: [p1, p2]; p1: [ch]; p2: []. Move ch from under p1 to under p2.
      const root = branch({ id: 'note_1', selfLine: 'Root', children: ['p1', 'p2'] })
      const p1 = branch({ id: 'p1', selfLine: 'P1', parentId: 'note_1', rootId: 'note_1', children: ['ch'] })
      const p2 = branch({ id: 'p2', selfLine: 'P2', parentId: 'note_1', rootId: 'note_1', children: [] })
      const ch = branch({ id: 'ch', selfLine: 'Child', parentId: 'p1', rootId: 'note_1' })
      setupStore([root, p1, p2, ch], { note_1: ['p1', 'p2', 'ch'] })
      const { setSpy } = captureWrites()

      // Editor lines after the move: p1/p2 flush (depth 0), ch one tab under p2.
      await repository.saveNote('note_1', [
        { content: 'Root', branchId: 'note_1' },
        { content: 'P1', branchId: 'p1' },
        { content: 'P2', branchId: 'p2' },
        { content: '\tChild', branchId: 'ch' },
      ], null)

      expect(writeFor(setSpy, 'ch')?.parentNoteId).toBe('p2')          // reparented
      expect(writeFor(setSpy, 'p1')?.containedNotes).toEqual([])        // lost child
      expect(writeFor(setSpy, 'p2')?.containedNotes).toEqual(['ch'])    // gained child
    })
  })

  // endregion

  // region Multi-note atomic batched save

  describe('saveNotes', () => {
    function setupStore(notes: NoteBranch[], descendantIdsByRoot: Record<string, string[]>) {
      const byId = new Map(notes.map((n) => [n.id, n]))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id: string) => byId.get(id))
      // Reconstructed-shape projection for getNote: callers read .text, .parentId, .rootId, .state.
      vi.spyOn(noteStore, "getNote").mockImplementation((id: string) => {
        const b = byId.get(id)
        if (!b) return undefined
        return { ...b, text: b.selfLine, lines: null } as any
      })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockImplementation(
        (id: string) => new Set(descendantIdsByRoot[id] ?? []),
      )
    }

    it('returns empty result for empty input without committing', async () => {
      const { batch } = setupSaveBatch()
      const result = await repository.saveNotes([])
      expect(result.size).toBe(0)
      expect(batch.commit).not.toHaveBeenCalled()
    })

    it('combines writes from multiple notes into a single batch commit', async () => {
      const root1 = branch({ id: 'r1', selfLine: 'Old r1', children: ['c1'] })
      const child1 = branch({ id: 'c1', selfLine: 'a', parentId: 'r1', rootId: 'r1' })
      const root2 = branch({ id: 'r2', selfLine: 'Old r2', children: ['c2'] })
      const child2 = branch({ id: 'c2', selfLine: 'b', parentId: 'r2', rootId: 'r2' })
      setupStore([root1, child1, root2, child2], { r1: ['c1'], r2: ['c2'] })
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { batch, setSpy } = setupSaveBatch()

      const result = await repository.saveNotes([
        { noteId: 'r1', childrenBases: null, trackedLines: [
          { content: 'New r1', branchId: 'r1' },
          { content: '\ta', branchId: 'c1' },
        ] },
        { noteId: 'r2', childrenBases: null, trackedLines: [
          { content: 'New r2', branchId: 'r2' },
          { content: '\tb', branchId: 'c2' },
        ] },
      ])

      expect(result.size).toBe(2)
      expect(result.has('r1')).toBe(true)
      expect(result.has('r2')).toBe(true)
      // Single batch commit covers both notes' root rewrites.
      expect(batch.commit).toHaveBeenCalledTimes(1)
      const refs = setSpy.mock.calls.map((c: any[]) => (c[0] as { id: string }).id)
      expect(refs).toContain('r1')
      expect(refs).toContain('r2')
    })

  })

  // endregion

  // region 3-way children merge

  describe('saveNote — 3-way merge of children', () => {
    it('integrates a concurrent root-level addition into the saved children', async () => {
      // Editor loaded with [c1] as children (localBase). Another client
      // added c2 since. The user adds c3 locally. Both were added after c1, so
      // they land adjacent; c2 anchors after c1 (its remote neighbor) → [c1, c2, c3].
      const root = branch({ id: 'note_1', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'first', parentId: 'note_1', rootId: 'note_1' })
      const c2 = branch({ id: 'c2', selfLine: 'concurrent', parentId: 'note_1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'c2' ? c2 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'c2' ? c2 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'c2']))
      const newRef = { id: 'c3' } as any
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return newRef
        return { id: args[args.length - 1] } as any
      })
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tfirst', branchId: 'c1' },
          { content: '\tour-add', branchId: 'c3' },
        ],
        new Map([['note_1', ['c1']]]), // editor saw [c1] under note_1 only
      )

      const rootWrite = setSpy.mock.calls.find((c: any[]) => (c[0] as { id: string }).id === 'note_1')
      expect(rootWrite).toBeDefined()
      // c2 (remote add) anchors after c1; c3 (local add) stays after it → [c1, c2, c3].
      expect(rootWrite![1].containedNotes).toEqual(['c1', 'c2', 'c3'])
      // childrenBase records what we merged from.
      expect(rootWrite![1].containedNotesBase).toEqual(['c1'])
    })

    it('does not soft-delete a concurrently-added subtree', async () => {
      // Editor loaded with localBase = [c1]. Remote added subtree rooted at c2,
      // with c2's child c2a. Without the survivor extension, our save would
      // soft-delete c2 + c2a since they're not in our trackedLines.
      const root = branch({ id: 'note_1', children: ['c1', 'c2'] })
      const c1 = branch({ id: 'c1', selfLine: 'first', parentId: 'note_1', rootId: 'note_1' })
      const c2 = branch({
        id: 'c2', selfLine: 'concurrent root',
        parentId: 'note_1', rootId: 'note_1',
        children: ['c2a'],
      })
      const c2a = branch({
        id: 'c2a', selfLine: 'concurrent child',
        parentId: 'c2', rootId: 'note_1',
      })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'c2' ? c2 : id === 'c2a' ? c2a : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'c2' ? c2 : id === 'c2a' ? c2a : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'c2', 'c2a']))
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tfirst', branchId: 'c1' },
        ],
        new Map([['note_1', ['c1']]]),
      )

      // Neither c2 nor c2a should be soft-deleted: each would carry state='deleted'.
      const deletes = setSpy.mock.calls.filter((c: any[]) => (c[1] as { state?: string }).state === 'deleted')
      const deleteIds = deletes.map((c: any[]) => (c[0] as { id: string }).id)
      expect(deleteIds).not.toContain('c2')
      expect(deleteIds).not.toContain('c2a')
    })

    it('respects a concurrent remote removal', async () => {
      // Editor loaded with [c1, c2]. Other client removed c1 (remote = [c2]).
      // We didn't change anything locally. Save should land children=[c2]
      // (their removal honored). Soft-delete of c1 follows naturally because
      // it isn't in survivingBranchIds.
      const root = branch({ id: 'note_1', children: ['c2'] })
      const c2 = branch({ id: 'c2', selfLine: 'kept', parentId: 'note_1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c2' ? c2 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c2' ? c2 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c2']))
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tc1-stale', branchId: 'c1' },
          { content: '\tkept', branchId: 'c2' },
        ],
        new Map([['note_1', ['c1', 'c2']]]), // editor still believes c1 exists
      )

      const rootWrite = setSpy.mock.calls.find((c: any[]) => (c[0] as { id: string }).id === 'note_1')
      expect(rootWrite).toBeDefined()
      // Remote removed c1 → final children drops it.
      expect(rootWrite![1].containedNotes).toEqual(['c2'])
    })

    it('merges concurrent additions to a deeply-nested descendant', async () => {
      // Tree at session start: note_1 → c1 → [g1]. Other client added g2 under
      // c1 (remote c1.children = [g1, g2]). User adds g3 locally.
      // childrenBases anchors c1 at [g1], so c1's write should merge in g2 — not
      // just overwrite to [g1, g3] as the legacy path did. g2 (remote add) anchors
      // after g1, g3 (local add) stays after it → [g1, g2, g3].
      const root = branch({ id: 'note_1', children: ['c1'] })
      const c1 = branch({
        id: 'c1', selfLine: 'mid', parentId: 'note_1', rootId: 'note_1',
        children: ['g1', 'g2'],
      })
      const g1 = branch({ id: 'g1', selfLine: 'g1', parentId: 'c1', rootId: 'note_1' })
      const g2 = branch({ id: 'g2', selfLine: 'g2-concurrent', parentId: 'c1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'g1' ? g1 : id === 'g2' ? g2 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'g1' ? g1 : id === 'g2' ? g2 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'g1', 'g2']))
      const newRef = { id: 'g3' } as any
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return newRef
        return { id: args[args.length - 1] } as any
      })
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tmid', branchId: 'c1' },
          { content: '\t\tg1', branchId: 'g1' },
          { content: '\t\tour-add', branchId: 'g3' },
        ],
        new Map<string, string[]>([['note_1', ['c1']], ['c1', ['g1']]]),
      )

      const c1Write = setSpy.mock.calls.find((c: any[]) => (c[0] as { id: string }).id === 'c1')
      expect(c1Write).toBeDefined()
      // g2 (remote add) anchors after g1; g3 (local add) stays after it → [g1, g2, g3]
      expect(c1Write![1].containedNotes).toEqual(['g1', 'g2', 'g3'])
      // c1's base is stamped on its merge write.
      expect(c1Write![1].containedNotesBase).toEqual(['g1'])
    })

    it('does not soft-delete a subtree a concurrent client added under a descendant', async () => {
      // descendantBase for c1 = [g1]. Remote added g2 (with grandchild g2a)
      // under c1. Without the per-descendant survivor extension, our save —
      // which only sees [g1] locally under c1 — would soft-delete g2 + g2a.
      const root = branch({ id: 'note_1', children: ['c1'] })
      const c1 = branch({
        id: 'c1', selfLine: 'mid', parentId: 'note_1', rootId: 'note_1',
        children: ['g1', 'g2'],
      })
      const g1 = branch({ id: 'g1', selfLine: 'g1', parentId: 'c1', rootId: 'note_1' })
      const g2 = branch({
        id: 'g2', selfLine: 'g2-concurrent', parentId: 'c1', rootId: 'note_1',
        children: ['g2a'],
      })
      const g2a = branch({ id: 'g2a', selfLine: 'g2a-concurrent', parentId: 'g2', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'g1' ? g1
          : id === 'g2' ? g2 : id === 'g2a' ? g2a : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : id === 'g1' ? g1
          : id === 'g2' ? g2 : id === 'g2a' ? g2a : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'g1', 'g2', 'g2a']))
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tmid', branchId: 'c1' },
          { content: '\t\tg1', branchId: 'g1' },
        ],
        new Map<string, string[]>([['note_1', ['c1']], ['c1', ['g1']]]),
      )

      const deletes = setSpy.mock.calls.filter((c: any[]) => (c[1] as { state?: string }).state === 'deleted')
      const deleteIds = deletes.map((c: any[]) => (c[0] as { id: string }).id)
      expect(deleteIds).not.toContain('g2')
      expect(deleteIds).not.toContain('g2a')
    })

    it('writes through with no merge for descendants added during this session', async () => {
      // c1 was created during the session, so childrenBases doesn't have it.
      // Its children write should be the local list with no merge and
      // no childrenBase stamp — same as the legacy descendant path.
      const root = branch({ id: 'note_1', children: ['c1'] })
      const c1 = branch({
        id: 'c1', selfLine: 'mid', parentId: 'note_1', rootId: 'note_1',
        children: [],
      })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1']))
      const newRef = { id: 'g1' } as any
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return newRef
        return { id: args[args.length - 1] } as any
      })
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [
          { content: 'parent', branchId: 'note_1' },
          { content: '\tmid', branchId: 'c1' },
          { content: '\t\tnew-grandchild', branchId: 'g1' },
        ],
        // c1 NOT in childrenBases (only the root) — no anchor for it.
        new Map([['note_1', ['c1']]]),
      )

      const c1Write = setSpy.mock.calls.find((c: any[]) => (c[0] as { id: string }).id === 'c1')
      expect(c1Write).toBeDefined()
      expect(c1Write![1].containedNotes).toEqual(['g1'])
      // No base recorded → no childrenBase stamped on this write.
      expect(c1Write![1].containedNotesBase).toBeUndefined()
    })
  })

  // endregion

  // region Cross-note move via cut-delete

  describe('saveNote — cut buffer integration', () => {
    afterEach(() => {
      // Singleton noteStore — clear the cut buffer so tests don't leak.
      for (const id of noteStore.getPendingCuts().keys()) noteStore.clearPendingCut(id)
    })

    it('skips soft-delete for a line in the cut buffer (cross-note move pending)', async () => {
      // Editor cut line c1 from note_1; pendingCuts has c1. The editor saves
      // note_1 (no longer has c1). Without, c1 would be soft-deleted —
      // and the destination's revive would race the delete.
      const root = branch({ id: 'note_1', children: ['c1'] })
      const c1 = branch({ id: 'c1', selfLine: 'cut me', parentId: 'note_1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1']))
      noteStore.recordCut('c1', 'cut me')
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_1',
        [{ content: 'parent', branchId: 'note_1' }],
        new Map([['note_1', ['c1']]]),
      )

      const c1Writes = setSpy.mock.calls.filter((c: any[]) => (c[0] as { id: string }).id === 'c1')
      const softDelete = c1Writes.find((c: any[]) => (c[1] as { state?: string }).state === 'deleted')
      expect(softDelete).toBeUndefined()
      const cutDelete = c1Writes.find((c: any[]) => (c[1] as { state?: string }).state === 'cut-delete')
      expect(cutDelete).toBeDefined()
    })

    it('writes cut-delete for an unreclaimed cut whose source note is not in the batch', async () => {
      // c1 was cut but the user is saving an unrelated note (note_2). c1's
      // source-note save isn't part of this batch, so we still need to park
      // it via cut-delete so it doesn't reappear via reconstruction.
      const root2 = branch({ id: 'note_2', children: [] })
      const c1 = branch({ id: 'c1', selfLine: 'cut me', parentId: 'note_1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_2' ? root2 : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_2' ? root2 : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
      noteStore.recordCut('c1', 'cut me')
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNote(
        'note_2',
        [{ content: 'note 2', branchId: 'note_2' }],
        new Map([['note_2', []]]),
      )

      const cutDelete = setSpy.mock.calls.find(
        (c: any[]) => (c[0] as { id: string }).id === 'c1' && (c[1] as { state?: string }).state === 'cut-delete',
      )
      expect(cutDelete).toBeDefined()
    })

    it('does NOT write cut-delete for a line revived in the same batch', async () => {
      // c1 cut from note_1 then pasted into note_2 (same session). Both notes
      // save in the atomic batch: source drops c1 (without soft-delete), dest
      // includes c1 in its tracked lines (revives state=null). buildCutDeleteOps
      // sees c1 in note_2's survivingBranchIds and skips the cut-delete write.
      const root1 = branch({ id: 'note_1', children: ['c1'] })
      const root2 = branch({ id: 'note_2', children: [] })
      const c1 = branch({ id: 'c1', selfLine: 'moved', parentId: 'note_1', rootId: 'note_1' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root1 : id === 'note_2' ? root2 : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root1 : id === 'note_2' ? root2 : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockImplementation((id: string) =>
        id === 'note_1' ? new Set(['c1']) : new Set(),
      )
      noteStore.recordCut('c1', 'moved')
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.saveNotes([
        { noteId: 'note_1', childrenBases: new Map([['note_1', ['c1']]]), trackedLines: [
          { content: 'note 1', branchId: 'note_1' },
        ] },
        { noteId: 'note_2', childrenBases: new Map([['note_2', []]]), trackedLines: [
          { content: 'note 2', branchId: 'note_2' },
          { content: '\tmoved', branchId: 'c1' },
        ] },
      ])

      const c1Writes = setSpy.mock.calls.filter((c: any[]) => (c[0] as { id: string }).id === 'c1')
      // Should be revived (state=null via merge) — not soft-deleted, not cut-delete.
      const softDelete = c1Writes.find((c: any[]) => (c[1] as { state?: string }).state === 'deleted')
      const cutDelete = c1Writes.find((c: any[]) => (c[1] as { state?: string }).state === 'cut-delete')
      expect(softDelete).toBeUndefined()
      expect(cutDelete).toBeUndefined()
      // The revive write sets state=null and reparents.
      const revive = c1Writes.find((c: any[]) => (c[1] as { state?: string | null }).state === null)
      expect(revive).toBeDefined()
      expect(revive![1].parentNoteId).toBe('note_2')

      // D4 verification: only one note should claim c1 in children.
      // Source (note_1) drops c1 via the 3-way merge (base had c1, local now
      // doesn't, remote still does → result excludes c1). Destination (note_2)
      // adds c1. Anything else would be the duplicate-id-in-children bug
      // the Android catalog agent flagged.
      const note1Writes = setSpy.mock.calls.filter((c: any[]) => (c[0] as { id: string }).id === 'note_1')
      const note2Writes = setSpy.mock.calls.filter((c: any[]) => (c[0] as { id: string }).id === 'note_2')
      for (const w of note1Writes) {
        const contained = (w[1] as { containedNotes?: string[] }).containedNotes
        if (contained !== undefined) expect(contained).not.toContain('c1')
      }
      // At least one note_2 write must include c1 in children.
      const note2WithC1 = note2Writes.find((w: any[]) => {
        const contained = (w[1] as { containedNotes?: string[] }).containedNotes
        return Array.isArray(contained) && contained.includes('c1')
      })
      expect(note2WithC1).toBeDefined()
    })

    it('does not soft-delete children parked in the cut buffer', async () => {
      // The user cut 3 of a note's 5 top-level children (parked in the session
      // cut buffer, pending paste). The editor no longer shows them, so they
      // aren't survivors — but they're protected from soft-delete via
      // pendingCuts, so the actual toDelete is EMPTY. The save must succeed and
      // delete nothing.
      const root = branch({ id: 'note_1', children: ['s1', 's2', 'c1', 'c2', 'c3'] })
      const survivors = ['s1', 's2'].map((id) =>
        branch({ id, selfLine: id, parentId: 'note_1', rootId: 'note_1' }),
      )
      const cuts = ['c1', 'c2', 'c3'].map((id) =>
        branch({ id, selfLine: id, parentId: 'note_1', rootId: 'note_1' }),
      )
      const byId = new Map([root, ...survivors, ...cuts].map((b) => [b.id, b]))
      vi.spyOn(noteStore, 'getNote').mockImplementation((id): any => byId.get(id))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) => byId.get(id))
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(
        new Set(['s1', 's2', 'c1', 'c2', 'c3']),
      )
      for (const id of ['c1', 'c2', 'c3']) noteStore.recordCut(id, id)
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      setupSaveBatch()

      // Editor now holds only the root + the two uncut survivors.
      await expect(
        repository.saveNote(
          'note_1',
          [
            { content: 'root', branchId: 'note_1' },
            { content: '\ts1', branchId: 's1' },
            { content: '\ts2', branchId: 's2' },
          ],
          new Map([['note_1', ['s1', 's2', 'c1', 'c2', 'c3']]]),
        ),
      ).resolves.toBeDefined()
    })

    it('clears pendingCuts after commit', async () => {
      const root = branch({ id: 'note_1', children: [] })
      const c1 = branch({ id: 'c1', selfLine: 'orphan', parentId: 'old_root', rootId: 'old_root' })
      vi.spyOn(noteStore, "getNote").mockImplementation((id): any =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'c1' ? c1 : undefined,
      )
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
      noteStore.recordCut('c1', 'orphan')
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      setupSaveBatch()

      expect(noteStore.getPendingCuts().has('c1')).toBe(true)
      await repository.saveNote(
        'note_1',
        [{ content: 'note 1', branchId: 'note_1' }],
        new Map([['note_1', []]]),
      )
      expect(noteStore.getPendingCuts().has('c1')).toBe(false)
    })
  })

  // endregion

  // region restoreCutDeletedNotes

  describe('restoreCutDeletedNotes', () => {
    it('flips state=null for each id', async () => {
      const c1 = branch({ id: 'c1', selfLine: 'a', state: 'cut-delete', parentId: 'r', rootId: 'r' })
      const c2 = branch({ id: 'c2', selfLine: 'b', state: 'cut-delete', parentId: 'r', rootId: 'r' })
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'c1' ? c1 : id === 'c2' ? c2 : undefined,
      )
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { batch, setSpy } = setupSaveBatch()

      await repository.restoreCutDeletedNotes(['c1', 'c2'])

      expect(batch.commit).toHaveBeenCalled()
      const writes = setSpy.mock.calls
      expect(writes.length).toBe(2)
      expect(writes.every((c: any[]) => c[1].state === null)).toBe(true)
    })

    it('skips ids that are not in NoteStore', async () => {
      // E.g., the doc was hard-deleted between the user opening Recover and
      // pressing Restore. Skip rather than write a phantom entry.
      vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined)
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { batch, setSpy } = setupSaveBatch()

      await repository.restoreCutDeletedNotes(['ghost-1', 'ghost-2'])

      expect(setSpy.mock.calls.length).toBe(0)
      expect(batch.commit).not.toHaveBeenCalled()
    })

    it('is a no-op for empty input', async () => {
      const { batch } = setupSaveBatch()
      await repository.restoreCutDeletedNotes([])
      expect(batch.commit).not.toHaveBeenCalled()
    })
  })

  // endregion

  // region Create Tests

  describe('createNote', () => {
    it('returns new note ID', async () => {
      vi.mocked(mockAddDoc).mockResolvedValue({ id: 'new_note_id' } as any)

      const noteId = await repository.createNote()

      expect(noteId).toBe('new_note_id')
    })
  })

  describe('createMultiLineNote', () => {
    it('creates parent with children', async () => {
      const ids = ['parent_id', 'child_1', 'child_2']
      let idIdx = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) {
          return { id: ids[idIdx++] } as any
        }
        return { id: args[args.length - 1] } as any
      })

      const batch = { set: vi.fn(), commit: vi.fn().mockResolvedValue(undefined) }
      vi.mocked(mockWriteBatch).mockReturnValue(batch as any)

      const parentId = await repository.createMultiLineNote('Line 1\nLine 2\nLine 3')

      expect(parentId).toBe('parent_id')
      expect(batch.set).toHaveBeenCalledTimes(3) // parent + 2 children
    })

    it('allocates a doc for blank lines', async () => {
      const ids = ['parent_id', 'blank_id', 'child_id']
      let idIdx = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) {
          return { id: ids[idIdx++] } as any
        }
        return { id: args[args.length - 1] } as any
      })

      const batch = { set: vi.fn(), commit: vi.fn().mockResolvedValue(undefined) }
      vi.mocked(mockWriteBatch).mockReturnValue(batch as any)

      await repository.createMultiLineNote('Line 1\n\nLine 3')

      // parent + blank-line doc + Line 3 child
      expect(batch.set).toHaveBeenCalledTimes(3)
    })

    it('treats whitespace-only lines as content, not spacers', async () => {
      const ids = ['parent_id', 'child_1', 'child_2']
      let idIdx = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) {
          return { id: ids[idIdx++] } as any
        }
        return { id: args[args.length - 1] } as any
      })

      const batch = { set: vi.fn(), commit: vi.fn().mockResolvedValue(undefined) }
      vi.mocked(mockWriteBatch).mockReturnValue(batch as any)

      await repository.createMultiLineNote('Line 1\n   \nLine 3')

      // 3 sets: parent + whitespace child + Line 3 child
      expect(batch.set).toHaveBeenCalledTimes(3)
    })
  })

  // endregion

  // region Tree-Format Load Tests

  describe('loadNote - tree format', () => {
    it('loads flat children via tree query', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        const id = args.length > 1 ? args[args.length - 1] : `auto`
        return { id } as DocumentReference
      })
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Root', containedNotes: ['c1', 'c2'] }),
        id: 'root',
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'c1', data: () => ({ content: 'Child 1', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
          { id: 'c2', data: () => ({ content: 'Child 2', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
        ],
        empty: false,
      } as any)

      const { lines } = await repository.loadNote('root')

      // No more auto-appended trailing empty — the persisted shape is what
      // comes back.
      expect(lines).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'Child 1', branchId: 'c1', parentBranchId: 'root' },
        { content: 'Child 2', branchId: 'c2', parentBranchId: 'root' },
      ])
    })

    it('loads nested tree with tabs from depth', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        const id = args.length > 1 ? args[args.length - 1] : `auto`
        return { id } as DocumentReference
      })
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Root', containedNotes: ['a'] }),
        id: 'root',
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'a', data: () => ({ content: 'A', containedNotes: ['b'], parentNoteId: 'root', rootNoteId: 'root' }) },
          { id: 'b', data: () => ({ content: 'B', containedNotes: [], parentNoteId: 'a', rootNoteId: 'root' }) },
        ],
        empty: false,
      } as any)

      const { lines } = await repository.loadNote('root')

      expect(lines).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'A', branchId: 'a', parentBranchId: 'root' },
        { content: '\tB', branchId: 'b', parentBranchId: 'a' },
      ])
    })

    it('filters deleted descendants in tree query', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        const id = args.length > 1 ? args[args.length - 1] : `auto`
        return { id } as DocumentReference
      })
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Root', containedNotes: ['c1', 'c2'] }),
        id: 'root',
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'c1', data: () => ({ content: 'Alive', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
          { id: 'c2', data: () => ({ content: 'Dead', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root', state: 'deleted' }) },
        ],
        empty: false,
      } as any)

      const { lines } = await repository.loadNote('root')

      expect(lines).toHaveLength(2)
      expect(lines[0]).toEqual({ content: 'Root', branchId: 'root', parentBranchId: null })
      expect(lines[1]).toEqual({ content: 'Alive', branchId: 'c1', parentBranchId: 'root' })
    })

    it('drops orphan ref in children and appends stray child linked by parentId', () => {
      // Partial-sync / corrupted-data scenario: root's children names a
      // child that the descendants query didn't return, and a different child
      // is linked by parentId but missing from children. The walk
      // drops the orphan and appends the stray at the end.
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        const id = args.length > 1 ? args[args.length - 1] : 'auto'
        return { id } as DocumentReference
      })
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Root', containedNotes: ['c1', 'missing'] }),
        id: 'root',
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'c1', data: () => ({ content: 'Declared', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
          { id: 's', data: () => ({ content: 'Stray', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
        ],
        empty: false,
      } as any)

      return repository.loadNote('root').then(({ lines }) => {
        expect(lines.map(l => l.content)).toEqual(['Root', 'Declared', 'Stray'])
      })
    })
  })

  describe('loadNoteFullyAwait — partial-children Firestore bypass', () => {
    function seedFirestoreTree() {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        const id = args.length > 1 ? args[args.length - 1] : 'auto'
        return { id } as DocumentReference
      })
      vi.mocked(mockGetDoc).mockResolvedValue({
        exists: () => true,
        data: () => ({ content: 'Root', containedNotes: ['c1', 'c2'] }),
        id: 'root',
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          { id: 'c1', data: () => ({ content: 'Child 1', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
          { id: 'c2', data: () => ({ content: 'Child 2', containedNotes: [], parentNoteId: 'root', rootNoteId: 'root' }) },
        ],
        empty: false,
      } as any)
    }

    // A note absent from the loaded store: getBranch returns undefined even
    // after the brief await, so the loader falls through to the Firestore
    // one-shot. This is the only path that still hits the network.
    function seedAbsentFromStore() {
      vi.spyOn(noteStore, 'awaitNoteLoaded').mockResolvedValue(false)
      vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined)
      vi.spyOn(noteStore, 'getNote').mockReturnValue(undefined)
    }

    it('loadNote reads Firestore when the note is absent from the loaded store', async () => {
      seedAbsentFromStore()
      seedFirestoreTree()

      const { lines } = await repository.loadNote('root')

      expect(lines).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'Child 1', branchId: 'c1', parentBranchId: 'root' },
        { content: 'Child 2', branchId: 'c2', parentBranchId: 'root' },
      ])
    })

    it('loadNoteAwait routes through the same shared loader', async () => {
      seedAbsentFromStore()
      seedFirestoreTree()

      const loaded = await repository.loadNoteAwait('root')

      expect(loaded.lines).toEqual([
        { content: 'Root', branchId: 'root', parentBranchId: null },
        { content: 'Child 1', branchId: 'c1', parentBranchId: 'root' },
        { content: 'Child 2', branchId: 'c2', parentBranchId: 'root' },
      ])
    })

    it('serves healed lines from the in-memory store instead of reading Firestore', async () => {
      // The orphan-view-note case: the branch is present and the store is
      // loaded, but reconstruction healed (getNote().lines null). The loader
      // reconstructs from the in-memory tree — no Firestore round-trip.
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root', selfLine: 'Root', children: ['c1', 'missing'],
        state: null, showCompleted: true, tags: [], onceCache: {},
        parentId: null, rootId: null, path: '',
      } as any)
      vi.spyOn(noteStore, 'getNote').mockReturnValue({ id: 'root', text: 'Root', lines: null } as any)
      const reconstructSpy = vi.spyOn(noteStore, 'reconstructLinesFromCache').mockReturnValue([
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
      ])

      const { lines } = await repository.loadNote('root')

      expect(lines).toEqual([
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
      ])
      expect(reconstructSpy).toHaveBeenCalledWith('root')
      expect(mockGetDoc).not.toHaveBeenCalled()
    })

    it('uses NoteStore fast path when awaitNoteLoaded confirms full tree', async () => {
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root',
        selfLine: 'Root',
        children: ['c1'],
        state: null,
        showCompleted: false,
      } as any)
      vi.spyOn(noteStore, 'getNote').mockReturnValue({
        id: 'root',
        text: 'Root',
        lines: [
          { content: 'Root', branchId: 'root' },
          { content: 'Child 1', branchId: 'c1' },
        ],
        state: null,
        showCompleted: false,
      } as any)

      const result = await repository.loadNote('root')

      expect(result.lines).toEqual([
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
      ])
      expect(result.isDeleted).toBe(false)
      expect(result.showCompleted).toBe(false)
      expect(mockGetDoc).not.toHaveBeenCalled()
    })
  })

  describe('loadNotesWithFullContent - tree format', () => {
    it('reconstructs content from tree descendants', async () => {
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [
          {
            id: 'root',
            data: () => ({ content: 'Root', containedNotes: ['a'] }),
          },
          {
            id: 'a',
            data: () => ({ content: 'A', containedNotes: ['b'], parentNoteId: 'root', rootNoteId: 'root' }),
          },
          {
            id: 'b',
            data: () => ({ content: 'B', containedNotes: [], parentNoteId: 'a', rootNoteId: 'root' }),
          },
        ],
      } as any)

      const notes = await repository.loadNotesWithFullContent()

      expect(notes).toHaveLength(1)
      expect(notes[0]!.id).toBe('root')
      expect(notes[0]!.text).toBe('Root\nA\n\tB')
    })
  })

  // endregion

  // region Nested Save Tests

  describe('saveNote - nested', () => {
    it('saves nested tree structure', async () => {
      let refIdx = 0
      const childIds = ['child_a', 'child_b']
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: childIds[refIdx++] } as any
        return { id: args[args.length - 1] } as any
      })

      const { setSpy } = setupSaveBatch()
      await repository.saveNote('root', [
        { content: 'Root', branchId: 'root' },
        { content: '\tA', branchId: 'child_a' },
        { content: '\t\tB', branchId: 'child_b' },
      ], null)

      expect(setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'child_a')).toBeDefined()
      expect(setSpy.mock.calls.find((c: any[]) => c[0]?.id === 'child_b')).toBeDefined()
    })

    it('returns empty map for empty lines', async () => {
      const result = await repository.saveNote('note_1', [], null)

      expect(result.postSaveChildren.size).toBe(0)
    })

    // Mirrors the Android `StaleLocalBaseRaceTest` post-write contract.
    // The editor uses `postSaveChildren` to refresh its childrenBases
    // without going through the listener cache, side-stepping the race
    // where branches can lag behind a just-committed write.
    it('returns postSaveChildren for the root and every saved descendant', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tA', branchId: 'child_1' },
        { content: '\tB', branchId: 'child_2' },
      ], null)

      expect(result.postSaveChildren.get('note_1')).toEqual(['child_1', 'child_2'])
      expect(result.postSaveChildren.get('child_1')).toEqual([])
      expect(result.postSaveChildren.get('child_2')).toEqual([])
    })
  })

  // endregion

  // region Delete/Restore Tests

  describe('softDeleteNote', () => {
    it('deletes root and new-format descendants', async () => {
      const root = branch({ id: 'note_1' })
      const c1 = branch({ id: 'child_1' })
      const c2 = branch({ id: 'child_2' })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['child_1', 'child_2']))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'child_1' ? c1 : id === 'child_2' ? c2 : undefined,
      )
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { batch, setSpy } = setupSaveBatch()

      await repository.softDeleteNote('note_1')

      // root + 2 children → 3 merge writes; every write flips state.
      expect(setSpy.mock.calls.length).toBe(3)
      expect(setSpy.mock.calls.every((c: any[]) => c[1].state === 'deleted')).toBe(true)
      expect(batch.commit).toHaveBeenCalled()
    })

    it('deletes only root when no descendants', async () => {
      const root = branch({ id: 'note_1' })
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : undefined,
      )
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.softDeleteNote('note_1')

      expect(setSpy.mock.calls.length).toBe(1)
      expect(setSpy.mock.calls[0]![1].state).toBe('deleted')
    })
  })

  describe('undeleteNote', () => {
    it('restores root and new-format descendants', async () => {
      vi.mocked(mockGetDoc).mockResolvedValue({
        data: () => ({ deletionBatchId: 'batch-1' }),
      } as any)
      vi.mocked(mockGetDocs).mockResolvedValue({
        docs: [{ id: 'child_1' }, { id: 'child_2' }], size: 2,
      } as any)
      const root = branch({ id: 'note_1', state: 'deleted' })
      const c1 = branch({ id: 'child_1', state: 'deleted' })
      const c2 = branch({ id: 'child_2', state: 'deleted' })
      vi.spyOn(noteStore, 'getAllDescendantIds').mockReturnValue(new Set(['child_1', 'child_2']))
      vi.spyOn(noteStore, 'getBranch').mockImplementation((id) =>
        id === 'note_1' ? root : id === 'child_1' ? c1 : id === 'child_2' ? c2 : undefined,
      )
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { setSpy } = setupSaveBatch()

      await repository.undeleteNote('note_1')

      expect(setSpy.mock.calls.length).toBe(3)
      // Every write flips state to null.
      expect(setSpy.mock.calls.every((c: any[]) => c[1].state === null)).toBe(true)
    })

  })

  // endregion

  // region NoteStore-loaded invariant guard

  describe('NoteStore-loaded invariant', () => {
    it('saveNote throws NoteStoreNotLoadedError when NoteStore not loaded', async () => {
      vi.spyOn(noteStore, 'isLoaded').mockReturnValue(false)
      await expect(
        repository.saveNote('note_1', [{ content: 'Hello', branchId: 'note_1' }], null),
      ).rejects.toMatchObject({
        name: 'NoteStoreNotLoadedError',
        operation: 'saveNote',
        noteId: 'note_1',
      })
    })

    it('softDeleteNote throws NoteStoreNotLoadedError when NoteStore not loaded', async () => {
      vi.spyOn(noteStore, 'isLoaded').mockReturnValue(false)
      await expect(repository.softDeleteNote('note_1')).rejects.toMatchObject({
        name: 'NoteStoreNotLoadedError',
        operation: 'softDeleteNote',
      })
    })

    it('undeleteNote throws NoteStoreNotLoadedError when NoteStore not loaded', async () => {
      vi.spyOn(noteStore, 'isLoaded').mockReturnValue(false)
      await expect(repository.undeleteNote('note_1')).rejects.toMatchObject({
        name: 'NoteStoreNotLoadedError',
        operation: 'undeleteNote',
      })
    })

    it('saveNoteFromText throws NoteStoreNotLoadedError when NoteStore not loaded', async () => {
      vi.spyOn(noteStore, 'isLoaded').mockReturnValue(false)
      await expect(
        repository.saveNoteFromText('note_1', 'Hello'),
      ).rejects.toMatchObject({
        name: 'NoteStoreNotLoadedError',
        operation: 'saveNoteFromText',
      })
    })

    it('thrown error includes a stack trace pointing at the call site', async () => {
      vi.spyOn(noteStore, 'isLoaded').mockReturnValue(false)
      try {
        await repository.softDeleteNote('note_1')
        expect.fail('expected throw')
      } catch (e) {
        expect(e).toBeInstanceOf(Error)
        expect((e as Error).stack).toMatch(/NoteRepository/)
      }
    })
  })

  // endregion
})

// region matchLinesToIds Tests

describe('matchLinesToIds', () => {
  it('assigns parentId to first line when no existing lines, sentinel to others', () => {
    const result = matchLinesToIds('parent', [], ['Line 1', '\tLine 2'])

    expect(result).toHaveLength(2)
    expect(result[0]).toEqual({ content: 'Line 1', branchId: 'parent' })
    expect(result[1]!.content).toBe('\tLine 2')
    // The descendant id is a fresh branch ID — content matches the regex but
    // every call produces a different token, so we can only check the kind.
    expect(typeof result[1]!.branchId).toBe('string')
    expect(result[1]!.branchId).toMatch(/^[A-Za-z0-9]{20}$/)
  })

  it('matches lines by exact content first', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root' },
      { content: '\tChild A', branchId: 'a' },
      { content: '\tChild B', branchId: 'b' },
    ]

    const result = matchLinesToIds('root', existing, ['Root', '\tChild B', '\tChild A'])

    expect(result[0]!.branchId).toBe('root')
    expect(result[1]!.branchId).toBe('b')
    expect(result[2]!.branchId).toBe('a')
  })

  it('falls back to positional matching for modified lines', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root' },
      { content: '\tOld content', branchId: 'child' },
    ]

    const result = matchLinesToIds('root', existing, ['Root', '\tNew content'])

    expect(result[0]!.branchId).toBe('root')
    expect(result[1]!.branchId).toBe('child')
  })

  it('ensures first line always has parentId', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'other_id' },
    ]

    const result = matchLinesToIds('parent', existing, ['Root'])

    expect(result[0]!.branchId).toBe('parent')
  })

  it('assigns null to new lines without matches', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root' },
    ]

    const result = matchLinesToIds('root', existing, ['Root', '\tBrand new line'])

    expect(result[0]!.branchId).toBe('root')
    expect(result[1]!.branchId).toMatch(/^[A-Za-z0-9]{20}$/)
  })

  it('uses editor branchIds for foreign notes (reparenting from another tree)', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root' },
      { content: '\tExisting child', branchId: 'child1' },
    ]

    const result = matchLinesToIds(
      'root',
      existing,
      ['Root', '\tExisting child', '\tPasted line'],
      ['root', 'child1', 'foreign-note'],
    )

    expect(result[0]!.branchId).toBe('root')
    expect(result[1]!.branchId).toBe('child1')
    expect(result[2]!.branchId).toBe('foreign-note')
  })

  it('prefers content matching over editor branchIds for notes already in tree', () => {
    const existing: NoteLine[] = [
      { content: 'Root', branchId: 'root' },
      { content: '\tChild A', branchId: 'a' },
      { content: '\tChild B', branchId: 'b' },
    ]

    // Editor has branchIds in a different order due to reordering
    const result = matchLinesToIds(
      'root',
      existing,
      ['Root', '\tChild B', '\tChild A'],
      ['root', 'a', 'b'],
    )

    // Content matching should win for in-tree notes
    expect(result[1]!.branchId).toBe('b')
    expect(result[2]!.branchId).toBe('a')
  })

  it('handles editorNoteIds with no existing lines', () => {
    const result = matchLinesToIds(
      'root',
      [],
      ['Root', '\tPasted line'],
      ['root', 'foreign-note'],
    )

    expect(result[0]!.branchId).toBe('root')
    expect(result[1]!.branchId).toBe('foreign-note')
  })
})

// endregion

// region flip — structural parent is authoritative at save
//
// planSave writes each descendant's `parentNoteId` from the structural pointer
// (`NoteLine.parentIndex`, threaded from the editor's `parentBranchId` chain)
// whenever every line carries one. Non-editor callers that build lines from a
// tab-bearing text blob (RecoverScreen, the DSL `saveNoteFromText` import) carry
// no `parentIndex`, so those fall back to the tab derivation.
describe('saveNote - structural parent at save boundary', () => {
  beforeEach(() => {
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
      if (args.length === 1) return { id: 'fresh' } as any
      return { id: args[args.length - 1] } as any
    })
    vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
    vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined)
  })

  const parentIdWrittenFor = (
    setSpy: ReturnType<typeof vi.fn>,
    id: string,
  ): string | undefined => {
    const call = setSpy.mock.calls.find((c: any[]) => c[0]?.id === id)
    return call?.[1]?.parentNoteId
  }

  // Root, A (top-level), B under A. The pointer (B.parentIndex = 1 = A) is the
  // authoritative source.
  const pointerLines = (): NoteLine[] => [
    { content: 'Root', branchId: 'note_1', parentIndex: 0 },
    { content: 'A', branchId: 'a1', parentIndex: 0 },
    { content: 'B', branchId: 'b1', parentIndex: 1 },
  ]

  it('writes each descendant parent from the structural pointer', async () => {
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', pointerLines(), null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1')
  })

  it('pointer wins over the text tab layout when they disagree', async () => {

    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1', parentIndex: 0 },
      { content: 'A', branchId: 'a1', parentIndex: 0 },
      { content: '\tB', branchId: 'b1', parentIndex: 0 },
    ], null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('note_1')
  })

  it('falls back to the tab derivation when lines carry no parentIndex', async () => {
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
      { content: '\tB', branchId: 'b1' },
    ], null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1')
  })
})

// endregion

// Concurrent additions must survive children-list merging and remain reachable by reconstruction,
// including children present by parent pointer but absent from a stale children list.
describe('saveNote - concurrent stray survival + self-heal', () => {
  // Root note_1 with children [a1, b1, y1] — X (x1) has been clobbered out of the
  // parent's children by a stale-remote merge, but x1.parentId still === note_1.
  function seedClobberedTree() {
    const root = branch({ id: 'note_1', selfLine: 'Root', children: ['a1', 'b1', 'y1'] })
    const a1 = branch({ id: 'a1', selfLine: 'A', parentId: 'note_1', rootId: 'note_1' })
    const b1 = branch({ id: 'b1', selfLine: 'B', parentId: 'note_1', rootId: 'note_1' })
    const y1 = branch({ id: 'y1', selfLine: 'Y', parentId: 'note_1', rootId: 'note_1' }) // client B's add
    const x1 = branch({ id: 'x1', selfLine: 'X', parentId: 'note_1', rootId: 'note_1' }) // client A's add — now a stray
    const byId: Record<string, NoteBranch> = { note_1: root, a1, b1, y1, x1 }
    vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['a1', 'b1', 'y1', 'x1']))
    vi.spyOn(noteStore, 'getBranch').mockImplementation((id) => byId[id])
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
  }

  const softDeleteWriteFor = (setSpy: ReturnType<typeof vi.fn>, id: string) =>
    setSpy.mock.calls.find((c: any[]) => c[0]?.id === id && c[1]?.state === NoteState.DELETED)

  const writeTo = (setSpy: ReturnType<typeof vi.fn>, id: string) =>
    setSpy.mock.calls.find((c: any[]) => c[0]?.id === id)

  // The "Fix" save from client B: local lines [Root, A, B, Y], base predates both
  // concurrent adds ([a1, b1]).
  const fixSave = () =>
    repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
      { content: 'B', branchId: 'b1' },
      { content: 'Y', branchId: 'y1' },
    ], new Map([['note_1', ['a1', 'b1']]]))

  it('does not soft-delete the concurrent stray (X survives)', async () => {
    seedClobberedTree()
    const { setSpy } = setupSaveBatch()
    await fixSave()
    expect(softDeleteWriteFor(setSpy, 'x1')).toBeUndefined()
    expect(softDeleteWriteFor(setSpy, 'y1')).toBeUndefined()
  })

  it('a non-originator save does NOT re-link the stray (leaves it for the originator)', async () => {
    // This save's tracked lines don't include X — it's the "winner" that clobbered
    // X out. Per the protocol it leaves X orphaned (still alive) rather than
    // appending it in the wrong place; the originator re-links it in position.
    seedClobberedTree()
    const { setSpy } = setupSaveBatch()
    await fixSave()
    // No write re-links X anywhere — its parent's children come out unchanged
    // ([a1,b1,y1] = stored) so that write is even skipped. X stays a live orphan.
    const relinked = setSpy.mock.calls.some(
      (c: any[]) => Array.isArray(c[1]?.containedNotes) && c[1].containedNotes.includes('x1'),
    )
    expect(relinked).toBe(false)
  })

  it('the ORIGINATOR save re-links the stray in its editor position (via the merge)', async () => {
    // The originating client still holds X in its editor between A and B. Its
    // save's tracked lines include X, so the normal 3-way merge places X in
    // position and anchors the peer's Y — no self-heal, correct order.
    seedClobberedTree()
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
      { content: 'X', branchId: 'x1' }, // X in its intended spot, between A and B
      { content: 'B', branchId: 'b1' },
    ], new Map([['note_1', ['a1', 'b1']]]))
    expect(writeTo(setSpy, 'note_1')?.[1]?.containedNotes).toEqual(['a1', 'x1', 'b1', 'y1'])
    expect(softDeleteWriteFor(setSpy, 'x1')).toBeUndefined()
  })

  it('ORIGINATOR re-links its own line even when its base already had it (no-op-save bug)', async () => {
    // The originator had already SAVED X, so its session base includes X. A peer's
    // stale write then clobbered X out of the note's children. The 3-way merge
    // would read "base has X, remote doesn't ⇒ remote deleted X" and drop it —
    // making the heal save a no-op. X's doc is a live stray (parentId=note_1), so
    // it must be kept and re-linked instead.
    const root = branch({ id: 'note_1', selfLine: 'Root', children: ['a1', 'y1'] }) // X clobbered out; y1 = peer's line
    const a1 = branch({ id: 'a1', selfLine: 'A', parentId: 'note_1', rootId: 'note_1' })
    const y1 = branch({ id: 'y1', selfLine: 'Y', parentId: 'note_1', rootId: 'note_1' })
    const x1 = branch({ id: 'x1', selfLine: 'X', parentId: 'note_1', rootId: 'note_1' }) // live stray
    const byId: Record<string, NoteBranch> = { note_1: root, a1, y1, x1 }
    vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['a1', 'y1', 'x1']))
    vi.spyOn(noteStore, 'getBranch').mockImplementation((id) => byId[id])
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
    const { setSpy } = setupSaveBatch()

    // Originator still holds X in its editor; its base includes X.
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
      { content: 'X', branchId: 'x1' },
    ], new Map([['note_1', ['a1', 'x1']]])) // base HAS x1

    // X is re-linked (not dropped as a phantom deletion); y1 is merged in.
    expect(writeTo(setSpy, 'note_1')?.[1]?.containedNotes).toEqual(['a1', 'y1', 'x1'])
  })

  it('still soft-deletes a genuine user deletion (line was in base)', async () => {
    // D was present at session start (in base + children); the user removed it.
    const root = branch({ id: 'note_1', selfLine: 'Root', children: ['a1', 'd1'] })
    const a1 = branch({ id: 'a1', selfLine: 'A', parentId: 'note_1', rootId: 'note_1' })
    const d1 = branch({ id: 'd1', selfLine: 'D', parentId: 'note_1', rootId: 'note_1' })
    const byId: Record<string, NoteBranch> = { note_1: root, a1, d1 }
    vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['a1', 'd1']))
    vi.spyOn(noteStore, 'getBranch').mockImplementation((id) => byId[id])
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] }) as any)
    const { setSpy } = setupSaveBatch()

    // User removed D; base included D, so it's a real deletion, not a stray.
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
    ], new Map([['note_1', ['a1', 'd1']]]))

    expect(softDeleteWriteFor(setSpy, 'd1')).toBeDefined()
  })
})

// endregion

describe('occurrence writes share their branch save', () => {
  it('retries the same branch/history payload after a rejected save without duplicating the occurrence', async () => {
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args.at(-1), path: (args[0] === 'notesCollection' ? ['notes', ...args.slice(1)] : args.slice(1)).join('/') }) as any)
    const { batch, setSpy } = setupSaveBatch()
    batch.commit.mockRejectedValueOnce(new Error('offline'))
    const entry = { branchId: 'task', anchorMs: 1000, glyph: '☑', due: '1970-01-01T00:00:01', resolvedAt: '1970-01-01T00:00:02' }
    const lines = [
      { content: 'Title', branchId: 'root' },
      { content: '☐ Ping {recur(after: "1d")}', branchId: 'task', historyChange: { entry, remove: false } },
    ]
    await expect(repository.saveNote('root', lines, null)).rejects.toThrow('offline')
    await repository.saveNote('root', lines, null)
    const historyWrites = setSpy.mock.calls.filter(([ref]) => ref.path.startsWith('lineHistory/'))
    expect(historyWrites).toHaveLength(2)
    expect(historyWrites[0]![0].path).toBe(historyWrites[1]![0].path)
    expect(historyWrites[0]![1]).toEqual(historyWrites[1]![1])
  })

  // One occurrence doc shape: the save batch writes exactly what occurrenceToDoc produces (null
  // fields omitted), the shape readPage decodes.
  it('writes the occurrence doc through the shared codec', async () => {
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args.at(-1), path: (args[0] === 'notesCollection' ? ['notes', ...args.slice(1)] : args.slice(1)).join('/') }) as any)
    const { setSpy } = setupSaveBatch()
    const entry = { branchId: 'task', anchorMs: 1000, glyph: '⊘', due: '1970-01-01T00:00:01', resolvedAt: null }
    await repository.saveNote('root', [
      { content: 'Title', branchId: 'root' },
      { content: '☐ Ping {recur(after: "1d")}', branchId: 'task', historyChange: { entry, remove: false } },
    ], null)
    const [ref, data] = setSpy.mock.calls.find(([r]) => r.path.startsWith('lineHistory/'))!
    expect(ref.path).toBe(`lineHistory/task/occurrences/${occurrenceId(1000)}`)
    expect(data).toEqual(occurrenceToDoc(entry, data.userId))
    expect('resolvedAt' in data).toBe(false)
  })

  it.each([false, true])('keeps history mutation (remove=%s) and branch update atomic across the batch limit', async remove => {
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args.at(-1), path: (args[0] === 'notesCollection' ? ['notes', ...args.slice(1)] : args.slice(1)).join('/') }) as any)
    const batches: { set: ReturnType<typeof vi.fn>; delete: ReturnType<typeof vi.fn>; commit: ReturnType<typeof vi.fn> }[] = []
    vi.mocked(mockWriteBatch).mockImplementation(() => {
      const batch = { set: vi.fn(), delete: vi.fn(), commit: vi.fn().mockResolvedValue(undefined) }
      batches.push(batch)
      return batch as any
    })
    const entry = { branchId: 'recurring', anchorMs: 1000, glyph: '☑', due: '1970-01-01T00:00:01', resolvedAt: '1970-01-01T00:00:02' }
    await repository.saveNote('root', [
      { content: 'Title', branchId: 'root' },
      ...Array.from({ length: 505 }, (_, i) => ({ content: 'Line ' + i, branchId: 'line' + i })),
      { content: '☐ Ping {recur(after: "1d")}', branchId: 'recurring', historyChange: { entry, remove } },
    ], null)
    const mutation = batches.find(batch => (remove ? batch.delete : batch.set).mock.calls.some(([ref]) => ref.path.startsWith('lineHistory/')))
    expect(mutation).toBeDefined()
    expect(mutation!.set.mock.calls.some(([ref]) => ref.path === 'notes/recurring')).toBe(true)
    expect(batches.length).toBeGreaterThan(1)
    expect(batches.every(batch => batch.set.mock.calls.length + batch.delete.mock.calls.length <= 500)).toBe(true)
  })
})
