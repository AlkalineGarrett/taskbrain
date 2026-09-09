import { describe, it, expect, beforeEach, vi } from 'vitest'
import { act, renderHook, waitFor } from '@testing-library/react'

const { saveChildrenSpy, multiSaveSpy, updateNoteSpy, updateContentIfChangedSpy, pushSavedLinesSpy, getNoteByIdSpy, trackSaveSpy, getNoteLinesByIdSpy, enqueueSaveSpy, markNoteFixedSpy } = vi.hoisted(() => ({
  saveChildrenSpy: vi.fn(),
  multiSaveSpy: vi.fn(),
  updateNoteSpy: vi.fn(),
  updateContentIfChangedSpy: vi.fn(),
  pushSavedLinesSpy: vi.fn(),
  getNoteByIdSpy: vi.fn(),
  trackSaveSpy: vi.fn(),
  getNoteLinesByIdSpy: vi.fn(),
  enqueueSaveSpy: vi.fn(<T,>(op: () => Promise<T>) => op()),
  markNoteFixedSpy: vi.fn(),
}))

vi.mock('@/firebase/config', () => ({
  getDb: () => ({}),
  auth: { currentUser: { uid: 'u1' } },
}))

vi.mock('@/data/NoteRepository', () => {
  class FakeRepo {
    saveNote = saveChildrenSpy
    saveNotes = multiSaveSpy
  }
  return { NoteRepository: FakeRepo }
})

vi.mock('@/data/NoteStore', () => ({
  noteStore: {
    updateNote: updateNoteSpy,
    updateNoteText: updateContentIfChangedSpy,
    pushSavedLines: pushSavedLinesSpy,
    getNote: getNoteByIdSpy,
    getBranch: getNoteByIdSpy,
    getSubtreeNote: () => undefined,
    snapshotChildrenBases: () => new Map(),
    trackSave: trackSaveSpy,
    getNoteLinesById: getNoteLinesByIdSpy,
    enqueueSave: enqueueSaveSpy,
    markNoteFixed: markNoteFixedSpy,
  },
}))

import { InlineSessionManager } from '@/editor/InlineSessionManager'
import { useSaveCoordinator } from '@/hooks/useSaveCoordinator'
import type { SaveResult } from '@/data/NoteRepository'
import { note } from "../factories"

function setup(opts: {
  prepareMainSaveItem?: (id: string) => { trackedLines: { content: string; noteId: string | null }[]; applyResult: (result: SaveResult) => void }
  setSaveError?: (msg: string | null) => void
  dirty?: boolean
  needsFix?: boolean
  noteId?: string | null
  pendingOnceCacheEntries?: Record<string, Record<string, unknown>> | null
  sessionManager?: InlineSessionManager
} = {}) {
  const sessionManager = opts.sessionManager ?? new InlineSessionManager()
  const invalidate = vi.fn()
  const setSaveError = opts.setSaveError ?? vi.fn()
  const applyResult = vi.fn()
  const prepareMainSaveItem = opts.prepareMainSaveItem
    ?? vi.fn((id: string) => ({
      trackedLines: [{ content: 'title', noteId: id }],
      text: 'title',
      applyResult,
    }))
  const utils = renderHook(({ dirty }) =>
    useSaveCoordinator({
      noteId: opts.noteId ?? 'note-1',
      prepareMainSaveItem: prepareMainSaveItem as never,
      setSaveError,
      dirty,
      needsFix: opts.needsFix ?? false,
      sessionManager,
      invalidateAndRecompute: invalidate,
      pendingOnceCacheEntries: opts.pendingOnceCacheEntries ?? null,
    }),
    { initialProps: { dirty: opts.dirty ?? false } },
  )
  return { ...utils, invalidate, sessionManager, prepareMainSaveItem, applyResult, setSaveError }
}

describe('useSaveCoordinator', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    saveChildrenSpy.mockResolvedValue({ createdBranchIds: new Map<number, string>(), postSaveChildren: new Map() })
    multiSaveSpy.mockResolvedValue(new Map<string, Map<number, string>>())
    getNoteByIdSpy.mockReturnValue(note({ id: 'note-1', text: 'old' }))
    getNoteLinesByIdSpy.mockReturnValue(undefined)
  })

  it('saveAll transitions saveStatus from saving to saved on full success', async () => {
    const { result } = setup()
    expect(result.current.saveStatus).toBe('idle')
    await act(async () => { await result.current.saveAll() })
    expect(result.current.saveStatus).toBe('saved')
  })

  // With needsFix=true it must save the main note so the editor's filtered view (which already drops the orphan
// ref) is written through to Firestore, and clear the needs-fix flag.
  it('saveAll runs the main-note save and clears needs-fix when needsFix=true even if not dirty', async () => {
    const { result } = setup({ dirty: false, needsFix: true })
    await act(async () => { await result.current.saveAll() })
    expect(multiSaveSpy).toHaveBeenCalledWith(
      expect.arrayContaining([expect.objectContaining({ noteId: 'note-1' })]),
      false,
    )
    expect(markNoteFixedSpy).toHaveBeenCalledWith('note-1')
    expect(result.current.saveStatus).toBe('saved')
  })

  it('saveAll is a no-op when not dirty and not needs-fix', async () => {
    const { result } = setup({ dirty: false, needsFix: false })
    await act(async () => { await result.current.saveAll() })
    expect(multiSaveSpy).not.toHaveBeenCalled()
    expect(markNoteFixedSpy).not.toHaveBeenCalled()
  })

  it('saveAll reports partial-error when the batched save rejects', async () => {
    multiSaveSpy.mockRejectedValueOnce(new Error('boom'))
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})
    const { result } = setup({ dirty: true })
    await act(async () => { await result.current.saveAll() })
    // dirty=true → anyDirty stays true → the auto-reset effect lands the
    // status back at 'idle' so the user can retry.
    expect(result.current.saveStatus).toBe('idle')
    expect(result.current.anyDirty).toBe(true)
    errorSpy.mockRestore()
  })

  it('reports partial-error and logs when the batched save rejects', async () => {
    const sessionManager = new InlineSessionManager()
    await sessionManager.ensureSessions(
      [note({ id: 'view1', text: 'orig' })],
      async (id) => note({ id, text: 'orig' }),
    )
    const session = sessionManager.getSession('view1')!
    session.editorState.lines[0]!.updateFull('mutated', 7)

    multiSaveSpy.mockRejectedValueOnce(new Error('boom'))
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})

    const { result } = setup({ sessionManager })
    await act(async () => { await result.current.saveAll() })

    expect(errorSpy).toHaveBeenCalledWith('saveAll failed:', expect.any(Error))
    // The session is still dirty after a failed save, so anyDirty stays true
    // and the auto-reset effect lands the status back at 'idle' for retry.
    expect(result.current.anyDirty).toBe(true)
    expect(result.current.saveStatus).toBe('idle')
    errorSpy.mockRestore()
  })

  it('saveStatus resets to idle when content becomes dirty after a save', async () => {
    const { result, rerender } = setup({ dirty: false })
    await act(async () => { await result.current.saveAll() })
    expect(result.current.saveStatus).toBe('saved')

    rerender({ dirty: true })
    await waitFor(() => expect(result.current.saveStatus).toBe('idle'))
  })

  it('anyDirty reflects either main dirty OR a dirty session', async () => {
    const sessionManager = new InlineSessionManager()
    const { result, rerender } = setup({ dirty: false, sessionManager })
    expect(result.current.anyDirty).toBe(false)

    rerender({ dirty: true })
    expect(result.current.anyDirty).toBe(true)

    rerender({ dirty: false })
    await sessionManager.ensureSessions(
      [note({ id: 'view2', text: 'a' })],
      async (id) => note({ id, text: 'a' }),
    )
    sessionManager.getSession('view2')!.editorState.lines[0]!.updateFull('b', 1)
    rerender({ dirty: false })
    expect(result.current.anyDirty).toBe(true)
  })

  it('saving a dirty inline session optimistically updates the store and persists via the atomic batch', async () => {
    const sessionManager = new InlineSessionManager()
    await sessionManager.ensureSessions(
      [note({ id: 'viewX', text: 'orig\nline2' })],
      async (id) => note({
        id,
        text: 'orig\nline2',
        lines: [
          { content: 'orig', branchId: id },
          { content: 'line2', branchId: `${id}-l1` },
        ],
      }),
    )
    const session = sessionManager.getSession('viewX')!
    session.editorState.lines[0]!.updateFull('changed', 7)
    getNoteByIdSpy.mockImplementation((id: string) => note({ id, text: 'old' }))

    const { result, invalidate } = setup({ sessionManager })
    await act(async () => { await result.current.saveAll() })

    // Optimistic store update now pushes the editor's authoritative tab-bearing
    // lines (all ids real), so readers see final `.lines` without the echo.
    expect(pushSavedLinesSpy).toHaveBeenCalledWith(
      'viewX',
      expect.arrayContaining([
        expect.objectContaining({ content: expect.stringContaining('changed'), branchId: 'viewX' }),
      ]),
    )
    // Multi-note path: saveNotes receives an items array containing
    // the dirty inline session, never the single-note saveNoteFromText.
    expect(multiSaveSpy).toHaveBeenCalledWith(
      expect.arrayContaining([
        expect.objectContaining({ noteId: 'viewX' }),
      ]),
      false,
    )
    expect(saveChildrenSpy).not.toHaveBeenCalled()
    expect(invalidate).toHaveBeenCalled()
  })

  // Regression: cross-session paste — a line cut from another inline
  // session and pasted in carries a real noteId from the source session.
  // The structural save path (post-D1) passes those ids through
  // saveNotes' trackedLines verbatim — no detection needed
  // because the structural path doesn't content-match in the first place.
  it('passes the editor per-line branchIds through saveNotes (cross-session paste)', async () => {
    const sessionManager = new InlineSessionManager()
    await sessionManager.ensureSessions(
      [note({ id: 'sessB', text: 'b root\nb child' })],
      async (id) => note({
        id,
        text: 'b root\nb child',
        lines: [
          { content: 'b root', branchId: id },
          { content: 'b child', branchId: `${id}-l1` },
        ],
      }),
    )
    const session = sessionManager.getSession('sessB')!
    // Simulate a cross-session paste: a line carrying a foreign real id.
    session.editorState.lines[1]!.branchIds = ['cut_from_sessA']
    session.editorState.lines[1]!.updateFull('pasted line', 11)
    getNoteByIdSpy.mockImplementation((id: string) => note({ id, text: 'old' }))

    const { result } = setup({ sessionManager })
    await act(async () => { await result.current.saveAll() })

    // The foreign id must appear in the inline-session item's trackedLines.
    expect(multiSaveSpy).toHaveBeenCalledWith(
      expect.arrayContaining([
        expect.objectContaining({
          noteId: 'sessB',
          trackedLines: expect.arrayContaining([
            expect.objectContaining({ branchId: 'cut_from_sessA' }),
          ]),
        }),
      ]),
      false,
    )
  })

  it('on unmount, dirty inline sessions are auto-saved via saveNote', async () => {
    const sessionManager = new InlineSessionManager()
    await sessionManager.ensureSessions(
      [note({ id: 'viewU', text: 'orig' })],
      async (id) => note({ id, text: 'orig' }),
    )
    const session = sessionManager.getSession('viewU')!
    session.editorState.lines[0]!.updateFull('changed', 7)

    const { unmount } = setup({ sessionManager })
    unmount()
    await waitFor(() =>
      expect(saveChildrenSpy).toHaveBeenCalledWith(
        'viewU',
        expect.arrayContaining([expect.objectContaining({ content: 'changed', branchId: 'viewU' })]),
        null,
        expect.any(Map),
        false,
      ),
    )
  })

  it('persists a timer-driven main-note change before React refreshes the dirty flag', async () => {
    const { result } = setup({ dirty: false })
    await act(async () => { await result.current.saveAll(false, true) })
    expect(multiSaveSpy).toHaveBeenCalledTimes(1)
  })
})
