import { displaySettingsStore, type CollapsibleBand } from '@/data/DisplaySettingsStore'
import { DisplayAncestorsContext } from '@/editor/DisplayContext'
import { bandAncestors, bandAncestorsById } from '@/editor/BandCollapse'
import { OccurrenceViews } from '@/components/OccurrenceViews'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Fragment, useCallback, useEffect, useState, useMemo } from 'react'
import type { EditorState } from '@/editor/EditorState'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { noteStore } from '@/data/NoteStore'
import { editorOwnsOrphan } from '@/data/OrphanHeal'
import { isLive, NoteState } from '@/data/NoteState'
import { NoteRepository } from '@/data/NoteRepository'
import { useAllNotes, useNoteStoreError } from '@/hooks/useNoteStore'
import { NoteRepositoryOperations } from '@/dsl/runtime/NoteRepositoryOperations'
import { useEditor } from '@/hooks/useEditor'
import { useDirectives } from '@/hooks/useDirectives'
import { useTabSync } from '@/hooks/useTabSync'
import { useDirectiveMutations } from '@/hooks/useDirectiveMutations'
import { useCompletedLineDisplay } from '@/hooks/useCompletedLineDisplay'
import { useActiveEditorSession } from '@/hooks/useActiveEditorSession'
import { useUnifiedUndo } from '@/hooks/useUnifiedUndo'
import { useSaveCoordinator } from '@/hooks/useSaveCoordinator'
import { useGlobalKeyboardShortcuts } from '@/hooks/useGlobalKeyboardShortcuts'
import { useGutterRouting } from '@/hooks/useGutterRouting'
import { useNoteDeletion } from '@/hooks/useNoteDeletion'
import { useNavigateToNote } from '@/hooks/useNavigateToNote'
import { CommandBar } from '@/components/CommandBar'
import { NoteStatusBar } from '@/components/NoteStatusBar'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { FlattenGuardDialog } from '@/components/FlattenGuardDialog'
import { EditorLineRow } from '@/components/EditorLineRow'
import { CompletedPlaceholderRow } from '@/components/CompletedPlaceholderRow'
import { RecentTabsBar } from '@/components/RecentTabsBar'
import { extractDisplayText } from '@/data/TabState'
import { LOADING_NOTE, DELETE_NOTE, DELETE_NOTE_CONFIRM_TITLE, DELETE_NOTE_CONFIRM_MESSAGE, SAVE_ERROR_BANNER, SAVE_ERROR_DISMISS, SYNC_ERROR_BANNER } from '@/strings'
import type { Firestore } from 'firebase/firestore'
import { getDb, getDbAsync, auth } from '@/firebase/config'
import type { NoteOperations } from '@/dsl/runtime/NoteOperations'
import { useFirestoreLifecycleSnapshot } from '@/firebase/useFirestoreLifecycle'
import type { Note } from '@/data/Note'
import type { NoteMutation } from '@/dsl/runtime/NoteMutation'
import { findDirectives, directiveKey } from '@/dsl/directives/DirectiveFinder'
import { executeButtonAction } from '@/dsl/directives/DirectiveExecutor'
import { segmentLine, isViewSegment } from '@/dsl/directives/DirectiveSegmenter'
import { directiveResultToValue } from '@/dsl/directives/DirectiveResult'
import type { ViewVal } from '@/dsl/runtime/DslValue'
import { ViewDirectiveRenderer } from '@/components/ViewDirectiveRenderer'
import { AddLineButton } from '@/components/AddLineButton'
import { addLineGaps } from '@/editor/AddLineGaps'
import { ActiveEditorContext } from '@/editor/ActiveEditorContext'
import { UndoActionsContext } from '@/editor/UndoActionsContext'
import { DisplayContext } from '@/editor/DisplayContext'
import { DirectiveEditingContext } from '@/editor/DirectiveEditingContext'
import { InlineSessionManager } from '@/editor/InlineSessionManager'
import { UnifiedUndoManager } from '@/editor/UnifiedUndoManager'
import styles from './NoteEditorScreen.module.css'

/** Hard cap on the on-tab-switch scroll-reset window. After this we trust
 *  layout has settled and stop fighting any further scrollTop changes,
 *  even if the user hasn't yet signalled scroll intent. */
const SCROLL_RESET_RELEASE_MS = 5000

interface LineViewState {
  /** The resolved ViewVals (paired with segment keys) for view directives
   *  on this line that have at least one matched note — used both to
   *  render flat sibling content rows and to wire the gear's onClick
   *  through to `DirectiveEditingContext`. */
  viewEntries: Array<{ viewVal: ViewVal; segmentKey: string }>
  /** True when the line's only meaningful segments are non-empty view
   *  directives. Such lines hide their own editor row — the view
   *  content occupies the slot and the line's noteId floats off to
   *  the left as a marker. Lines that mix a view directive with other
   *  content (text, prefix, another directive) render normally. */
  isPureViewHost: boolean
}

/** Single pass over `segmentLine` that yields everything the render
 *  loop needs to decide whether to draw the directive line as a row
 *  or hide it in favor of the embedded view's first row. */
function lineViewState(
  lineIndex: number,
  editorState: EditorState,
  directiveResults: Map<string, DirectiveResult>,
): LineViewState {
  const line = editorState.lines[lineIndex]
  if (!line) return { viewEntries: [], isPureViewHost: false }
  const segments = segmentLine(line.text, line.effectiveId, directiveResults, line.branchIds[0])
  const viewEntries: Array<{ viewVal: ViewVal; segmentKey: string }> = []
  let pure = true
  let sawViewDirective = false
  for (const s of segments) {
    if (s.kind === 'Text') {
      if (s.content.trim() !== '') pure = false
      continue
    }
    // Directive segment.
    if (!isViewSegment(s) || !s.result) {
      pure = false
      continue
    }
    const value = directiveResultToValue(s.result)
    if (value?.kind === 'ViewVal' && value.notes.length > 0) {
      viewEntries.push({ viewVal: value, segmentKey: directiveKey(line.effectiveId, s.rangeStart - line.prefix.length) })
      sawViewDirective = true
    } else {
      pure = false
    }
  }
  return { viewEntries, isPureViewHost: pure && sawViewDirective }
}

/** The DSL note-operations surface over a live Firestore + the signed-in user. */
function makeNoteOperations(db: Firestore, uid: string): NoteOperations {
  return new NoteRepositoryOperations(db, uid, new NoteRepository(db, auth))
}

export function NoteEditorScreen() {
  const { noteId: urlNoteId } = useParams<{ noteId: string }>()
  const [searchParams, setSearchParams] = useSearchParams()
  const targetLineId = searchParams.get('target')
  const { controller, editorState, loading, loadedNoteId, showLoading, saving, error, saveError, clearSaveError, setSaveError, dirty, prepareMainSaveItem, showCompleted, needsFix, notesNeedingFix } = useEditor(urlNoteId)
  const toggleBand = async (band: CollapsibleBand) => {
    const context = controller.state.parentId
    // What the top level shows (the note's own setting, then the default) — the state the menu flips.
    const value = displaySettingsStore.resolve(context, [context], band, showCompleted)
    try { await displaySettingsStore.resetBand(context, band, value === 'collapsed' ? 'expanded' : 'collapsed') }
    catch (error) { setSaveError(error instanceof Error ? error.message : String(error)) }
  }


  const noteId = loadedNoteId ?? urlNoteId

  const [sessionManager] = useState(() => new InlineSessionManager())
  const [unifiedUndoManager] = useState(() => new UnifiedUndoManager())

  const allNotes = useAllNotes()
  const syncError = useNoteStoreError()
  const [showDeleteConfirm, setShowDeleteConfirm] = useState(false)
  const [directiveEditingKey, setDirectiveEditingKey] = useState<string | null>(null)
  const directiveEditingCtx = useMemo(
    () => ({ editingKey: directiveEditingKey, setEditingKey: setDirectiveEditingKey }),
    [directiveEditingKey],
  )

  // NoteStore listener is wired by FirestoreLifecycle; nothing to start here.

  const lifecycle = useFirestoreLifecycleSnapshot()

  const currentNote = useMemo(
    () => allNotes.find((n) => n.id === noteId) ?? null,
    [allNotes, noteId],
  )

  const noteOperations = useMemo(() => {
    if (lifecycle.state !== 'started') return undefined
    const userId = auth.currentUser?.uid
    if (!userId) return undefined
    return makeNoteOperations(getDb(), userId)
    // Re-create on every lifecycle wake so the captured `notesRef` always
    // references a live Firestore instance (terminate(db) invalidates the
    // collection ref from the prior generation).
  }, [lifecycle.generation, lifecycle.state])

  // Note-operations resolved at ACTION time (button tap). The memo above is
  // undefined whenever the tab's Firestore lifecycle isn't `started` — which on
  // web it isn't while the tab sits idle/passive. A button tapped in that state
  // would otherwise no-op (the memo is undefined, and getDb() throws when
  // stopped). getDbAsync() awaits — and kicks — a lifecycle start, so we build a
  // live ops instance on demand. Fixes buttons (main + embedded) on an idle tab.
  const resolveNoteOperations = useCallback(async (): Promise<NoteOperations | undefined> => {
    if (noteOperations) return noteOperations
    const userId = auth.currentUser?.uid
    if (!userId) return undefined
    return makeNoteOperations(await getDbAsync(), userId)
  }, [noteOperations])

  const activeNotes = useMemo(
    () => allNotes.filter((n) => isLive(n.state)),
    [allNotes],
  )

  const { results: directiveResults, mutations: directiveMutations, pendingOnceCacheEntries, invalidateAndRecompute, refreshDirective } =
    useDirectives({
      noteId: loadedNoteId,
      editorState,
      notes: activeNotes,
      currentNote,
      noteOperations,
    })

  const applyDirectiveMutations = useDirectiveMutations(noteId, editorState, controller, directiveMutations)

  useTabSync(noteId, loading, editorState.lines[0]?.text ?? '')

  const {
    activeSession,
    activeSessionRef,
    activeController,
    activateSession,
    deactivateSession,
    activeEditorCtx,
  } = useActiveEditorSession(controller, editorState, sessionManager, unifiedUndoManager, saving)

  const { handleUndo, handleRedo } = useUnifiedUndo({
    unifiedUndoManager,
    controller,
    sessionManager,
    activeSessionRef,
    activateSession,
    deactivateSession,
    invalidateAndRecompute,
  })

  const undoActionsValue = useMemo(() => ({ handleUndo, handleRedo }), [handleUndo, handleRedo])

  const { saveAll, saveStatus, anyDirty } = useSaveCoordinator({
    noteId,
    prepareMainSaveItem,
    setSaveError,
    dirty,
    needsFix,
    sessionManager,
    invalidateAndRecompute,
    pendingOnceCacheEntries,
  })

  // Concurrent-edit auto-heal: if a peer's save clobbered one of OUR lines out of
  // its parent's `children` (leaving it a stray → needsFix), we're the originator
  // and still hold it in position (the needsFix reload is skipped, so the editor
  // keeps our order). Re-save to re-link it where it belongs. Only the owning
  // client matches editorOwnsOrphan, so peers leave it alone and this can't
  // ping-pong. Gated on clean + not-saving so it never fights a live edit or itself.
  useEffect(() => {
    if (!needsFix || dirty || saving || !noteId) return
    const branchIds = editorState.lines.map((l) => l.branchIds[0] ?? '')
    if (!editorOwnsOrphan(branchIds, (id) => noteStore.getBranch(id))) return
    void saveAll()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [needsFix, dirty, saving, noteId, saveAll])

  useGlobalKeyboardShortcuts({
    saveAll,
    controller,
    editorState,
    activeSessionRef,
    handleUndo,
    handleRedo,
  })

  // Per-line segments so the drag/gutter hit-test maps chip clicks to source offsets
  // (a focused directive line renders chips, not raw text). See useGutterRouting.
  const getSegments = useCallback((lineIndex: number) => {
    const l = editorState.lines[lineIndex]
    return l ? segmentLine(l.content, l.effectiveId, directiveResults, l.branchIds[0]) : null
  }, [editorState, directiveResults])

  const {
    editorRef,
    dropCursorRef,
    handleDragStart,
    handleMoveStart,
    handleGutterDragStart,
    handleGutterDragUpdate,
    selectLineRange,
    gutterAnchorRef,
  } = useGutterRouting({
    controller,
    editorState,
    activeSessionRef,
    activateSession,
    deactivateSession,
    unifiedUndoManager,
    getSegments,
    moveDraggingClassName: styles.moveDragging,
  })

  // Reset the scroll container to the top when the loaded note changes.
  // Embedded notes from `{view find(...)}` directives render across many
  // frames as their directive results compute (some via Firestore), and
  // their layout shifts (or focus/textarea-resize side-effects) can pull
  // scrollTop down between renders.
  //
  // Strategy: snap scrollTop back to 0 whenever the container fires a
  // `scroll` event from anything other than user input. Listening to
  // `scroll` is essentially free when nothing is scrolling — far better
  // than per-frame polling. Stop on first wheel/touch/keydown so the
  // user can scroll freely once async rendering has settled. The cap
  // bounds the worst case if a user neither scrolls nor types.
  //
  // Disabled when the URL carries a `?target=<id>` scroll target — the
  // target-scroll effect below handles that case by landing on the
  // requested line instead of the top.
  useEffect(() => {
    if (targetLineId) return
    const el = editorRef.current
    if (!el) return
    el.scrollTop = 0

    let releaseToUser = false
    const release = () => { releaseToUser = true }
    const onScroll = () => {
      if (releaseToUser) return
      if (el.scrollTop !== 0) el.scrollTop = 0
    }
    el.addEventListener('scroll', onScroll, { passive: true })
    el.addEventListener('wheel', release, { passive: true })
    el.addEventListener('touchstart', release, { passive: true })
    el.addEventListener('keydown', release, { passive: true })
    const cap = window.setTimeout(release, SCROLL_RESET_RELEASE_MS)

    return () => {
      release()
      window.clearTimeout(cap)
      el.removeEventListener('scroll', onScroll)
      el.removeEventListener('wheel', release)
      el.removeEventListener('touchstart', release)
      el.removeEventListener('keydown', release)
    }
  }, [loadedNoteId, editorRef, targetLineId])

  // Consume `?target=<id>` once the URL note has loaded: locate the line
  // carrying that id in editorState, focus it, request a scroll-into-view
  // (the focused EditorLine's effect handles the actual scroll), and
  // clear the param. Same primitives as Android.
  useEffect(() => {
    if (!targetLineId) return
    if (loading || loadedNoteId !== urlNoteId) return
    const idx = editorState.lines.findIndex((l) => l.branchIds.includes(targetLineId))
    if (idx < 0) {
      // Lines not yet reconstructed at this loadedNoteId transition, or
      // the target isn't in this tree. Clear so the param doesn't linger.
      setSearchParams({}, { replace: true })
      return
    }
    controller.focusLine(editorState.lines[idx]!.effectiveId)
    editorState.requestScrollIntoView()
    setSearchParams({}, { replace: true })
  }, [targetLineId, loading, loadedNoteId, urlNoteId, controller, editorState, setSearchParams])

  const { handleDeleteNote, handleRestoreNote } = useNoteDeletion(noteId)
  const navigateToNote = useNavigateToNote()
  const navigate = useNavigate()

  // Create a new note and open it — mirrors the note list's "+ New note" button,
  // so the action is reachable without leaving the editor. Uses NoteRepository
  // directly rather than useNotes() to avoid pulling the notes-list subscriptions
  // into this screen.
  const handleNewNote = useCallback(async () => {
    try {
      const id = await new NoteRepository(getDb(), auth).createNote()
      navigate(`/note/${id}`)
    } catch (e) {
      window.alert(`Failed to create note: ${e instanceof Error ? e.message : String(e)}`)
    }
  }, [navigate])

  const handleCopyReference = loadedNoteId
    ? async () => {
        try {
          await navigator.clipboard.writeText(`note(id: "${loadedNoteId}")`)
        } catch (e) {
          window.alert(`Copy failed: ${e instanceof Error ? e.message : String(e)}`)
        }
      }
    : undefined

  // Per-focused-line copy-reference. Every line already carries a real doc id
  // from creation, so the reference is stable even before the line saves (the
  // save writes the doc under that id).
  const handleCopyReferenceLine = () => {
    const state = activeController.state
    const line = state.lines[state.focusedLineIndex]
    const realId = line?.branchIds[0]
    if (!realId) return
    // A per-LINE reference addresses a branch — the root note only for line 0, a
    // CHILD branch for every body line. `note(id:)` is root-only (a child id
    // yields "Invalid note"), so emit `branch(id:)`, the general branch addresser
    // (≡ note() for a root). See docs/hopper.md.
    navigator.clipboard.writeText(`branch(id: "${realId}")`).catch((e) => {
      window.alert(`Copy failed: ${e instanceof Error ? e.message : String(e)}`)
    })
  }

  const { displayItems, fadedIndices, expandBand } = useCompletedLineDisplay(editorState, controller)
  // One effectiveId→line map per render, reused by every row's bandAncestors call.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const bandById = useMemo(() => bandAncestorsById(editorState.lines), [editorState.lines, editorState.lines.map(l => l.effectiveId).join(',')])
  const viewStates = new Map(displayItems.flatMap((item) =>
    item.type === 'visible' ? [[item.realIndex, lineViewState(item.realIndex, editorState, directiveResults)] as const] : []))
  const viewHosts = new Set([...viewStates].filter(([, v]) => v.viewEntries.length > 0).map(([index]) => index))
  const addLineGapDepths = addLineGaps(editorState.lines.length, viewHosts, editorState.tabDepthsFromStructure())
  const addLineButton = (gap: number) => {
    const depth = addLineGapDepths.get(gap)
    return depth == null ? null : <AddLineButton onAdd={() => controller.insertEmptyLine(gap, depth)} />
  }

  const handleDirectiveEdit = (occurrenceKey: string, newSourceText: string) => {
    for (const line of editorState.lines) {
      const directive = findDirectives(line.content).find(
        d => directiveKey(line.effectiveId, d.startOffset) === occurrenceKey,
      )
      if (!directive) continue
      controller.confirmDirectiveEdit(line.effectiveId, directive.startOffset, directive.endOffset, newSourceText)
      invalidateAndRecompute()
      return
    }
  }

  // Runs a button directive's action on tap against [targetNote]. The action lambda
  // isn't evaluated at render time — this executes it. Content mutations are applied
  // to the target editor (via [applyMutations], which then saves) rather than
  // persisted by the DSL, so there is a single writer (see executeButtonAction /
  // handleAppend). Used for both the main note (below) and, via ActiveEditorContext,
  // an embedded {view} note — which is why it's note-parameterized.
  const runViewButton = useCallback(
    async (targetNote: Note | null, sourceText: string, applyMutations: (mutations: NoteMutation[]) => void): Promise<void> => {
      const ops = await resolveNoteOperations()
      if (!ops) return
      const { mutations, awaitMutations } = executeButtonAction(sourceText, activeNotes, targetNote, ops)
      applyMutations(mutations)
      // Await the (possibly async) action so the chip stays grayed-out until it
      // finishes; throw on failure so it flips to the error state.
      const errors = await awaitMutations()
      invalidateAndRecompute()
      if (errors.length > 0) {
        console.error('[button] action mutation failed:', errors[0])
        throw errors[0] instanceof Error ? errors[0] : new Error(String(errors[0]))
      }
    },
    [resolveNoteOperations, activeNotes, invalidateAndRecompute],
  )

  // The main editor is just runViewButton with the open note as target and the main
  // editor's own mutation applier.
  const handleButtonClick = (sourceText: string): Promise<void> =>
    runViewButton(currentNote, sourceText, applyDirectiveMutations)

  const activeEditorCtxValue = useMemo(
    () => ({ ...activeEditorCtx, runViewButton }),
    [activeEditorCtx, runViewButton],
  )

  if (showLoading) {
    return <div className="loading">{LOADING_NOTE}</div>
  }

  if (error) {
    return (
      <div style={{ maxWidth: 800, margin: '0 auto', padding: '1rem' }}>
        <p style={{ color: 'var(--color-error-hover)' }}>{error}</p>
      </div>
    )
  }

  return (
    <div className={styles.container}>
      <RecentTabsBar
        notesNeedingFix={notesNeedingFix}
        currentTab={
          loadedNoteId
            ? {
                noteId: loadedNoteId,
                displayText: extractDisplayText(editorState.lines[0]?.text ?? ''),
              }
            : null
        }
      />

      {/* Two bars above the note, mirroring Android: the NoteStatusBar (save +
          undo/redo + note menu) on top, then the CommandBar (per-line controls).
          Android puts the CommandBar below the note; on web both sit above — the
          one intentional layout difference. */}
      <NoteStatusBar
        onSave={saveAll}
        onNewNote={handleNewNote}
        onUndo={handleUndo}
        onRedo={handleRedo}
        canUndo={unifiedUndoManager.canUndo}
        canRedo={unifiedUndoManager.canRedo}
        anyDirty={anyDirty}
        saveStatus={saveStatus}
        needsFix={needsFix}
        menu={{
          isDeleted: currentNote?.state === NoteState.DELETED,
          collapsedBands: Object.fromEntries((['future', 'hidden', 'completed'] as const).map(band => [band, displaySettingsStore.resolve(controller.state.parentId, [controller.state.parentId], band, showCompleted) === 'collapsed'])),
          onToggleBand: band => { void toggleBand(band) },
          onCopyReference: handleCopyReference,
          onDelete: () => setShowDeleteConfirm(true),
          onRestore: () => void handleRestoreNote(),
        }}
      />
      <CommandBar
        controller={activeController}
        onCopyReferenceLine={handleCopyReferenceLine}
        onMarkCancelled={() => activeController.cancelTasks(activeController.state.focusedLineId)}
      />

      {/* The flat edit is never persisted (the guard blocks every save path), so
          leaving the note preserves its last-saved nested structure. */}
      <FlattenGuardDialog onCloseWithoutSave={() => navigate(-1)} />

      <ConfirmDialog
        open={showDeleteConfirm}
        title={DELETE_NOTE_CONFIRM_TITLE}
        message={DELETE_NOTE_CONFIRM_MESSAGE}
        confirmLabel={DELETE_NOTE}
        danger
        onConfirm={() => { setShowDeleteConfirm(false); void handleDeleteNote() }}
        onCancel={() => setShowDeleteConfirm(false)}
      />

      {saveError && (
        <div className={styles.saveErrorBanner}>
          <span>{SAVE_ERROR_BANNER}: {saveError}</span>
          <button className={styles.saveErrorDismiss} onClick={clearSaveError}>{SAVE_ERROR_DISMISS}</button>
        </div>
      )}

      {syncError && (
        <div className={styles.saveErrorBanner}>
          <span>{SYNC_ERROR_BANNER}: {syncError}</span>
          <button className={styles.saveErrorDismiss} onClick={() => noteStore.clearError()}>{SAVE_ERROR_DISMISS}</button>
        </div>
      )}

      <UndoActionsContext.Provider value={undoActionsValue}>
      <ActiveEditorContext.Provider value={activeEditorCtxValue}>
      <DisplayContext.Provider value={controller.state.parentId}>
      <DirectiveEditingContext.Provider value={directiveEditingCtx}>
      <div className={styles.editorArea}>
        <div
          ref={editorRef}
          className={`${styles.editor} ${currentNote?.state === NoteState.DELETED ? styles.deletedEditor : ''}`}
        >
        <div ref={dropCursorRef} className={styles.dropCursor} style={{ display: 'none' }} />
        {editorState.occurrenceError && <div role="alert">{editorState.occurrenceError}</div>}
        {addLineButton(0)}
      {displayItems.map((item, i) => <Fragment key={item.type === "visible" ? editorState.lines[item.realIndex]!.effectiveId : "ph-" + i}>
          {item.type === 'placeholder' ? (
            <CompletedPlaceholderRow
              future={item.future} scheduled={item.scheduled ?? false}
              onToggle={() => expandBand(item.startIndex, item.endIndex)}
              key={`ph-${i}`}
              count={item.count}
              indentLevel={item.indentLevel}
              branchIdText={Array.from({ length: item.count }, (_, j) => editorState.lines[item.startIndex + j]?.branchIds ?? []).flat().join(', ')}
              isSelected={editorState.hasSelection && (() => {
                const [selFirst, selLast] = editorState.getSelectedLineRange()
                return item.startIndex <= selLast && item.endIndex >= selFirst
              })()}
              onGutterDragStart={() => {
                gutterAnchorRef.current = [item.startIndex, item.endIndex]
                selectLineRange(item.startIndex, item.endIndex)
              }}
              onGutterDragUpdate={() => {
                const [anchorStart, anchorEnd] = gutterAnchorRef.current
                if (anchorStart < 0) return
                selectLineRange(Math.min(anchorStart, item.startIndex), Math.max(anchorEnd, item.endIndex))
              }}
            />
          ) : (() => {
            const { viewEntries, isPureViewHost } = viewStates.get(item.realIndex)!
            const isEditingThisLine = isPureViewHost
              && directiveEditingKey != null
              && viewEntries.some((v) => v.segmentKey === directiveEditingKey)
            // Pure-view-host lines hide their own row to give the slot to
            // the embedded view content — except when the user has the
            // directive open for inline editing (clicked the gear): then
            // we re-render the row so `DirectiveLineContent` can mount
            // its `DirectiveEditRow`. The row pushes the view content
            // down, exactly mirroring how non-host directive lines
            // behave when their chip is clicked.
            const hideRow = isPureViewHost && !isEditingThisLine
            const parentBranchIdText = editorState.lines[item.realIndex]?.branchIds.join(', ') ?? ''
            // Key by a STABLE per-line identity (effectiveId), not the array
            // position, so a move makes React MOVE the row's DOM/state rather than
            // reuse it by position and flash the previous occupant's indent. Keying
            // by tempId would remount every moved line (move rebuilds LineState).
            const rowKey = editorState.lines[item.realIndex]?.effectiveId ?? `line-${item.realIndex}`
            return (
              <DisplayAncestorsContext.Provider key={rowKey} value={[editorState.lines[item.realIndex]!.effectiveId, ...bandAncestors(editorState.lines, item.realIndex, editorState.parentId, [], bandById)]}>
                {!hideRow && (
                  <EditorLineRow
                    faded={fadedIndices.has(item.realIndex)}
                    rowClassName={styles.editorRow}
                    lineIndexAttr="data-line-index"
                    lineProps={{
                      lineIndex: item.realIndex,
                      controller,
                      editorState,
                      directiveResults,
                      onDirectiveEdit: handleDirectiveEdit,
                      onDirectiveRefresh: refreshDirective,
                      onButtonClick: handleButtonClick,
                      onLinkClick: navigateToNote,
                      onDragStart: handleDragStart,
                      onGutterDragStart: handleGutterDragStart,
                      onGutterDragUpdate: handleGutterDragUpdate,
                      onMoveStart: handleMoveStart,
                      showFocusHighlight: !activeSession,
                    }}
                  />
                )}
                {viewEntries.map(({ viewVal, segmentKey }, idx) => (
                  <ViewDirectiveRenderer
                    key={`view-${rowKey}-${segmentKey}`}
                    viewVal={viewVal}
                    /* The parent's noteId floats to the left of the first
                     * embedded note section, but only when the directive
                     * line itself isn't rendered (pure-view-host case
                     * AND not currently being edited). */
                    parentBranchIdText={hideRow && idx === 0 ? parentBranchIdText : undefined}
                    onEditDirective={() => setDirectiveEditingKey(segmentKey)}
                  />
                ))}
              </DisplayAncestorsContext.Provider>
            )
          })()}
          <OccurrenceViews controller={controller}
            endIndex={item.type === 'visible' ? item.realIndex : item.endIndex} combinedSummary={item.type === 'placeholder' && !item.scheduled ? item.indentLevel : null} />
          {/* The gap below this item's last line and its occurrence rows — same spot as Android's slot (EditorLineList). */}
          {addLineButton((item.type === 'visible' ? item.realIndex : item.endIndex) + 1)}
          </Fragment>,
        )}
      </div>
      </div>
      </DirectiveEditingContext.Provider>
      </DisplayContext.Provider>
      </ActiveEditorContext.Provider>
      </UndoActionsContext.Provider>

    </div>
  )
}
