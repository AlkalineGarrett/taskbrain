import { CHECKED_GLYPH, UNCHECKED_GLYPH, taskGlyph } from '@/data/checkbox'
import { removePrefix } from '@/editor/LinePrefixes'
import { BandCaret } from './BandCaret'
import lineStyles from './EditorLine.module.css'
import { OccurrenceViews } from './OccurrenceViews'
import { DirectiveLineContent } from './DirectiveLineContent'
import { useTaskAttentionDisplay } from '@/hooks/useTaskAttentionDisplay'
import { Fragment, useState, useCallback, useRef, useEffect, useMemo, useSyncExternalStore } from 'react'
import type { Note } from '@/data/Note'
import type { NoteMutation } from '@/dsl/runtime/NoteMutation'
import type { ViewVal } from '@/dsl/runtime/DslValue'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { findDirectives, directiveKey, directiveHash, onceAwareKey } from '@/dsl/directives/DirectiveFinder'
import { segmentLine } from '@/dsl/directives/DirectiveSegmenter'
import { executeDirectiveWithMutations, executeReadOnlyLineDirectives } from '@/dsl/directives/DirectiveExecutor'
import { noteStore } from '@/data/NoteStore'
import { NoteRepository } from '@/data/NoteRepository'
import { getDbAsync, auth } from '@/firebase/config'
import { InlineEditSession } from '@/editor/InlineEditSession'
import { useActiveEditor } from '@/editor/ActiveEditorContext'
import { useEditorInteractions } from '@/editor/useEditorInteractions'
import { useDirectiveMutations } from '@/hooks/useDirectiveMutations'
import { useNavigateToNote } from '@/hooks/useNavigateToNote'
import { computeCompletedDisplay, toTabIndentedTexts } from '@/editor/CompletedLineUtils'
import { EditorLineRow } from './EditorLineRow'
import { CompletedPlaceholderRow } from './CompletedPlaceholderRow'
import { MdIcon } from './MdIcon'
import { IC_EDIT, IC_OPEN_IN_NEW } from './MaterialIconPaths'
import { SAVE_ERROR_BANNER, SAVE_ERROR_DISMISS } from '@/strings'
import styles from './ViewDirectiveRenderer.module.css'

// Stable empty array for useDirectiveMutations' live-mutation channel: embedded
// sessions have no render-time directive-mutation stream (button clicks apply
// their own mutations through the returned applier), so this stays constant to
// avoid re-firing the applier effect every render.
const NO_LIVE_MUTATIONS: NoteMutation[] = []

interface ViewDirectiveRendererProps {
  viewVal: ViewVal
  /**
   * Click handler for the gear icon overlaid at the top-right of the embedded view. Omit to suppress the gear.
   */
  onEditDirective?: () => void
  /** Floated to the left of the first embedded note section as a small
   *  marker. Used when the parent directive line is hidden (pure
   *  view-host) so its noteId still has a visible home. Omit when the
   *  directive line is rendered normally. */
  parentBranchIdText?: string
}

/**
 * Renders the embedded notes from a `{view find(...)}` directive as flat
 * siblings of the parent's directive line — direct grid items of the
 * editor's column grid (via `ViewNoteSection`'s subgrid). The container
 * `<div display: contents>` exists only to group sessions for ensureSessions
 * and the per-note directive-results memo; it adds nothing to layout.
 */
interface OccurrenceProjection {
  /** The note the occurrence's line lives in: its directives evaluate against it, like the live line's. */
  hostNoteId: string
  onCollapse?: () => void
  indentLevel?: number
  branchId: string
  text: string
  checked: boolean
  onCheckedChange: (checked: boolean) => void
}

/** Authored branch views and implicit occurrence views share the embedded rendering entry point. */
export function ViewDirectiveRenderer(props: ViewDirectiveRendererProps | { occurrence: OccurrenceProjection }) {
  if ('occurrence' in props) return <OccurrenceRow source={props.occurrence} />
  return <AuthoredViewDirectiveRenderer {...props} />
}

/** A completed recurring occurrence, rendered like a live line (directives evaluated, read-only). */
function OccurrenceRow({ source }: { source: OccurrenceProjection }) {
  const content = removePrefix(source.text)
  // Subscribed, not read once: a host note that is momentarily absent (store not loaded yet) must
  // not pin its absence into the memoized results.
  const host = useSyncExternalStore(noteStore.subscribe, () => noteStore.getNote(source.hostNoteId) ?? null)
  // Evaluated once per content/host, not on every render (it may scan the note set).
  const results = useMemo(
    () => executeReadOnlyLineDirectives(content, noteStore.getSnapshot(), host, source.branchId),
    [content, host, source.branchId],
  )
  return <div className={lineStyles.line} data-occurrence-branch-id={source.branchId}>
      <div className={lineStyles.noteIdCell} aria-hidden="true">{'\u00A0'}</div>
      <div className={`${lineStyles.selectionGutter} ${lineStyles.ghostGutter}`} aria-hidden="true" style={{ cursor: 'default' }} />
      <div className={styles.occurrenceContent} style={{ '--line-opacity': 0.55, paddingLeft: `calc(${0.25 + (source.indentLevel ?? 0) * 0.6}rem + var(--embedded-content-inset, 0px))` } as import('react').CSSProperties}>
        <button className={`${lineStyles.gutter} ${styles.occurrenceGlyph}`} type="button" role="checkbox" aria-checked={source.checked}
          onClick={() => source.onCheckedChange(!source.checked)}><span className={lineStyles.prefix}>{source.checked ? (taskGlyph(source.text) ?? CHECKED_GLYPH) : UNCHECKED_GLYPH}↺{' '}</span></button>
        <div className={lineStyles.inputWrapper}><DirectiveLineContent readOnly content={content}
          lineId={'history:' + source.branchId} lineBranchId={source.branchId} results={results} /></div>
      </div>
      {source.onCollapse && <BandCaret band="completed" expanded onToggle={source.onCollapse} />}
    </div>
}

function AuthoredViewDirectiveRenderer({ viewVal, onEditDirective, parentBranchIdText }: ViewDirectiveRendererProps) {
  const { notes } = viewVal
  const { sessionManager } = useActiveEditor()
  const navigateToNote = useNavigateToNote()

  // Eagerly create sessions for all notes in this view directive. The
  // setter triggers a re-render once sessions are populated; the value
  // is unused. We fire it unconditionally rather than gating on
  // "created" because in StrictMode the first mount's effect creates
  // the sessions but its cleanup sets cancelled=true, and the second
  // mount's effect sees `created=false` (sessions already exist) — the
  // original gate left setReadyTick never firing, so the first render's
  // placeholders stuck.
  const [, setReadyTick] = useState(0)
  useEffect(() => {
    let cancelled = false
    // Coalesce the re-renders driven by incremental session publishing: many
    // sessions resolve in the same microtask, so bump once per animation frame
    // instead of once per session (which would be O(n^2) renders of the
    // growing section list).
    let rafId: number | null = null
    const scheduleTick = () => {
      if (cancelled || rafId != null) return
      rafId = requestAnimationFrame(() => {
        rafId = null
        if (!cancelled) setReadyTick((t) => t + 1)
      })
    }
    void sessionManager
      // getDbAsync (not getDb): this session-init effect can run on wake from
      // idle before the visibility observer's async start() settles; the
      // synchronous getDb would throw "not started" and fail every embedded
      // view session. See useEditor's load path for the same fix.
      // scheduleTick renders each session as it resolves, so one slow note
      // (orphan-fallback) doesn't gate the other dozens from appearing.
      .ensureSessions(notes, async (id) => new NoteRepository(await getDbAsync(), auth).loadNoteAwait(id), scheduleTick)
      .then(() => {
        if (!cancelled) setReadyTick((t) => t + 1)
      })
      .catch((err) => {
        if (!cancelled) console.error('ensureSessions failed:', err)
      })
    return () => {
      cancelled = true
      if (rafId != null) cancelAnimationFrame(rafId)
    }
  }, [notes, sessionManager])

  // Per-viewed-note directive results.
  const viewedNoteDirectiveResults = useMemo(() => {
    const allNotes = noteStore.getSnapshot()
    const resultsByNoteId = new Map<string, Map<string, DirectiveResult>>()
    for (const note of notes) {
      const lines = note.text.split('\n')
      const results = new Map<string, DirectiveResult>()
      for (const line of lines) {
        for (const directive of findDirectives(line)) {
          const hash = directiveHash(directive.sourceText)
          if (results.has(hash)) continue
          const { result } = executeDirectiveWithMutations(
            directive.sourceText, allNotes, note,
          )
          results.set(hash, result)
        }
      }
      if (results.size > 0) {
        resultsByNoteId.set(note.id, results)
      }
    }
    return resultsByNoteId
  }, [notes])

  if (notes.length === 0) return null

  // `display: contents` so each ViewNoteSection becomes a direct child
  // of the editor grid (where this whole tree is rendered as a sibling
  // of the directive line in NoteEditorScreen). The first note
  // section gets the `onEditDirective` callback so its gear button
  // renders at the top-right of the (combined) embedded view area.
  return (
    <div style={{ display: 'contents' }}>
      {notes.map((note, idx) => {
        // Synthesized (hopper) notes get an editable session over the FULL
        // backing note, filtered to the visible lines — so they
        // render through the normal ViewNoteSection like any embedded note.
        const session = sessionManager.getSession(note.id)
        if (!session) return null
        return (
          <ViewNoteSection
            key={note.id}
            note={note}
            session={session}
            directiveResults={viewedNoteDirectiveResults.get(note.id)}
            onEditDirective={idx === 0 ? onEditDirective : undefined}
            onOpenNote={() => navigateToNote(note.id)}
            parentBranchIdText={idx === 0 ? parentBranchIdText : undefined}
          />
        )
      })}
    </div>
  )
}

interface ViewNoteSectionProps {
  note: Note
  session: InlineEditSession
  directiveResults?: Map<string, DirectiveResult>
  /** When provided, this section renders the gear icon (set on only
   *  one section per ViewDirectiveRenderer — typically the first). */
  onEditDirective?: () => void
  /** Opens the embedded note in the main editor, with the editor
   *  scrolled to this note's first line. One per section. */
  onOpenNote: () => void
  /** When provided, this section renders the parent directive line's
   *  noteId as a small marker floated to the left of the section.
   *  Used when the directive line itself isn't rendered. */
  parentBranchIdText?: string
}

const PENDING_VIEW_SAVE_ERROR_KEY = 'pendingViewSaveError'

function ViewNoteSection({
  note,
  session: preCreatedSession,
  directiveResults: viewDirectiveResults,
  onEditDirective,
  onOpenNote,
  parentBranchIdText,
}: ViewNoteSectionProps) {
  const { activateSession, deactivateSession, activeSession, notifyActiveChange, sessionManager, unifiedUndoManager, isSaveInFlight, runViewButton } = useActiveEditor()
  const [saveError, setSaveError] = useState<string | null>(null)
  const [, setRenderVersion] = useState(0)
  const containerRef = useRef<HTMLDivElement>(null)
  const sessionRef = useRef<InlineEditSession | null>(preCreatedSession)
  sessionRef.current = preCreatedSession
  const isActiveHere = activeSession?.noteId === note.id
  const isActiveHereRef = useRef(isActiveHere)
  isActiveHereRef.current = isActiveHere

  const navigateToNote = useNavigateToNote()

  useEffect(() => {
    preCreatedSession.editorState.onTextChange = () => {
      preCreatedSession.updateHiddenIndices()
      setRenderVersion(v => v + 1)
      // Bump the parent's active-session version too, so `NoteEditorScreen`
      // re-renders and `useSaveCoordinator` re-evaluates `anyDirty` —
      // otherwise typing into an embedded line doesn't flip the Save
      // button until focus moves elsewhere.
      notifyActiveChange()
    }
    preCreatedSession.editorState.onSelectionChange = () => {
      setRenderVersion(v => v + 1)
      notifyActiveChange()
    }
  }, [preCreatedSession, notifyActiveChange])

  useEffect(() => {
    preCreatedSession.updateHiddenIndices()
    setRenderVersion(v => v + 1)
  }, [preCreatedSession])

  useEffect(() => {
    // note.text is the directive's reconstructed multi-line view of the note (sourced from `notes.value`, which reflects optimistic updateNoteText writes). Pass it as the comparison anchor so post-save markSaved → directive-re-eval doesn't trigger a spurious reload — both sides of the equality are the same full-content shape.
    if (note.synthesized) {
      // Hopper : re-derive the visibility filter from the fresh
      // synthesized note's visible line ids, reloading the full backing note.
      // This is the "check it → next rises" loop.
      sessionManager.syncHopperFilter(
        note.id,
        new Set((note.lines ?? []).map((l) => l.branchId)),
        isSaveInFlight,
      )
    } else {
      sessionManager.syncExternalChanges(note.id, note.text, isSaveInFlight)
    }
    setRenderVersion(v => v + 1)
  }, [note.text, note.id, note.synthesized, note.lines, sessionManager, isSaveInFlight])

  useEffect(() => {
    try {
      const raw = sessionStorage.getItem(PENDING_VIEW_SAVE_ERROR_KEY)
      if (raw) {
        sessionStorage.removeItem(PENDING_VIEW_SAVE_ERROR_KEY)
        const { noteId } = JSON.parse(raw) as { noteId: string; message: string }
        if (noteId === note.id) {
          setSaveError(SAVE_ERROR_BANNER)
        }
      }
    } catch { /* sessionStorage may be unavailable */ }
  }, [note.id])

  // --- Shared editor interactions (gutter selection, drag, move) ---
  const dropCursorRef = useRef<HTMLDivElement>(null)
  const getState = useCallback(() => sessionRef.current?.editorState ?? null, [])
  const getController = useCallback(() => sessionRef.current?.controller ?? null, [])
  // Segments per line so the drag/gutter hit-test can map a click on chip content back
  // to a SOURCE offset (a chip is narrow but its source is wide). Without this the drag
  // resolves against raw display offsets and the selection lands inside the directive.
  const getSegments = useCallback((lineIndex: number) => {
    const l = sessionRef.current?.editorState.lines[lineIndex]
    return l ? segmentLine(l.content, l.effectiveId, sessionRef.current?.directiveResults ?? new Map(), l.branchIds[0]) : null
  }, [])

  const {
    handleDragStart, handleMoveStart,
    handleGutterDragStart, handleGutterDragUpdate,
    selectLineRange, gutterAnchorRef,
  } = useEditorInteractions(
    containerRef, dropCursorRef, getState, getController, 'data-view-line-index',
    getSegments, unifiedUndoManager,
  )

  const handleActivate = useCallback(() => {
    activateSession(preCreatedSession)
  }, [preCreatedSession, activateSession])

  const handleContainerBlur = useCallback((e: React.FocusEvent) => {
    if (!e.relatedTarget) return
    if (containerRef.current?.contains(e.relatedTarget as Node)) return
    if (preCreatedSession.isDirty) {
      const existing = noteStore.getNote(preCreatedSession.noteId)
      if (existing) {
        noteStore.updateNoteSilently(preCreatedSession.noteId, {
          ...existing,
          // Tab-BEARING (note-types.md Anti-pattern 5): getText() is tab-free, but
          // Note.text carries depth as leading tabs — write the tab-bearing form so
          // the destination note isn't stored un-indented.
          text: preCreatedSession.editorState.toTabBearingText(),
        })
      }
    }
    deactivateSession(preCreatedSession)
  }, [deactivateSession, preCreatedSession])

  const displayLines = preCreatedSession.editorState.lines
  const displayController = preCreatedSession.controller
  const displayState = preCreatedSession.editorState

  // Seed the session's directive-results store from the parent's per-note
  // computation (render-time, like `displayController.hiddenIndices` below). Reading
  // it back means edit/refresh overrides (which mutate the store) show immediately;
  // a fresh parent computation re-seeds the baseline. See InlineEditSession.
  preCreatedSession.seedDirectiveResults(viewDirectiveResults)
  const effectiveDirectiveResults = preCreatedSession.directiveResults

  // Session-bound mutation applier + button handler so a {button} tapped inside
  // this embedded note runs against it and its content mutation lands in THIS
  // editor — parity with the main editor's applyDirectiveMutations/handleButtonClick.
  const applyEmbeddedMutations = useDirectiveMutations(note.id, displayState, displayController, NO_LIVE_MUTATIONS)
  const handleEmbeddedButtonClick = useCallback(
    (sourceText: string): Promise<void> =>
      runViewButton ? runViewButton(note, sourceText, applyEmbeddedMutations) : Promise.resolve(),
    [runViewButton, note, applyEmbeddedMutations],
  )

  // Directive edit/refresh scoped to THIS embedded note (main-editor parity —
  // handleDirectiveEdit / refreshDirective). Results live on the session store
  // (seeded below from the parent computation); edit/refresh re-execute against
  // this note and override the single entry, then bump the render version. The
  // `{view}` re-execution channel (main's invalidateAndRecompute) doesn't reach an
  // embedded note's own directives, which is why this recomputes directly.
  const handleEmbeddedDirectiveEdit = useCallback((occurrenceKey: string, newSourceText: string) => {
    const lines = displayState.lines
    for (const line of lines) {
      const directive = findDirectives(line.content).find((d) => directiveKey(line.effectiveId, d.startOffset) === occurrenceKey)
      if (!directive) continue
      const lineBranchId = line.branchIds[0]
      displayController.confirmDirectiveEdit(line.effectiveId, directive.startOffset, directive.endOffset, newSourceText)
      const { result } = executeDirectiveWithMutations(newSourceText, noteStore.getSnapshot(), note)
      preCreatedSession.renameDirectiveResult(
        onceAwareKey(directive.sourceText, lineBranchId),
        onceAwareKey(newSourceText, lineBranchId),
        result,
      )
      setRenderVersion((v) => v + 1)
      notifyActiveChange()
      return
    }
  }, [displayState, displayController, preCreatedSession, note, notifyActiveChange])

  const handleEmbeddedDirectiveRefresh = useCallback((key: string, sourceText: string) => {
    const { result } = executeDirectiveWithMutations(sourceText, noteStore.getSnapshot(), note)
    preCreatedSession.updateDirectiveResult(key, result)
    setRenderVersion((v) => v + 1)
  }, [preCreatedSession, note])
  const isHopper = preCreatedSession.hopperVisibleIds != null
  const lineTexts = toTabIndentedTexts(displayLines)
  // Single-sourced with the main editor (useCompletedLineDisplay): a just-checked
  // line stays visible at reduced opacity until save, instead of collapsing into the
  // "n completed" placeholder immediately.
  preCreatedSession.updateHiddenIndices()
  const completed = computeCompletedDisplay(
    displayController.hiddenIndices,
    displayController.recentlyCheckedIndices,
    lineTexts,
    isHopper,
  )
  const { effectiveHidden, fadedIndices, displayItems, expandBand } = useTaskAttentionDisplay(completed, displayLines, lineTexts, isHopper, displayController)
  // Keep the logic hidden set aligned with what's actually shown (a recently-checked
  // visible line must participate in moves), matching useCompletedLineDisplay.
  displayController.hiddenIndices = effectiveHidden

  // The container is a subgrid that spans the editor's column tracks,
  // so its rows place into [note-id]/[gutter]/[content]/[right-margin]
  // exactly like main-editor rows, while still being a real DOM box —
  // the dropTargetRegistry uses its bounding rect to decide which
  // editor a cross-editor drop lands in.
  return (
    <div
      ref={containerRef}
      className={styles.noteSection}
      onMouseDownCapture={handleActivate}
      onFocus={handleActivate}
      onBlur={handleContainerBlur}
    >
      <div ref={dropCursorRef} className={styles.dropCursor} style={{ display: 'none' }} />
      {parentBranchIdText !== undefined && (
        <div className={styles.parentNoteIdMarker}>{parentBranchIdText || ' '}</div>
      )}
      {onEditDirective && (
        <button
          type="button"
          className={styles.editButton}
          onClick={(e) => { e.stopPropagation(); onEditDirective() }}
          title="Edit directive"
          aria-label="Edit directive"
        >
          <MdIcon path={IC_EDIT} size={16} />
        </button>
      )}
      <button
        type="button"
        className={`${styles.openNoteButton} ${onEditDirective ? styles.openNoteButtonWithGear : ''}`}
        onClick={(e) => { e.stopPropagation(); onOpenNote() }}
        title="Open note"
        aria-label="Open note"
      >
        <MdIcon path={IC_OPEN_IN_NEW} size={16} />
      </button>
      {saveError && (
        <div className={styles.inlineSaveError}>
          <span>{SAVE_ERROR_BANNER}</span>
          <button className={styles.inlineSaveErrorDismiss} onClick={() => setSaveError(null)}>{SAVE_ERROR_DISMISS}</button>
        </div>
      )}
      {displayController.state.occurrenceError && <div role="alert">{displayController.state.occurrenceError}</div>}
      {displayItems.map((item, i) => <Fragment key={item.type === "visible" ? displayLines[item.realIndex]!.effectiveId : "ph-" + i}>
        {item.type === 'placeholder' ? (
          <CompletedPlaceholderRow
            key={`ph-${i}`}
            count={item.count}
            indentLevel={item.indentLevel}
            isHopper={isHopper}
            future={item.future} scheduled={item.scheduled ?? false}
              onToggle={isHopper && !item.scheduled ? undefined : () => expandBand(item.startIndex, item.endIndex)}
            branchIdText={Array.from({ length: item.count }, (_, j) => displayLines[item.startIndex + j]?.branchIds ?? []).flat().join(', ')}
            isSelected={displayState.hasSelection && (() => {
              const [selFirst, selLast] = displayState.getSelectedLineRange()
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
        ) : (
          <EditorLineRow
            key={item.realIndex}
            faded={fadedIndices.has(item.realIndex)}
            rowClassName={styles.editorRow}
            lineIndexAttr="data-view-line-index"
            extraAttrs={{ 'data-view-note-id': note.id }}
            lineProps={{
              lineIndex: item.realIndex,
              controller: displayController,
              editorState: displayState,
              directiveResults: effectiveDirectiveResults,
              onButtonClick: handleEmbeddedButtonClick,
              onDirectiveEdit: handleEmbeddedDirectiveEdit,
              onDirectiveRefresh: handleEmbeddedDirectiveRefresh,
              onLinkClick: navigateToNote,
              onDragStart: handleDragStart,
              onGutterDragStart: handleGutterDragStart,
              onGutterDragUpdate: handleGutterDragUpdate,
              onMoveStart: handleMoveStart,
              allowAutoFocus: isActiveHere,
            }}
          />
        )}
        <OccurrenceViews controller={displayController}
          endIndex={item.type === 'visible' ? item.realIndex : item.endIndex}
          combinedSummary={item.type === 'placeholder' && !item.scheduled ? item.indentLevel : null} />
        </Fragment>,
      )}
    </div>
  )
}
