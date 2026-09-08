import { describe, it, expect, beforeEach, vi } from 'vitest'
import { renderHook, waitFor } from '@testing-library/react'

/**
 * Mount-time note loading must await asynchronous Firestore startup, including wake-from-idle and
 * discarded-tab restoration.
 */

const NOT_STARTED = 'Firestore is not started; lifecycle.start() must precede this call'

const { getDbSpy, getDbAsyncSpy, loadNoteSpy, recordViewSpy } = vi.hoisted(() => ({
  getDbSpy: vi.fn(() => { throw new Error(NOT_STARTED) }),
  getDbAsyncSpy: vi.fn<() => Promise<unknown>>(),
  loadNoteSpy: vi.fn<(noteId: string) => Promise<unknown>>(),
  recordViewSpy: vi.fn<() => Promise<void>>(),
}))

vi.mock('@/firebase/config', () => ({
  getDb: getDbSpy,
  getDbAsync: getDbAsyncSpy,
  auth: {},
}))

vi.mock('@/data/NoteRepository', () => {
  class FakeRepo {
    loadNote = loadNoteSpy
  }
  return { NoteRepository: FakeRepo }
})

vi.mock('@/data/NoteStatsRepository', () => ({
  noteStatsRepo: { recordView: recordViewSpy },
}))

const EMPTY_NEEDS_FIX = new Set<string>()

vi.mock('@/data/NoteStore', () => ({
  noteStore: {
    awaitPendingSave: vi.fn().mockResolvedValue(undefined),
    // Force the Firestore-repo fallback (the getDb path), not the in-memory
    // NoteStore path — a stopped lifecycle has an unloaded store anyway.
    isLoaded: vi.fn(() => false),
    getBranch: vi.fn(() => undefined),
    getNote: vi.fn(() => undefined),
    snapshotChildrenBases: vi.fn(() => new Map()),
    subscribeChangedNoteIds: vi.fn(() => () => {}),
    subscribeNotesNeedingFix: vi.fn(() => () => {}),
    getNotesNeedingFixSnapshot: vi.fn(() => EMPTY_NEEDS_FIX),
  },
}))

import { useEditor } from '@/hooks/useEditor'

describe('useEditor load path (wake-from-idle lifecycle race)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getDbSpy.mockImplementation(() => { throw new Error(NOT_STARTED) })
    recordViewSpy.mockResolvedValue(undefined)
    localStorage.clear()
    sessionStorage.clear()
  })

  it('loads the note via getDbAsync even while the lifecycle is stopped', async () => {
    getDbAsyncSpy.mockResolvedValue({})
    loadNoteSpy.mockResolvedValue({
      lines: [
        { content: 'Title', branchId: 'note-1' },
        { content: '\tBody', branchId: 'child-1' },
      ],
      isDeleted: false,
      showCompleted: true,
    })

    const { result } = renderHook(() => useEditor('note-1'))

    await waitFor(() => expect(result.current.loading).toBe(false))

    expect(result.current.error).toBeNull()
    expect(result.current.loadedNoteId).toBe('note-1')
    // the editor is tab-free; depth (Body under Title) lives in parentBranchId.
    expect(result.current.editorState.lines.map((l) => l.text)).toEqual(['Title', 'Body'])
    expect(loadNoteSpy).toHaveBeenCalledWith('note-1')
    // The whole point: the load path must NOT touch the synchronous, throwing
    // getDb while stopped. If it did, error would be set and the note blanked.
    expect(getDbSpy).not.toHaveBeenCalled()
    expect(getDbAsyncSpy).toHaveBeenCalledTimes(1)
  })

  it('surfaces an error when the lifecycle start genuinely fails', async () => {
    // getDbAsync rejecting models start() itself failing (misconfig, etc.) —
    // that is a real failure and must reach the user, not be swallowed.
    getDbAsyncSpy.mockRejectedValue(new Error('start failed'))

    const { result } = renderHook(() => useEditor('note-1'))

    await waitFor(() => expect(result.current.loading).toBe(false))

    expect(result.current.error).toBe('start failed')
    expect(loadNoteSpy).not.toHaveBeenCalled()
  })
})
