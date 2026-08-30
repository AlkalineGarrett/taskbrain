import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { EditSession, type BaselineSnapshot } from '@/editor/EditSession'
import { UndoManager, type UndoManagerState } from '@/editor/UndoManager'
import { toEditorLines, structuralSignature, signaturesEqual, type EditorLineInput, type NoteLine } from '@/data/Note'
import { NoteRepository, type SaveResult } from '@/data/NoteRepository'
import { DeletionSource } from '@/data/DeletionSource'
import { noteStatsRepo } from '@/data/NoteStatsRepository'
import { lineHistoryRepo } from '@/data/LineHistoryRepository'
import { noteStore } from '@/data/NoteStore'
import { flattenGuardPromptStore } from '@/data/flattenGuardPrompt'
import { flattenGuardStore } from '@/data/FlattenGuardStore'
import { clearAcceptedFlatten, distinctParentCount, dumpLinesWithRawBranch, isFlattenAccepted, normalizedParents } from '@/data/flattenGuard'
import { wireFlattenGuardEditOp } from '@/editor/flattenGuardEditOp'
import { getDb, getDbAsync, auth } from '@/firebase/config'
import { ERROR_LOAD, ERROR_SAVE, SAVE_ERROR_BANNER } from '@/strings'

const PENDING_SAVE_ERROR_KEY = 'pendingSaveError'
const VIEW_DWELL_MS = 1500
const VIEW_COOLDOWN_MS = 5 * 60 * 1000
const lastViewWriteMs = new Map<string, number>()

/**
 * Editor-specific state cache for instant tab switching.
 * Stores the editor's lines (text + branchIds together, sourced from a single
 * `editorState.lines` snapshot) so a cached restore can't drift into id/text
 * misalignment after edits that add, remove, or reorder lines. Also carries the
 * session's clean [baseline] so `isDirty` (a baseline comparison, not a flag)
 * is correct after a switch-back with unsaved edits.
 */
interface EditorCacheEntry {
  editorLines: EditorLineInput[]
  baseline: BaselineSnapshot
  dirty: boolean
}
const editorStateCache = new Map<string, EditorCacheEntry>()

export function useEditor(noteId: string | undefined) {
  const [editorState] = useState(() => new EditorState())
  const [undoManager] = useState(() => new UndoManager())
  const [controller] = useState(() => new EditorController(editorState, undoManager))

  const [loading, setLoading] = useState(true)
  const [loadedNoteId, setLoadedNoteId] = useState<string | null>(null)
  const [showLoading, setShowLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [saveError, setSaveError] = useState<string | null>(null)
  const [showCompleted, setShowCompleted] = useState(true)

  /**
   * The main editor's session — the same [EditSession] abstraction the embedded
   * (inline) editor uses, so dirty detection, the 3-way-merge base, the save
   * payload, the created-id remap, and the external-reload body are single-
   * sourced instead of reimplemented de-normalized (see task #30 /
   * `docs/main-vs-inline-editor.md`). Recreated per note on load (one session =
   * one note, matching the inline sessions) over the stable [editorState] /
   * [controller]. `dirty` below is derived from `mainSession.isDirty` — a
   * baseline comparison that (like the inline sessions) also catches structural-
   * only edits and correctly flips false on undo-back-to-original.
   */
  const mainSessionRef = useRef<EditSession | null>(null)
  const createMainSession = useCallback((id: string) => {
    mainSessionRef.current = new EditSession(id, editorState, controller)
  }, [editorState, controller])

  // Check for save errors persisted from a previous unmount/beforeunload
  useEffect(() => {
    try {
      const raw = sessionStorage.getItem(PENDING_SAVE_ERROR_KEY)
      if (raw) {
        sessionStorage.removeItem(PENDING_SAVE_ERROR_KEY)
        const { message } = JSON.parse(raw) as { message: string }
        setSaveError(message)
      }
    } catch { /* sessionStorage may be unavailable */ }
  }, [])

  // Force re-render when editor state changes
  const [, setRenderVersion] = useState(0)

  // `dirty` is derived from the session (baseline comparison), recomputed each
  // render. Edits re-render via `onTextChange`'s `setRenderVersion` bump below,
  // so the derived value (and the Save button) stay live without a flag setter.
  const dirty = mainSessionRef.current?.isDirty ?? false

  // Don't carry a flatten prompt across a note switch (e.g. a flush during
  // "close without save" can set one as the screen tears down). A flatten acceptance
  // is scoped to the editing session of that note, so drop it too.
  useEffect(() => {
    flattenGuardPromptStore.dismiss()
    return () => {
      if (noteId) clearAcceptedFlatten(noteId)
    }
  }, [noteId])

  // Flatten guard, live-op detection (Stage 3) for the MAIN editor: catch an
  // indent/unindent/paste that collapses the note to the top level, before any save.
  useEffect(() => {
    wireFlattenGuardEditOp(editorState, () => noteId)
    return () => {
      editorState.onParentsReassigned = null
    }
  }, [noteId, editorState])

  useEffect(() => {
    editorState.onTextChange = () => {
      setRenderVersion((v) => v + 1)
    }
    editorState.onSelectionChange = () => {
      setRenderVersion((v) => v + 1)
    }
    return () => {
      editorState.onTextChange = null
      editorState.onSelectionChange = null
    }
  }, [editorState])

  // Persist undo state to localStorage
  const undoStorageKey = noteId ? `undo:${noteId}` : null

  useEffect(() => {
    if (!undoStorageKey) return
    // Save undo state periodically and on unmount
    const saveUndoState = () => {
      try {
        const state = undoManager.exportState()
        localStorage.setItem(undoStorageKey, JSON.stringify(state))
      } catch { /* localStorage may be full or unavailable */ }
    }
    const interval = setInterval(saveUndoState, 5000)
    return () => {
      clearInterval(interval)
      saveUndoState()
    }
  }, [undoStorageKey, undoManager])

  // Cache editor state when switching away from a note
  const currentNoteIdRef = useRef<string | undefined>(undefined)
  useEffect(() => {
    return () => {
      const prevId = currentNoteIdRef.current
      const session = mainSessionRef.current
      if (prevId && session && editorState.lines.length > 0) {
        // Snapshot text + branchIds together from `editorState.lines` so cached
        // restores can't drift into id/text misalignment after edits. Carry the
        // session's clean baseline too, so a restore reconstructs `isDirty`
        // (baseline comparison) rather than a lost bool.
        editorStateCache.set(prevId, {
          editorLines: editorState.lines.map((l) => ({
            text: l.text,
            branchIds: [...l.branchIds],
            parentBranchId: l.parentBranchId,
          })),
          baseline: session.snapshotBaseline(),
          dirty: session.isDirty,
        })
      }
    }
  }, [noteId, editorState])

  const dirtyRef = useRef(dirty)
  dirtyRef.current = dirty

  // Load note
  useEffect(() => {
    if (!noteId) return
    currentNoteIdRef.current = noteId

    let cancelled = false

    const populateEditor = (
      editorLines: EditorLineInput[],
    ) => {
      if (cancelled) return
      editorState.initFromNoteLines(editorLines)
      editorState.requestFocusUpdate()
      // The main editor's session — captures baseline + childrenBases from the
      // just-loaded editor state (a clean load is not dirty). The cached-dirty
      // path below re-adopts the carried baseline afterward so the unsaved delta
      // reads as dirty.
      createMainSession(noteId)

      // Restore persisted undo state or set fresh baseline
      controller.resetUndoHistory()
      const savedUndoKey = `undo:${noteId}`
      try {
        const savedUndo = localStorage.getItem(savedUndoKey)
        if (savedUndo) {
          const state = JSON.parse(savedUndo) as UndoManagerState
          undoManager.importState(state)
        } else {
          undoManager.setBaseline(editorState.lines, editorState.focusedLineIndex)
        }
      } catch {
        undoManager.setBaseline(editorState.lines, editorState.focusedLineIndex)
      }

      // Arm the pending snapshot for the FIRST edit after load. Without this,
      // `markContentChanged` no-ops on the first keystroke (it requires a pending
      // snapshot, which is only set by beginEditingLine on a focus CHANGE), so the
      // first edit on the auto-focused line was silently dropped from undo history
      // and unrecoverable (undo audit BUG A). Android already does this on load.
      const focusedLine = editorState.lines[editorState.focusedLineIndex]
      if (focusedLine) {
        undoManager.beginEditingLine(
          editorState.lines,
          editorState.focusedLineIndex,
          focusedLine.effectiveId,
        )
      }

      setLoading(false)
      setLoadedNoteId(noteId)
    }

    // Check editor state cache for instant tab switch with unsaved edits
    const cached = editorStateCache.get(noteId)
    editorStateCache.delete(noteId)

    let recordViewTimer: ReturnType<typeof setTimeout> | null = null
    const scheduleRecordView = () => {
      const last = lastViewWriteMs.get(noteId)
      if (last !== undefined && Date.now() - last < VIEW_COOLDOWN_MS) return
      recordViewTimer = setTimeout(() => {
        if (cancelled) return
        noteStatsRepo.recordView(noteId)
          .then(() => { lastViewWriteMs.set(noteId, Date.now()) })
          .catch((e) => { console.error('recordView failed', e) })
      }, VIEW_DWELL_MS)
    }
    const cleanup = () => {
      cancelled = true
      if (recordViewTimer) clearTimeout(recordViewTimer)
    }

    if (cached?.dirty) {
      // Restore unsaved edits immediately for instant display, then re-adopt the
      // carried clean baseline so the unsaved delta reads as dirty (the session
      // captured the restored — already-edited — content as its baseline).
      populateEditor(cached.editorLines)
      mainSessionRef.current?.adoptBaseline(cached.baseline)
      setShowLoading(false)
      scheduleRecordView()

      // Refresh editor line IDs from NoteStore once any inflight save echoes
      // through (the fire-and-forget switch-away save may have created new
      // child notes with IDs we don't have yet). If NoteStore is stale, we
      // skip silently — the next save's reconcile path recovers IDs.
      void (async () => {
        await noteStore.awaitPendingSave(noteId)
        if (cancelled) return
        const storeLines = noteStore.getNote(noteId)?.lines
        if (!storeLines) {
          // We have cached unsaved edits for this note, so we expected
          // NoteStore to know about it. Warn only when the rawNote is
          // also absent — a missing-from-rawNotes case is anomalous,
          // whereas getNote(...)?.lines being null for a present-but-
          // healed tree is the documented null-on-partial contract.
          if (noteStore.isLoaded() && !noteStore.getBranch(noteId)) {
            console.warn(
              `[useEditor] cached-dirty refresh: note ${noteId} missing from ` +
              `loaded NoteStore. Editor line IDs will be stale until next save.\n` +
              `Stack:\n${new Error().stack ?? '(unavailable)'}`,
            )
          }
          return
        }
        // Structural compare (note-types.md Anti-pattern 5): (tab-free text,
        // parentBranchId) per line. Safe to use storeLines here because this path
        // both COMPARES and re-anchors against the same storeLines — no
        // Note.text-vs-.lines (D6) divergence to protect against.
        if (signaturesEqual(structuralSignature(storeLines), editorState.structuralSignature())) {
          editorState.updateBranchIds(storeLines.map((l) => [l.branchId]))
          // Content matches the just-echoed save — re-anchor the baseline to the
          // now-current (real-id) state so the session is no longer dirty.
          mainSessionRef.current?.markSaved()
          setRenderVersion((v) => v + 1)
        }
      })()

      return cleanup
    }

    // Canonical clean-load path: prefer the live NoteStore snapshot; fall back
    // to Firestore only when the store hasn't loaded yet or doesn't have the
    // note (e.g., immediately after createNote, before the listener echo).
    setLoading(true)
    const loadNote = async () => {
      try {
        setError(null)
        await noteStore.awaitPendingSave(noteId)
        if (cancelled) return

        if (noteStore.isLoaded()) {
          const rawNote = noteStore.getBranch(noteId)
          const storeLines = rawNote ? noteStore.getNote(noteId)?.lines : undefined
          if (rawNote && storeLines) {
            setShowCompleted(rawNote.showCompleted ?? true)
            populateEditor(toEditorLines(storeLines))
            setShowLoading(false)
            scheduleRecordView()
            return
          }
        }

        // getDbAsync (not getDb) so a load fired at mount/effect time before
        // the visibility observer's async start() settles — cold boot, a
        // discarded-tab restore, or a remount racing wake-from-idle — waits
        // for Firestore to start instead of throwing "not started" and
        // rendering the full-screen error branch (blanking the note).
        const db = await getDbAsync()
        if (cancelled) return
        const { lines, showCompleted } = await new NoteRepository(db, auth).loadNote(noteId)
        setShowCompleted(showCompleted)
        populateEditor(toEditorLines(lines))
        setShowLoading(false)
        scheduleRecordView()
      } catch (e) {
        if (!cancelled) {
          setError(e instanceof Error ? e.message : ERROR_LOAD)
          setLoading(false)
          setShowLoading(false)
        }
      }
    }

    void loadNote()
    return cleanup
  }, [noteId, editorState, controller, undoManager])

  // Detect external changes via NoteStore's changedNoteIds subscription.
  // Only fires on incremental Firestore snapshots (never on first load),
  // and provides the set of changed note IDs for targeted checking.
  // Mirrors Android's NoteStore.changedNoteIds → applyNoteContent flow.
  const savingRef = useRef(false)
  // Last-seen (parent-count, lines) per note; the baseline for LOAD detection. The
  // forensic dump is built lazily only when a flatten actually fires, not per echo.
  const lastStructureRef = useRef(new Map<string, { count: number; lines: NoteLine[] }>())
  useEffect(() => {
    if (!noteId) return

    return noteStore.subscribeChangedNoteIds((changedIds) => {
      // Flatten guard, LOAD context: a note that WAS nested reconstructing flat (a
      // remote flat write arriving, or a within-session re-reconstruction). Record
      // always (diagnostic + counter); prompt only for the current note. First sight
      // has no baseline, so it can't false-fire on a cold load.
      for (const id of changedIds) {
        // Skip our OWN in-progress edit of the current note: its reconstruction
        // reflects the user's optimistic flat (already caught by EDIT_OP / SAVE),
        // not a flatten arriving from elsewhere. LOAD is for the latter.
        if (id === noteId && (mainSessionRef.current?.isDirty || savingRef.current)) continue
        if (isFlattenAccepted(id)) continue
        const lines = noteStore.getNote(id)?.lines
        if (!lines) continue
        const newCount = distinctParentCount(normalizedParents(lines))
        const prev = lastStructureRef.current.get(id)
        lastStructureRef.current.set(id, { count: newCount, lines })
        if (prev != null && prev.count >= 2 && newCount <= 1) {
          const detection = {
            noteId: id,
            context: 'LOAD' as const,
            beforeParentCount: prev.count,
            afterParentCount: newCount,
            // Raw branch (parentId/children) alongside each reconstructed line is the
            // decisive signal: rawParentId=root everywhere ⟹ a real write-side flatten;
            // rawParentId pointing at a deeper parent while pBid=root ⟹ reconstruction
            // dropped the nesting (stray-attachment / stale-branches artifact, no data
            // loss). The `prev.lines` raw is read against the CURRENT store (its
            // as-of-then branches are gone), so compare its ids/content, not its raw.
            beforeDump: `prior reconstructed lines (raw = CURRENT store):\n${dumpLinesWithRawBranch(prev.lines, (id) => noteStore.getBranch(id))}`,
            afterDump: `now-flat reconstructed lines:\n${dumpLinesWithRawBranch(lines, (id) => noteStore.getBranch(id))}`,
          }
          flattenGuardStore.recordDetection(detection)
          if (id === noteId) flattenGuardPromptStore.show(detection, null)
        }
      }

      if (!changedIds.has(noteId)) return
      if (mainSessionRef.current?.isDirty) return
      if (savingRef.current) return

      const storeNote = noteStore.getNote(noteId)
      if (!storeNote) return

      // Skip only when the editor already matches the reconstructed content in
      // BOTH text AND structure. Compare the editor's TAB-BEARING form (depth
      // re-encoded from parentBranchId) against storeNote.text (also tab-bearing,
      // and reflecting optimistic updateNoteText writes — unlike storeNote.lines,
      // which lags them, D6). The old `storeNote.text === currentContent`
      // compared tab-bearing vs tab-free, so for any indented note it never
      // matched (reloaded on every echo) AND it missed remote reparents.
      // NOTE (note-types.md Anti-pattern 5): intentionally a tab-bearing string
      // compare, NOT structuralSignature(storeNote.lines). The guard reads
      // storeNote.text (reflects optimistic writes) while the reload below uses
      // storeNote.lines (which LAGS text, D6); comparing the lagging lines could
      // reload stale structure over the editor. Catches indents (via tabs); the
      // residual miss is a same-depth reparent (rare).
      if (storeNote.text === editorState.toTabBearingText()) return

      // Use NoteStore's in-memory tree for noteId mappings + structure.
      const storeLines = storeNote.lines
      // Null = note missing OR reconstruction had to heal. Skip the reload
      // either way; falling through to a repo load on every echo would burn
      // a `DOC_GET` per echo for orphan-bearing notes. Stale view is the
      // accepted trade-off — `notesNeedingFix` banner is the user-facing cue.
      if (!storeLines) return

      // Shared external-reload body (EditSession.reloadFrom): drops the pending-
      // soft-delete tracker (an external reload supersedes any local removals),
      // re-inits the editor tab-free, re-anchors the baseline, and refreshes the
      // 3-way-merge base to the just-loaded remote state. Same sequence the
      // inline sessions use in InlineSessionManager.syncExternalChanges.
      mainSessionRef.current?.reloadFrom(storeLines)
      editorState.requestFocusUpdate()
      setShowCompleted(storeNote.showCompleted ?? true)
      setRenderVersion((v) => v + 1)
    })
  }, [noteId, editorState, controller])

  /**
   * Builds the main editor's tracked lines for inclusion in a multi-note
   * save. The returned [applyResult] writes created ids back to the original
   * EditorState — guarded so a mid-save tab switch doesn't cross-pollinate.
   * [childrenBases] anchors the 3-way merge in planSave at every depth.
   */
  const prepareMainSaveItem = useCallback((targetNoteId: string): {
    trackedLines: NoteLine[]
    childrenBases: Map<string, string[]> | null
    /** Per-line deletion sources recorded by editor removal sites; passed
     *  through to `saveNote` so it can stamp source-tagged
     *  deletionBatchIds. */
    deletionSources: Map<string, DeletionSource>
    /** Joined text of the editor's current lines — used by the save
     *  coordinator for optimistic NoteStore updates. */
    text: string
    /** Tab-bearing lines for the optimistic post-save push (`pushSavedLines`),
     *  or null when a line still has a sentinel id (falls back to text-only). */
    savedLines: NoteLine[] | null
    applyResult: (result: SaveResult) => void
  } => {
    controller.prepareForSave()
    controller.commitUndoState(true)

    // Payload + created-id remap + merge base all come from the session, the
    // same [EditSession] surface the inline sessions use — so the two save paths
    // can't drift on how structure is persisted, how line 0 is pinned, or how
    // created ids are re-applied. Falls back to a session-less build only before
    // the first load (no save can fire then anyway).
    const session = mainSessionRef.current
    const newTracked = session ? session.getTrackedLines() : editorState.toTrackedLines(targetNoteId)
    const childrenBases = session?.getChildrenBases() ?? null
    const deletionSources = controller.consumePendingSoftDeletes()
    const text = editorState.text

    const applyResult = (result: SaveResult) => {
      if (currentNoteIdRef.current !== targetNoteId) return
      // Lines carry real doc ids from creation, so there's no post-save id remap;
      // the baseline the editor holds already matches what was written.
      session?.refreshChildrenBase(result.postSaveChildren)
      session?.markSaved(text)
      setRenderVersion((v) => v + 1)
    }

    return { trackedLines: newTracked, childrenBases: childrenBases, deletionSources, text, savedLines: editorState.toSavedLines(targetNoteId), applyResult }
  }, [editorState, controller])

  // Core save logic — accepts noteId to avoid stale closure bugs. Used by
  // unmount/beforeunload paths.
  const saveNoteById = useCallback(async (targetNoteId: string) => {
    console.debug(`[useEditor] saveNoteById(${targetNoteId}): start`)
    try {
      setSaving(true)
      savingRef.current = true

      const { trackedLines, childrenBases, deletionSources, applyResult } = prepareMainSaveItem(targetNoteId)
      const result = await noteStore.enqueueSave(() =>
        new NoteRepository(getDb(), auth).saveNote(targetNoteId, trackedLines, childrenBases, deletionSources),
      )
      applyResult(result)
      console.debug(`[useEditor] saveNoteById(${targetNoteId}): success`)
    } catch (e) {
      console.error(`[useEditor] saveNoteById(${targetNoteId}) FAILED`, e)
      setSaveError(e instanceof Error ? e.message : ERROR_SAVE)
      throw e // Re-throw so unmount/beforeunload callers can persist the error
    } finally {
      setSaving(false)
      savingRef.current = false
    }
  }, [prepareMainSaveItem])

  const toggleShowCompleted = useCallback(async () => {
    if (!noteId) return
    const newValue = !showCompleted
    setShowCompleted(newValue)
    try {
      await new NoteRepository(getDb(), auth).updateShowCompleted(noteId, newValue)
    } catch (e) {
      console.error('Failed to persist showCompleted:', e)
    }
  }, [noteId, showCompleted])

  // Ref for beforeunload — must always point to the latest noteId
  const noteIdRef = useRef(noteId)
  noteIdRef.current = noteId

  // Auto-save on beforeunload (tab close/refresh)
  useEffect(() => {
    const handler = (e: BeforeUnloadEvent) => {
      if (dirtyRef.current && noteIdRef.current) {
        const targetId = noteIdRef.current
        void saveNoteById(targetId).catch((err) => {
          const msg = err instanceof Error ? err.message : SAVE_ERROR_BANNER
          try { sessionStorage.setItem(PENDING_SAVE_ERROR_KEY, JSON.stringify({ noteId: targetId, message: msg })) } catch { /* ignore */ }
        })
        e.preventDefault()
      }
    }
    window.addEventListener('beforeunload', handler)
    return () => window.removeEventListener('beforeunload', handler)
  }, [saveNoteById])

  // Auto-save on note switch — captures noteId in closure so cleanup
  // saves to the CORRECT note, not the one we're switching TO.
  // (Using saveRef.current here would be a bug: the ref gets updated
  // to the new noteId during render, before this cleanup runs.)
  useEffect(() => {
    const capturedNoteId = noteId
    return () => {
      if (dirtyRef.current && capturedNoteId) {
        // Optimistic update: push dirty content into NoteStore immediately
        // so view directives on the destination note see the edit before
        // the async save completes. Use silent update to avoid triggering
        // a re-render of the outgoing screen (the destination note's render
        // will pick up the new snapshot via getSnapshot()).
        const existing = noteStore.getNote(capturedNoteId)
        if (existing) {
          // Tab-BEARING: Note.text carries outline depth as leading tabs (see
          // note-types.md Anti-pattern 5). Writing the editor's tab-free join here
          // stores the wrong shape, so the destination note's directive re-eval /
          // next reconstruction reads it un-indented until the Firestore echo.
          const dirtyContent = editorState.toTabBearingText()
          noteStore.updateNoteSilently(capturedNoteId, { ...existing, text: dirtyContent })
        }

        void saveNoteById(capturedNoteId).catch((err) => {
          const msg = err instanceof Error ? err.message : SAVE_ERROR_BANNER
          try { sessionStorage.setItem(PENDING_SAVE_ERROR_KEY, JSON.stringify({ noteId: capturedNoteId, message: msg })) } catch { /* ignore */ }
        })
      }
    }
  }, [noteId, editorState, saveNoteById])

  // Phase 6c reconcile-on-open: once a note finishes loading, advance any completed (☑)
  // recurring line whose next occurrence has arrived, append the finished occurrence to
  // line-history, and persist the reset. Idempotent — an advanced (☐) line reconciles to
  // nothing, so the save's own echo re-runs this to a no-op (no ping-pong). Mirrors the
  // post-load reconcile in Android's CurrentNoteScreen.
  useEffect(() => {
    if (!loadedNoteId) return
    const rollovers = controller.reconcileOnLoad(Date.now(), Intl.DateTimeFormat().resolvedOptions().timeZone)
    if (rollovers.length === 0) return
    for (const [branchId, r] of rollovers) {
      void lineHistoryRepo
        .append({ branchId, anchorMs: r.anchorMs, glyph: r.glyph, due: r.dueIso, resolvedAt: r.resolvedAtIso })
        .catch((e) => console.error(`[useEditor] appendLineHistory failed for ${branchId}`, e))
    }
    void saveNoteById(loadedNoteId).catch((e) => console.error('[useEditor] reconcile save failed', e))
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [loadedNoteId])

  const clearSaveError = useCallback(() => setSaveError(null), [])

  // Subscribe to the needs-fix set so the command bar can switch the save
  // button to the warning color when the current note is in it.
  const notesNeedingFix = useSyncExternalStore(
    noteStore.subscribeNotesNeedingFix,
    noteStore.getNotesNeedingFixSnapshot,
  )
  const needsFix = !!(noteId && notesNeedingFix.has(noteId))

  return {
    controller,
    editorState,
    loading,
    loadedNoteId,
    showLoading,
    saving,
    setSaveError,
    error,
    saveError,
    clearSaveError,
    dirty,
    prepareMainSaveItem,
    showCompleted,
    toggleShowCompleted,
    needsFix,
    notesNeedingFix,
  }
}
