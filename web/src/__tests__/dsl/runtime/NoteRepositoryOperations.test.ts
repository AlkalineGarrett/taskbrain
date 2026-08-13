import { describe, it, expect, vi, beforeEach } from 'vitest'

// The class calls collection(db, 'notes') in its constructor; the content
// mutations under test don't touch Firestore after the fix (they delegate to the
// injected NoteRepository), so a minimal module mock is enough.
vi.mock('firebase/firestore', () => ({
  collection: vi.fn(() => ({})),
  doc: vi.fn(() => ({ id: 'new-id' })),
  getDoc: vi.fn(async () => ({
    exists: () => true,
    id: 'new-id',
    data: () => ({ userId: 'user-1', content: 'Line 1', path: 'inbox/task' }),
  })),
  getDocs: vi.fn(),
  query: vi.fn(),
  serverTimestamp: vi.fn(() => 'ts'),
  updateDoc: vi.fn(() => Promise.resolve()),
  where: vi.fn(),
}))

// createNote stamps the path via updateAndFetch, which fires a signal bump
// (fire-and-forget). Stub it so the test doesn't need the user-doc Firestore path.
vi.mock('@/data/UserDocSignal', () => ({ UserDocSignal: { bump: vi.fn() } }))

import { NoteRepositoryOperations } from '@/dsl/runtime/NoteRepositoryOperations'
import type { NoteRepository } from '@/data/NoteRepository'
import type { Note } from '@/data/Note'
import { isAllocatedBranchId } from '@/__tests__/support/branchId'

/**
 * Cross-platform mirror of NoteRepositoryOperationsTest.kt. Regression guard for
 * the 2026-05-26 schema split: DSL content mutations (append / setContent) must
 * persist through the branch-aware save path (`saveNoteFromText`), which
 * allocates a Firestore doc per line — NOT a raw single-doc `content` write that
 * collapses a multi-line note into the root branch's first-line-only selfLine.
 */
describe('NoteRepositoryOperations content mutations', () => {
  // A reconstructed two-line note: line 0 is the root branch (id === noteId),
  // line 1 is a child branch with its own id.
  const existingLines = [
    { content: 'Line 1', branchId: 'note-1' },
    { content: 'Line 2', branchId: 'child-1' },
  ]
  const twoLine = { id: 'note-1', text: 'Line 1\nLine 2', lines: existingLines } as unknown as Note
  let repo: NoteRepository
  let ops: NoteRepositoryOperations

  beforeEach(() => {
    repo = {
      loadNoteAwait: vi.fn(async () => twoLine),
      saveNote: vi.fn(async () => ({ createdBranchIds: new Map(), postSaveChildren: new Map() })),
      saveNoteFromText: vi.fn(async () => new Map<number, string>()),
      createMultiLineNote: vi.fn(async () => 'new-id'),
    } as unknown as NoteRepository
    ops = new NoteRepositoryOperations({} as never, 'user-1', repo)
  })

  it('append preserves existing branchIds and adds a fresh sentinel line, via saveNote', async () => {
    await ops.appendToNote('note-1', 'Appended')
    // Structural: existing identities untouched, appended line gets a sentinel.
    expect(repo.saveNote).toHaveBeenCalledTimes(1)
    const saved = (repo.saveNote as unknown as ReturnType<typeof vi.fn>).mock.calls[0]![1] as Array<{ content: string; branchId: string }>
    expect(saved).toHaveLength(3)
    expect(saved[0]).toEqual({ content: 'Line 1', branchId: 'note-1' })
    expect(saved[1]).toEqual({ content: 'Line 2', branchId: 'child-1' })
    expect(saved[2]!.content).toBe('Appended')
    expect(isAllocatedBranchId(saved[2]!.branchId)).toBe(true)
    // NOT the content-matching path.
    expect(repo.saveNoteFromText).not.toHaveBeenCalled()
  })

  it('setContent persists through the branch-aware save path', async () => {
    await ops.updateContent('note-1', 'New A\nNew B')
    expect(repo.saveNoteFromText).toHaveBeenCalledWith('note-1', 'New A\nNew B')
  })

  it('new routes multi-line content through the branch-aware create', async () => {
    await ops.createNote('inbox/task', 'Line 1\nLine 2')
    expect(repo.createMultiLineNote).toHaveBeenCalledWith('Line 1\nLine 2')
  })
})
