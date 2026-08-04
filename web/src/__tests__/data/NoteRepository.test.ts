import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { NoteRepository, matchLinesToIds, ContentDropAbortError } from '../../data/NoteRepository'
import { noteStore } from '../../data/NoteStore'
import { newSentinelBranchId } from '../../data/BranchIdSentinel'
import { structuralWriteWhitelist, setStructuralWriteWhitelistEnabled } from '../../data/StructuralWriteWhitelist'
import { structuralMismatchStore } from '../../data/StructuralMismatchStore'
import { structuralCoverageStore } from '../../data/StructuralCoverageStore'
import { setStructuralParentOracle } from '../../editor/deriveParentBranchIds'
import type { Firestore, DocumentReference } from 'firebase/firestore'
import type { Auth } from 'firebase/auth'
import type { NoteLine } from '../../data/Note'
import type { NoteBranch } from '../../data/NoteBranch'
import { branch } from "../factories"
import { NoteState } from '../../data/NoteState'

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

beforeEach(() => {
  vi.clearAllMocks()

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

      const result = await repository.saveNote('note_1', [
        { content: 'Content', branchId: 'note_1' },
      ], null)

      expect(result.createdBranchIds).toBeInstanceOf(Map)
      expect(batch.commit).toHaveBeenCalled()
    })

    it('creates new child notes and returns their IDs', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) {
          return { id: 'new_child' } as any
        }
        return { id: args[args.length - 1] } as any
      })

      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tNew child', branchId: newSentinelBranchId('typed') },
      ], null)

      expect(result.createdBranchIds.get(1)).toBe('new_child')
    })

    it('persists trailing empty lines as docs', async () => {
      let counter = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: `new_${++counter}` } as any
        return { id: args[args.length - 1] } as any
      })

      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tChild content', branchId: newSentinelBranchId('typed') },
        { content: '', branchId: newSentinelBranchId('typed') },
      ], null)

      expect(result.createdBranchIds.size).toBe(2)
      expect(result.createdBranchIds.get(1)).toBe('new_1')
      expect(result.createdBranchIds.get(2)).toBe('new_2')
    })

    it('persists multiple trailing empty lines as docs', async () => {
      let counter = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: `new_${++counter}` } as any
        return { id: args[args.length - 1] } as any
      })

      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tChild', branchId: newSentinelBranchId('typed') },
        { content: '', branchId: newSentinelBranchId('typed') },
        { content: '', branchId: newSentinelBranchId('typed') },
        { content: '', branchId: newSentinelBranchId('typed') },
      ], null)

      // Child + 3 trailing empties = 4 new docs.
      expect(result.createdBranchIds.size).toBe(4)
      expect(result.createdBranchIds.get(1)).toBe('new_1')
      expect(result.createdBranchIds.get(2)).toBe('new_2')
      expect(result.createdBranchIds.get(3)).toBe('new_3')
      expect(result.createdBranchIds.get(4)).toBe('new_4')
    })

    it('sentinel branchIds are written to a fresh ref via CREATE with userId', async () => {
      // Sentinels routed through the UPDATE (merge) path land on a nonexistent
      // doc with no userId — Firestore rejects as PERMISSION_DENIED.
      const freshRef = { id: 'fresh_id' } as any
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return freshRef
        return { id: args[args.length - 1] } as any
      })

      const { setSpy } = setupSaveBatch()

      const sentinel = '@paste_abc123'
      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tPasted line', branchId: sentinel },
      ], null)

      expect(result.createdBranchIds.get(1)).toBe('fresh_id')

      const writeToFreshRef = setSpy.mock.calls.find((c) => c[0] === freshRef)
      expect(writeToFreshRef).toBeDefined()
      expect(writeToFreshRef![1].userId).toBe(USER_ID)
      expect(writeToFreshRef![1].content).toBe('Pasted line')
      // No merge option → CREATE path.
      expect(writeToFreshRef!.length).toBe(2)

      // And no write was addressed to the sentinel id itself.
      const writeToSentinel = setSpy.mock.calls.find((c) => c[0]?.id === sentinel)
      expect(writeToSentinel).toBeUndefined()
    })

    it('does not alias sentinel to an existing line with identical content', async () => {
      // A sentinel marks a brand-new line (typed/pasted/split). Even when its
      // content happens to match an existing sibling under the same parent,
      // the save must allocate a FRESH doc — never alias to the existing id.
      // Identity is preserved through proper line tracking, not through
      // content matching at save time. (Cut/paste identity preservation is
      // handled separately via the cut-delete state in Phase 8.)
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

      const freshRef = { id: 'fresh_id' } as any
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return freshRef
        return { id: args[args.length - 1] } as any
      })
      setupSaveBatch()

      const sentinel = '@paste_abc123'
      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '• Item A', branchId: sentinel },
      ], null)

      expect(result.createdBranchIds.get(1)).toBe('fresh_id')
      // Sentinels carry no null-id signal, so no user-facing warning is raised.
      expect(raiseWarningSpy).not.toHaveBeenCalled()
    })

    it('treats whitespace-only lines as content', async () => {
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: 'new_child' } as any
        return { id: args[args.length - 1] } as any
      })

      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\t   ', branchId: newSentinelBranchId('typed') }, // Tab + whitespace — whitespace is content
      ], null)

      expect(result.createdBranchIds.get(1)).toBe('new_child')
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

    // --- Phase 6 characterization: implicit reparent-on-save ---
    // These pin behavior the Phase 6 editor refactor will rewrite. They assert
    // the *Firestore shape* (parentNoteId / containedNotes / state), the
    // invariant that must survive the tabs→structural switch. See
    // docs/hierarchical-storage-audit.md "Pre-core independent work". Mirror of
    // the Android emulator tests (NonLeafDeleteBehaviorTest, MoveAcrossParentSaveTest).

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

  // region Multi-note atomic batched save (Phase 2)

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

    it('rolls back all notes when one item trips the content-drop guard', async () => {
      const root1 = branch({ id: 'r1', selfLine: 'Old r1', children: ['a', 'b', 'c', 'd'] })
      const a = branch({ id: 'a', selfLine: 'A', parentId: 'r1', rootId: 'r1' })
      const b = branch({ id: 'b', selfLine: 'B', parentId: 'r1', rootId: 'r1' })
      const c = branch({ id: 'c', selfLine: 'C', parentId: 'r1', rootId: 'r1' })
      const d = branch({ id: 'd', selfLine: 'D', parentId: 'r1', rootId: 'r1' })
      const root2 = branch({ id: 'r2', selfLine: 'Old r2', children: [] })
      setupStore([root1, a, b, c, d, root2], { r1: ['a', 'b', 'c', 'd'], r2: [] })
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => ({ id: args[args.length - 1] } as any))
      const { batch } = setupSaveBatch()

      // r1 drops 3 of 4 children → trips guard. r2 is benign. The whole
      // batch must abort before commit so r2 isn't saved alone.
      await expect(
        repository.saveNotes([
          { noteId: 'r1', childrenBases: null, trackedLines: [
            { content: 'r1', branchId: 'r1' },
            { content: '\tA', branchId: 'a' },
          ] },
          { noteId: 'r2', childrenBases: null, trackedLines: [
            { content: 'New r2', branchId: 'r2' },
          ] },
        ]),
      ).rejects.toBeInstanceOf(ContentDropAbortError)

      expect(batch.commit).not.toHaveBeenCalled()
    })
  })

  // endregion

  // region 3-way children merge (Phase 4)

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
          { content: '\tour-add', branchId: newSentinelBranchId('typed') },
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
          { content: '\t\tour-add', branchId: newSentinelBranchId('typed') },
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
          { content: '\t\tnew-grandchild', branchId: newSentinelBranchId('typed') },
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

  // region Cross-note move via cut-delete (Phase 5)

  describe('saveNote — cut buffer integration', () => {
    afterEach(() => {
      // Singleton noteStore — clear the cut buffer so tests don't leak.
      for (const id of noteStore.getPendingCuts().keys()) noteStore.clearPendingCut(id)
    })

    it('skips soft-delete for a line in the cut buffer (cross-note move pending)', async () => {
      // Editor cut line c1 from note_1; pendingCuts has c1. The editor saves
      // note_1 (no longer has c1). Without Phase 5, c1 would be soft-deleted —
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

      // Phase 3 D4 verification: only one note should claim c1 in children.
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

    it('does NOT trip the content-drop guard when a majority of children are in the cut buffer', async () => {
      // Repro of a real save failure: the user cut 3 of a note's 5 top-level
      // children (parked in the session cut buffer, pending paste). The editor
      // no longer shows them, so they aren't survivors — but they're protected
      // from soft-delete via pendingCuts, so the actual toDelete is EMPTY. The
      // content-drop guard was measuring `children − survivors` (= 3, a majority)
      // instead of the real deletion set, and aborted a save that deletes nothing.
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

  // region restoreCutDeletedNotes (Phase 6)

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
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
        { content: 'Child 2', branchId: 'c2' },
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
        { content: 'Root', branchId: 'root' },
        { content: 'A', branchId: 'a' },
        { content: '\tB', branchId: 'b' },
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
      expect(lines[0]).toEqual({ content: 'Root', branchId: 'root' })
      expect(lines[1]).toEqual({ content: 'Alive', branchId: 'c1' })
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
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
        { content: 'Child 2', branchId: 'c2' },
      ])
    })

    it('loadNoteAwait routes through the same shared loader', async () => {
      seedAbsentFromStore()
      seedFirestoreTree()

      const loaded = await repository.loadNoteAwait('root')

      expect(loaded.lines).toEqual([
        { content: 'Root', branchId: 'root' },
        { content: 'Child 1', branchId: 'c1' },
        { content: 'Child 2', branchId: 'c2' },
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

      const result = await repository.saveNote('root', [
        { content: 'Root', branchId: 'root' },
        { content: '\tA', branchId: newSentinelBranchId('typed') },
        { content: '\t\tB', branchId: newSentinelBranchId('typed') },
      ], null)

      expect(result.createdBranchIds.get(1)).toBe('child_a')
      expect(result.createdBranchIds.get(2)).toBe('child_b')
    })

    it('returns empty map for empty lines', async () => {
      const result = await repository.saveNote('note_1', [], null)

      expect(result.createdBranchIds.size).toBe(0)
      expect(result.postSaveChildren.size).toBe(0)
    })

    // Mirrors the Android `StaleLocalBaseRaceTest` post-write contract.
    // The editor uses `postSaveChildren` to refresh its childrenBases
    // without going through the listener cache, side-stepping the race
    // where branches can lag behind a just-committed write.
    it('returns postSaveChildren for the root and every saved descendant', async () => {
      let counter = 0
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        if (args.length === 1) return { id: `child_${++counter}` } as any
        return { id: args[args.length - 1] } as any
      })
      setupSaveBatch()

      const result = await repository.saveNote('note_1', [
        { content: 'Parent', branchId: 'note_1' },
        { content: '\tA', branchId: newSentinelBranchId('typed') },
        { content: '\tB', branchId: newSentinelBranchId('typed') },
      ], null)

      const aId = result.createdBranchIds.get(1)!
      const bId = result.createdBranchIds.get(2)!
      expect(aId).toBe('child_1')
      expect(bId).toBe('child_2')
      expect(result.postSaveChildren.get('note_1')).toEqual([aId, bId])
      expect(result.postSaveChildren.get(aId)).toEqual([])
      expect(result.postSaveChildren.get(bId)).toEqual([])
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

  // region Content-drop guard

  describe('content-drop guard', () => {
    function setupBatch() {
      setupSaveBatch()
      vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
        return { id: args[args.length - 1] ?? 'new' } as any
      })
    }

    it('aborts when save would soft-delete more than half of declared children', async () => {
      // Existing note has 4 declared children (children), all live.
      // Save sends only 1 child line — would delete 3 of 4 → trips the guard.
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root',
        selfLine: 'Root',
        children: ['c1', 'c2', 'c3', 'c4'],
      } as any)
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'c2', 'c3', 'c4']))
      setupBatch()

      await expect(
        repository.saveNote('root', [
          { content: 'Root', branchId: 'root' },
          { content: '\tonly survivor', branchId: 'c1' },
        ], null),
      ).rejects.toBeInstanceOf(ContentDropAbortError)
    })

    it('passes when save deletes half or fewer of declared children', async () => {
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root',
        selfLine: 'Root',
        children: ['c1', 'c2', 'c3', 'c4'],
      } as any)
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'c2', 'c3', 'c4']))
      setupBatch()

      const result = await repository.saveNote('root', [
        { content: 'Root', branchId: 'root' },
        { content: '\tc1', branchId: 'c1' },
        { content: '\tc2', branchId: 'c2' },
      ], null)
      expect(result.createdBranchIds).toBeInstanceOf(Map)
    })

    it('does not trip when fewer than 3 declared children exist', async () => {
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root',
        selfLine: 'Root',
        children: ['c1', 'c2'],
      } as any)
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1', 'c2']))
      setupBatch()

      const result = await repository.saveNote(
        'root', [{ content: 'Root', branchId: 'root' }], null,
      )
      expect(result.createdBranchIds).toBeInstanceOf(Map)
    })

    it('ignores orphan children refs (declared but not in NoteStore)', async () => {
      // 4 declared, but 3 are orphans (not in existingDescendants). Real
      // declared = ['c1']. Saving with c1 surviving → 0 of 1 to delete.
      vi.spyOn(noteStore, 'getBranch').mockReturnValue({
        id: 'root',
        selfLine: 'Root',
        children: ['c1', 'orphan_a', 'orphan_b', 'orphan_c'],
      } as any)
      vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set(['c1']))
      setupBatch()

      const result = await repository.saveNote('root', [
        { content: 'Root', branchId: 'root' },
        { content: '\tc1', branchId: 'c1' },
      ], null)
      expect(result.createdBranchIds).toBeInstanceOf(Map)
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
    // The descendant id is a fresh sentinel — content matches the regex but
    // every call produces a different token, so we can only check the kind.
    expect(typeof result[1]!.branchId).toBe('string')
    expect(result[1]!.branchId).toMatch(/^@typed_/)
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
    expect(result[1]!.branchId).toMatch(/^@/)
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

// region Phase 6 flip (F1) — save-boundary structural-parent cross-check
//
// planSave cross-checks the pointer-derived parent (threaded onto NoteLine as a
// positional `parentIndex`) against the tab derivation on every threaded save,
// and — for whitelisted canary notes — WRITES parents from the pointer instead
// of tabs. The shadow always runs (records divergence); the whitelist only picks
// the write source. Removed with the tab derivation at the reader flip (F2).
describe('saveNote - Phase 6 flip (F1) save-boundary', () => {
  beforeEach(() => {
    vi.mocked(mockDoc).mockImplementation((...args: any[]) => {
      if (args.length === 1) return { id: 'fresh' } as any
      return { id: args[args.length - 1] } as any
    })
    vi.spyOn(noteStore, 'getDescendantBranchIds').mockReturnValue(new Set())
    vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined)
    structuralWriteWhitelist.clear()
    setStructuralWriteWhitelistEnabled(false)
    setStructuralParentOracle(false)
  })
  afterEach(() => {
    structuralWriteWhitelist.clear()
    setStructuralWriteWhitelistEnabled(false)
    setStructuralParentOracle(false)
  })

  const parentIdWrittenFor = (
    setSpy: ReturnType<typeof vi.fn>,
    id: string,
  ): string | undefined => {
    const call = setSpy.mock.calls.find((c: any[]) => c[0]?.id === id)
    return call?.[1]?.parentNoteId
  }

  // Root, A (top-level), B indented under A. tabs and pointers AGREE: B's parent
  // is A (index 1).
  const consistentLines = (): NoteLine[] => [
    { content: 'Root', branchId: 'note_1', parentIndex: 0 },
    { content: 'A', branchId: 'a1', parentIndex: 0 },
    { content: '\tB', branchId: 'b1', parentIndex: 1 },
  ]

  // Same text ('\tB' → tab parent = A/index 1) but the pointer says root (0) —
  // a deliberate divergence.
  const divergentLines = (): NoteLine[] => [
    { content: 'Root', branchId: 'note_1', parentIndex: 0 },
    { content: 'A', branchId: 'a1', parentIndex: 0 },
    { content: '\tB', branchId: 'b1', parentIndex: 0 },
  ]

  it('non-whitelisted, consistent pointers: writes tab parent, records nothing', async () => {
    const recordSpy = vi.spyOn(structuralMismatchStore, 'record').mockImplementation(() => {})
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', consistentLines(), null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1')
    expect(recordSpy).not.toHaveBeenCalled()
  })

  it('whitelisted, consistent pointers: writes the identical parent', async () => {
    setStructuralWriteWhitelistEnabled(true)
    structuralWriteWhitelist.add('note_1')
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', consistentLines(), null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1')
  })

  it('whitelisted, divergent: WRITES from the pointer (root), not the tab parent', async () => {
    setStructuralWriteWhitelistEnabled(true)
    structuralWriteWhitelist.add('note_1')
    const recordSpy = vi.spyOn(structuralMismatchStore, 'record').mockImplementation(() => {})
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', divergentLines(), null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('note_1') // pointer, not 'a1'
    expect(recordSpy).toHaveBeenCalledWith('note_1', expect.any(Array), 'save-boundary')
  })

  it('non-whitelisted, divergent: still RECORDS but writes the tab parent', async () => {
    const recordSpy = vi.spyOn(structuralMismatchStore, 'record').mockImplementation(() => {})
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', divergentLines(), null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1') // tabs — not whitelisted
    expect(recordSpy).toHaveBeenCalledWith('note_1', expect.any(Array), 'save-boundary')
  })

  it('throwing oracle enabled: a divergence aborts the save (test fail-fast)', async () => {
    setStructuralParentOracle(true)
    setupSaveBatch()
    await expect(repository.saveNote('note_1', divergentLines(), null)).rejects.toThrow('save-boundary')
  })

  it('records F1 coverage shapes on a canary write (canary-save, nested, new-parent-alloc)', async () => {
    setStructuralWriteWhitelistEnabled(true)
    structuralWriteWhitelist.add('note_1')
    const cov = vi.spyOn(structuralCoverageStore, 'record').mockImplementation(() => {})
    setupSaveBatch()
    // Root, A (new/sentinel top line), B under A, C under B — C is a grandchild
    // (nested), and B's parent A is a freshly-allocated doc (new-parent-alloc).
    // Only A is a sentinel so the mock allocates a single fresh id (no collision).
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1', parentIndex: 0 },
      { content: 'A', branchId: newSentinelBranchId('typed'), parentIndex: 0 },
      { content: '\tB', branchId: 'b1', parentIndex: 1 },
      { content: '\t\tC', branchId: 'c1', parentIndex: 2 },
    ], null)
    const labels = cov.mock.calls.map((c) => c[0])
    expect(labels).toContain('f1-canary-save')
    expect(labels).toContain('f1-nested')
    expect(labels).toContain('f1-new-parent-alloc')
  })

  it('does not record F1 coverage for a non-whitelisted note', async () => {
    const cov = vi.spyOn(structuralCoverageStore, 'record').mockImplementation(() => {})
    setupSaveBatch()
    await repository.saveNote('note_1', consistentLines(), null)
    expect(cov).not.toHaveBeenCalled()
  })

  it('non-editor lines (no parentIndex) skip the pointer path entirely', async () => {
    const recordSpy = vi.spyOn(structuralMismatchStore, 'record').mockImplementation(() => {})
    const { setSpy } = setupSaveBatch()
    await repository.saveNote('note_1', [
      { content: 'Root', branchId: 'note_1' },
      { content: 'A', branchId: 'a1' },
      { content: '\tB', branchId: 'b1' },
    ], null)
    expect(parentIdWrittenFor(setSpy, 'b1')).toBe('a1') // tab derivation
    expect(recordSpy).not.toHaveBeenCalled()
  })
})

// endregion

// region Concurrent stray survival + self-heal (was a data-loss bug — pre-existing, not F1)
//
// Two clients add a line under the same parent. Client B's save saw a STALE
// remote (missing client A's line X), so its 3-way `children` merge clobbered X
// out of the parent's `children` list — leaving X a "stray" (its `parentId`
// still points into the tree, but the parent's `children` no longer lists it).
// Reconstruction is parentId-authoritative, so it KEEPS X (appended as a stray)
// and flags the note "needs fix". Previously planSave's survival was `children`-
// list-based, so the next "Fix" save (whose local lines don't include X) both
// soft-deleted X (data loss) AND left the tree needing another fix.
//
// The fix makes survival parentId-authoritative (matching reconstruction) so the
// stray isn't deleted, and re-links it into its parent's written children so the
// note self-heals in that one save.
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
