import { useCallback, useEffect, useRef, useState } from 'react'
import { doc, updateDoc } from 'firebase/firestore'
import type { NoteLine } from '@/data/Note'
import { NoteRepository, type SaveResult } from '@/data/NoteRepository'
import { DeletionSource } from '@/data/DeletionSource'
import { handleFlattenSaveError } from '@/data/flattenGuardPrompt'
import { noteStore } from '@/data/NoteStore'
import { firestoreUsage } from '@/data/FirestoreUsage'
import type { InlineEditSession } from '@/editor/InlineEditSession'
import type { InlineSessionManager } from '@/editor/InlineSessionManager'
import type { SaveStatus } from '@/components/NoteStatusBar'
import { getDb, auth } from '@/firebase/config'

interface UseSaveCoordinatorOptions {
  noteId: string | null | undefined
  prepareMainSaveItem: (targetNoteId: string) => {
    trackedLines: NoteLine[]
    childrenBases: Map<string, string[]> | null
    deletionSources: Map<string, DeletionSource>
    text: string
    savedLines: NoteLine[] | null
    applyResult: (result: SaveResult) => void
  }
  setSaveError: (msg: string | null) => void
  dirty: boolean
  /** True when the current note is flagged as needing a structural fix
   *  (e.g., orphan refs in `children`). Triggers a main-note save
   *  even when not dirty so the editor's filtered view (which already
   *  drops the orphan) is written through to Firestore. */
  needsFix: boolean
  sessionManager: InlineSessionManager
  invalidateAndRecompute: () => void
  pendingOnceCacheEntries: Record<string, Record<string, unknown>> | null
}

interface SaveSlot {
  noteId: string
  trackedLines: NoteLine[]
  childrenBases: Map<string, string[]> | null
  deletionSources: Map<string, DeletionSource>
  applyResult: (result: SaveResult) => void
}

const EMPTY_SAVE_RESULT: SaveResult = {
  postSaveChildren: new Map(),
}

/**
 * Optimistic post-save NoteStore update for an inline session: push the editor's
 * authoritative tab-bearing lines (via `pushSavedLines`) so readers see the
 * final `.lines` immediately, no Firestore-echo round-trip. Falls back to
 * text-only when a sentinel id is still pending (a new line not yet allocated a
 * real doc); the echo fills `.lines` in that narrower case.
 */
function pushOptimistic(noteId: string, session: InlineEditSession, content: string): void {
  const savedLines = session.editorState.toSavedLines(noteId)
  if (savedLines) noteStore.pushSavedLines(noteId, savedLines)
  else noteStore.updateNoteText(noteId, content)
}

/**
 * Coordinates saving across the main note and all dirty inline sessions.
 *
 * Owns: saveStatus state, the unified saveAll entry point, the
 * inline-session save path, beforeunload + on-unmount auto-save, and the
 * once-cache flush on the main save path.
 */
export function useSaveCoordinator({
  noteId,
  prepareMainSaveItem,
  setSaveError,
  dirty,
  needsFix,
  sessionManager,
  invalidateAndRecompute,
  pendingOnceCacheEntries,
}: UseSaveCoordinatorOptions) {
  /**
   * Single-session save used by unmount/beforeunload paths where the batched
   * saveAll isn't reachable. Partial failures here only ever affect one note.
   */
  const saveInlineSession = useCallback(async (session: InlineEditSession, bypassFlattenGuard = false): Promise<boolean> => {
    console.debug(`[useSaveCoordinator] saveInlineSession(${session.noteId}): start`)
    session.controller.prepareForSave()
    const content = session.getText()
    pushOptimistic(session.noteId, session, content)
    // Unmount/beforeunload path. Uses the structural save (NoteLine[] from
    // the session's own LineStates) rather than the content-matching legacy
    // `saveNoteFromText` — Phase 3 D1 fix.
    // `null` childrenBases means no 3-way merge anchor; acceptable on this path
    // because the session's about to unmount and can't refresh the base.
    const trackedLines = session.getTrackedLines()
    const deletionSources = session.controller.consumePendingSoftDeletes()
    const savePromise = noteStore.enqueueSave(() =>
      new NoteRepository(getDb(), auth)
        .saveNote(session.noteId, trackedLines, null, deletionSources, bypassFlattenGuard),
    )
    noteStore.trackSave(session.noteId, savePromise)
    try {
      await savePromise
      session.markSaved(content)
      invalidateAndRecompute()
      console.debug(`[useSaveCoordinator] saveInlineSession(${session.noteId}): success`)
      return true
    } catch (e) {
      console.error(`[useSaveCoordinator] saveInlineSession(${session.noteId}) FAILED`, e)
      throw e
    }
  }, [invalidateAndRecompute])

  const flushOnceCacheEntries = useCallback(async (): Promise<void> => {
    if (!noteId || !pendingOnceCacheEntries) return
    const updates: Record<string, unknown> = {}
    for (const [cacheKey, value] of Object.entries(pendingOnceCacheEntries)) {
      updates[`onceCache.${cacheKey}`] = value
    }
    try {
      await updateDoc(doc(getDb(), 'notes', noteId), updates)
      firestoreUsage.recordWrite('flushOnceCacheEntries', 'UPDATE')
      // Optimistic: merge the once{...} results into the local note now, so a
      // re-eval before the echo hits the cache instead of re-running.
      const b = noteStore.getBranch(noteId)
      if (b) noteStore.applyLocalWrite([{ ...b, onceCache: { ...b.onceCache, ...pendingOnceCacheEntries }, updatedAt: null }])
    } catch (e) {
      console.error('Failed to persist once cache entries:', e)
    }
  }, [noteId, pendingOnceCacheEntries])

  const [saveStatus, setSaveStatus] = useState<SaveStatus>('idle')
  const anyDirty = dirty || sessionManager.getAllDirtySessions().length > 0

  /**
   * Combines the main editor save (if dirty) and every dirty inline session
   * into a single Firestore batch, so a partial failure can't leave stale
   * content in some notes and saved content in others.
   */
  const saveAll = useCallback(async (bypassFlattenGuard = false) => {
    const dirtySessions = sessionManager.getAllDirtySessions()
    console.debug(`[useSaveCoordinator] saveAll: noteId=${noteId} dirty=${dirty} needsFix=${needsFix} dirtySessions=${dirtySessions.length}`)
    setSaveStatus('saving')
    // needsFix forces a main-note save even when not dirty: the editor's
    // reconstructed view already drops the orphan ref, so writing the
    // current children through to Firestore heals the doc.
    const willSaveMain = !!noteId && (dirty || needsFix)
    if (!willSaveMain && dirtySessions.length === 0) {
      setSaveStatus('saved')
      return
    }

    for (const session of dirtySessions) {
      session.controller.prepareForSave()
      // Advance the hopper window now that the just-checked items are sorted:
      // they drop out and the next unchecked rise, in the SAME synchronous pass as
      // the sort (one visible transition, no store round-trip). Hopper-only —
      // updateHiddenIndices() with no parentShowCompleted would wrongly clear a
      // plain embedded session's completed-collapse set. See docs/hopper.md.
      if (session.hopperVisibleIds != null) {
        session.recomputeHopperVisibleIds()
        session.updateHiddenIndices()
      }
    }

    try {
      const slots: SaveSlot[] = []

      if (willSaveMain && noteId) {
        const main = prepareMainSaveItem(noteId)
        slots.push({
          noteId,
          trackedLines: main.trackedLines,
          childrenBases: main.childrenBases,
          deletionSources: main.deletionSources,
          applyResult: main.applyResult,
        })
        if (main.savedLines) noteStore.pushSavedLines(noteId, main.savedLines)
        else noteStore.updateNoteText(noteId, main.text)
      }

      // Inline session tracked lines come from session.getTrackedLines() —
      // structural path via resolveBranchIds, mirroring the main editor's
      // prepareMainSaveItem. Phase 3 D1 fix: previously this used
      // prepareInlineEditTrackedLines (content-matching), which lost identity
      // on substantially-edited lines.
      const noteRepo = new NoteRepository(getDb(), auth)
      const inlineSlots = dirtySessions.map((session): SaveSlot => {
        const content = session.getText()
        const tracked = session.getTrackedLines()
        return {
          noteId: session.noteId,
          trackedLines: tracked,
          childrenBases: session.getChildrenBases(),
          deletionSources: session.controller.consumePendingSoftDeletes(),
          applyResult: (result) => {
            session.markSaved(content)
            session.refreshChildrenBase(result.postSaveChildren)
          },
        }
      })
      for (let i = 0; i < dirtySessions.length; i++) {
        const session = dirtySessions[i]!
        slots.push(inlineSlots[i]!)
        pushOptimistic(session.noteId, session, session.getText())
      }

      const items = slots.map((s) => ({
        noteId: s.noteId,
        trackedLines: s.trackedLines,
        childrenBases: s.childrenBases,
        deletionSources: s.deletionSources,
      }))
      const savePromise = noteStore.enqueueSave(() => noteRepo.saveNotes(items, bypassFlattenGuard))
      // Single-promise fan-out: every dirty noteId sees the batch in
      // awaitPendingSave, matching the all-or-nothing batch contract.
      for (const slot of slots) noteStore.trackSave(slot.noteId, savePromise)
      const resultsByNote = await savePromise

      for (const slot of slots) {
        slot.applyResult(resultsByNote.get(slot.noteId) ?? EMPTY_SAVE_RESULT)
      }
      // Optimistic UI flip: the save wrote the editor's filtered view as
      // the new children, so the parent no longer references the
      // orphan. Clear before the listener echo arrives.
      if (needsFix && noteId) noteStore.markNoteFixed(noteId)

      await flushOnceCacheEntries()
      invalidateAndRecompute()
      setSaveStatus('saved')
    } catch (e) {
      console.error('saveAll failed:', e)
      // A flatten abort opens the guard dialog; its save-anyway retries the whole
      // batch bypassing the guard. Anything else is a normal error.
      if (handleFlattenSaveError(e, () => void saveAll(true))) {
        // The guard blocked the Firestore write, but the pre-save optimistic push
        // already flattened local lines — revert them so the note shows its real
        // nested structure; un-stick the 'saving' status (note stays dirty).
        if (noteId) noteStore.revertOptimisticLines(noteId)
        for (const s of dirtySessions) noteStore.revertOptimisticLines(s.noteId)
        setSaveStatus('idle')
        return
      }
      setSaveError(e instanceof Error ? e.message : 'Save failed')
      setSaveStatus('partial-error')
    }
  }, [noteId, dirty, needsFix, sessionManager, prepareMainSaveItem, setSaveError, flushOnceCacheEntries, invalidateAndRecompute])

  useEffect(() => {
    if (anyDirty && (saveStatus === 'saved' || saveStatus === 'partial-error')) {
      setSaveStatus('idle')
    }
  }, [anyDirty, saveStatus])

  // Refs for cleanup callbacks (avoid stale closures on unmount/beforeunload)
  const saveInlineSessionRef = useRef(saveInlineSession)
  saveInlineSessionRef.current = saveInlineSession
  const sessionManagerRef = useRef(sessionManager)
  sessionManagerRef.current = sessionManager

  // Refs so the unmount/beforeunload cleanup can surface failures without
  // capturing a stale setter on each save tick.
  const setSaveErrorRef = useRef(setSaveError)
  setSaveErrorRef.current = setSaveError
  const setSaveStatusRef = useRef(setSaveStatus)
  setSaveStatusRef.current = setSaveStatus

  const saveAllDirtyInlineSessions = useCallback(() => {
    for (const session of sessionManagerRef.current.getAllDirtySessions()) {
      void saveInlineSessionRef.current(session).catch((e) => {
        // Surface the failure — previously this catch was a no-op which made
        // unmount/beforeunload inline-save errors invisible to the user.
        console.error(`[useSaveCoordinator] inline session save failed for ${session.noteId}:`, e)
        if (handleFlattenSaveError(e, () => void saveInlineSessionRef.current(session, true))) return
        setSaveErrorRef.current(e instanceof Error ? e.message : 'Inline save failed')
        setSaveStatusRef.current('partial-error')
      })
    }
  }, [])

  useEffect(() => {
    const handler = (e: BeforeUnloadEvent) => {
      if (sessionManagerRef.current.getAllDirtySessions().length > 0) {
        saveAllDirtyInlineSessions()
        e.preventDefault()
      }
    }
    window.addEventListener('beforeunload', handler)
    return () => window.removeEventListener('beforeunload', handler)
  }, [saveAllDirtyInlineSessions])

  // Auto-save dirty inline sessions on note switch (unmount)
  useEffect(() => {
    return () => saveAllDirtyInlineSessions()
  }, [noteId, saveAllDirtyInlineSessions])

  return { saveAll, saveStatus, anyDirty }
}
