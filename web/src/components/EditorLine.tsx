import { useRef, useEffect, useState, useCallback, type MouseEvent, type PointerEvent as ReactPointerEvent } from 'react'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { hasCheckbox } from '@/editor/LinePrefixes'
import { isCancelledLine } from '@/data/checkbox'
import { MENU_CANCEL_TASK, MENU_UNCANCEL_TASK } from '@/strings'
import { structuralIndentLevels } from '@/editor/deriveParentBranchIds'
import { hasDirectives } from '@/dsl/directives/DirectiveSegmenter'
import { hasUrls } from '@/editor/LinkDetection'
import { DirectiveLineContent } from './DirectiveLineContent'
import { SelectionContextMenu } from './SelectionContextMenu'

// Stable empty map so a URL-only line (no directive results) can still use the
// segmented renderer without allocating a new Map every render.
const EMPTY_DIRECTIVE_RESULTS: Map<string, DirectiveResult> = new Map()
import { computeFocusHighlight } from '@/editor/FocusHighlight'
import { useSelectionRects } from '@/hooks/useSelectionRects'
import { useTextareaAutoResize } from '@/hooks/useTextareaAutoResize'
import { useEditorLineKeyboard } from '@/hooks/useEditorLineKeyboard'
import { useEditorLineMouse } from '@/hooks/useEditorLineMouse'
import styles from './EditorLine.module.css'

export interface EditorLineProps {
  lineIndex: number
  controller: EditorController
  editorState: EditorState
  directiveResults?: Map<string, DirectiveResult>
  onDirectiveEdit?: (key: string, newSourceText: string) => void
  onDirectiveRefresh?: (key: string, sourceText: string) => void
  onButtonClick?: (sourceText: string) => Promise<void> | void
  onLinkClick?: (noteId: string) => void
  onDragStart?: (anchorGlobalOffset: number) => void
  onGutterDragStart?: (lineIndex: number, clientY?: number) => void
  onGutterDragUpdate?: (lineIndex: number, clientY?: number) => void
  onMoveStart?: () => void
  /** When false, the focus effect won't call focus() on the textarea. Used by embedded
   *  editors (views) to prevent stealing focus when the view session isn't active. */
  allowAutoFocus?: boolean
  /** When false, the focused-line highlight is hidden even if the line is focused in state.
   *  Defaults to `allowAutoFocus !== false`. Main editor passes this separately so it can
   *  suppress the highlight when a view is active without blocking focus transitions. */
  showFocusHighlight?: boolean
}

export function EditorLine({
  lineIndex,
  controller,
  editorState,
  directiveResults,
  onDirectiveEdit,
  onDirectiveRefresh,
  onButtonClick,
  onLinkClick,
  onDragStart,
  onGutterDragStart,
  onGutterDragUpdate,
  onMoveStart,
  allowAutoFocus,
  showFocusHighlight: showFocusHighlightProp,
}: EditorLineProps) {
  const inputRef = useRef<HTMLTextAreaElement>(null)
  const overlayRef = useRef<HTMLDivElement>(null)
  const directiveContentRef = useRef<HTMLDivElement>(null)
  const line = editorState.lines[lineIndex]
  if (!line) return null

  const isFocusedInState = lineIndex === editorState.focusedLineIndex
  const { highlight: isFocused, autoFocus: autoFocusAllowed } = computeFocusHighlight(
    isFocusedInState, allowAutoFocus, showFocusHighlightProp,
  )
  const prefix = line.prefix
  const content = line.content
  // Phase 6: depth comes from the structural `parentBranchId` chain, not tabs.
  const indentLevel = structuralIndentLevels(editorState.lines)[lineIndex] ?? 0
  const displayPrefix = prefix

  const lineSelection = editorState.getLineSelection(lineIndex)
  const contentSelection = lineSelection
    ? [
        Math.max(0, lineSelection[0] - prefix.length),
        Math.min(content.length, lineSelection[1] - prefix.length),
      ] as [number, number]
    : null
  const hasContentSelection = contentSelection != null && contentSelection[0] < contentSelection[1]

  const selectionRects = useSelectionRects({
    contentSelection,
    content,
    line,
    directiveResults,
    overlayRef,
    directiveContentRef,
  })

  useTextareaAutoResize(inputRef, content)

  // Focus management — sets native textarea selection for focused line.
  // Uses isFocusedInState so the effect fires even when the visual highlight is
  // suppressed (e.g., clicking a main editor line while a view is active —
  // the highlight won't show until deactivation, but focus must transfer immediately).
  // allowAutoFocus===false (view editors when inactive) prevents stealing focus.
  useEffect(() => {
    if (!isFocusedInState || !inputRef.current) return
    if (!autoFocusAllowed) return
    if (document.activeElement !== inputRef.current) {
      inputRef.current.focus({ preventScroll: true })
    }
    if (hasContentSelection) {
      inputRef.current.setSelectionRange(contentSelection[0], contentSelection[1])
    } else {
      const cursor = line.contentCursorPosition
      inputRef.current.setSelectionRange(cursor, cursor)
    }
  }, [isFocusedInState, editorState.stateVersion, autoFocusAllowed])

  // Scroll the focused line into view on explicit request (e.g. after a
  // move-line operation pushed the line off-screen). Kept separate from the
  // focus effect so click/typing don't fight browser scroll.
  useEffect(() => {
    if (!isFocusedInState || !inputRef.current) return
    inputRef.current.scrollIntoView({ block: 'nearest' })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [editorState.scrollIntoViewVersion])

  const { handleKeyDown, handleChange, handleCompositionStart, handleCompositionEnd, handlePaste } =
    useEditorLineKeyboard({
      controller, editorState, lineIndex, line, content, inputRef, overlayRef,
    })

  const { handleMouseDown, handleContextMenu, handleMouseMove, handleMouseLeave, isOverSelection } = useEditorLineMouse({
    controller, editorState, lineIndex, line, content, prefix, directiveResults,
    inputRef, overlayRef, directiveContentRef, onDragStart, onMoveStart,
  })
  // Grab (drag-move) cursor only while hovering the selection itself, not the whole line.
  const grabbable = hasContentSelection && isOverSelection

  const handleFocus = useCallback(() => {
    if (lineIndex !== editorState.focusedLineIndex) {
      if (!editorState.hasSelection) {
        controller.focusLine(line.effectiveId)
      }
    }
  }, [controller, editorState, lineIndex, line.effectiveId])

  // Cancel/uncancel menu opened by right-click or long-press on the checkbox.
  const [cancelMenuPos, setCancelMenuPos] = useState<{ x: number; y: number } | null>(null)

  // Right-click on a selection opens the selection context menu (copy / cut /
  // select children / …); with no selection, fall back to placing the cursor.
  const [selectionMenuPos, setSelectionMenuPos] = useState<{ x: number; y: number } | null>(null)
  const handleContentContextMenu = useCallback(
    (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => {
      if (editorState.hasSelection) {
        e.preventDefault()
        setSelectionMenuPos({ x: e.clientX, y: e.clientY })
      } else {
        handleContextMenu(e)
      }
    },
    [editorState, handleContextMenu],
  )
  const longPressTimer = useRef<number | null>(null)
  const longPressFired = useRef(false)

  const clearLongPress = useCallback(() => {
    if (longPressTimer.current != null) {
      clearTimeout(longPressTimer.current)
      longPressTimer.current = null
    }
  }, [])

  const handleGutterClick = useCallback(() => {
    // A long-press already opened the menu — swallow the trailing click so it
    // doesn't also toggle the checkbox.
    if (longPressFired.current) {
      longPressFired.current = false
      return
    }
    if (hasCheckbox(line.text)) {
      controller.toggleCheckboxOnLine(line.effectiveId)
    } else {
      controller.focusLine(line.effectiveId)
    }
  }, [controller, line.text, line.effectiveId])

  const handleGutterContextMenu = useCallback((e: MouseEvent<HTMLDivElement>) => {
    if (!hasCheckbox(line.text)) return
    e.preventDefault()
    setCancelMenuPos({ x: e.clientX, y: e.clientY })
  }, [line.text])

  const handleGutterPointerDown = useCallback((e: ReactPointerEvent<HTMLDivElement>) => {
    if (!hasCheckbox(line.text)) return
    longPressFired.current = false
    const { clientX, clientY } = e
    longPressTimer.current = window.setTimeout(() => {
      longPressFired.current = true
      setCancelMenuPos({ x: clientX, y: clientY })
    }, 500)
  }, [line.text])

  const isLineSelected = lineSelection != null

  const handleGutterMouseDown = useCallback(
    (e: MouseEvent<HTMLDivElement>) => {
      e.preventDefault()
      onGutterDragStart?.(lineIndex, e.clientY)
    },
    [lineIndex, onGutterDragStart],
  )

  const handleGutterMouseEnter = useCallback(
    (e: MouseEvent<HTMLDivElement>) => {
      if (e.buttons === 1) {
        onGutterDragUpdate?.(lineIndex, e.clientY)
      }
    },
    [lineIndex, onGutterDragUpdate],
  )

  const lineHasDirectives = directiveResults && hasDirectives(content)
  // Rich (segmented) rendering also covers URL-only lines so http(s) links become
  // clickable. Links/chips render only while the line is unfocused; editing swaps
  // back to the plain textarea (decision: open only when not editing).
  const showRichContent = !isFocused && (lineHasDirectives || hasUrls(content))

  const branchIdText = line.branchIds.join(', ')

  const cancelled = isCancelledLine(line.text)

  return (
    <div className={`${styles.line} ${isFocused ? styles.focused : ''}${cancelled ? ` ${styles.cancelled}` : ''}`}>
      <div className={styles.noteIdCell}>{branchIdText || '\u00A0'}</div>
      <div
        className={`${styles.selectionGutter}${isLineSelected ? ` ${styles.selected}` : ''}`}
        onMouseDown={handleGutterMouseDown}
        onMouseEnter={handleGutterMouseEnter}
      />
      <div style={{ gridColumn: 'content', paddingLeft: `calc(${0.25 + indentLevel * 0.6}rem + var(--embedded-content-inset, 0px))`, display: 'flex', flex: 1, minWidth: 0 }}>
      {displayPrefix ? (
        <div
          className={styles.gutter}
          onClick={handleGutterClick}
          onContextMenu={handleGutterContextMenu}
          onPointerDown={handleGutterPointerDown}
          onPointerUp={clearLongPress}
          onPointerLeave={clearLongPress}
        >
          <span className={styles.prefix}>{displayPrefix}</span>
        </div>
      ) : null}
      {showRichContent ? (
        <div ref={directiveContentRef} className={`${styles.directiveContent}${grabbable ? ` ${styles.grabbable}` : ''}`} data-directive-content onMouseDown={handleMouseDown} onMouseMove={hasContentSelection ? handleMouseMove : undefined} onMouseLeave={hasContentSelection ? handleMouseLeave : undefined} onContextMenu={handleContentContextMenu}>
          {selectionRects.length > 0 && (
            <div className={styles.highlightLayer} aria-hidden>
              {selectionRects.map((r, i) => (
                <div
                  key={i}
                  className={styles.selectionHighlight}
                  style={{ left: r.x, top: r.y, width: r.width, height: r.height }}
                />
              ))}
            </div>
          )}
          <DirectiveLineContent
            content={content}
            lineId={line.effectiveId}
            lineBranchId={line.branchIds[0]}
            results={directiveResults ?? EMPTY_DIRECTIVE_RESULTS}
            onDirectiveEdit={onDirectiveEdit}
            onDirectiveRefresh={onDirectiveRefresh}
            onButtonClick={onButtonClick}
            onLinkClick={onLinkClick}
          />
        </div>
      ) : (
        <div className={styles.inputWrapper}>
          <textarea
            ref={inputRef}
            className={`${styles.input}${grabbable ? ` ${styles.grabbable}` : ''}`}
            value={content}
            rows={1}
            onChange={handleChange}
            onKeyDown={handleKeyDown}
            onMouseDown={handleMouseDown}
            onMouseMove={hasContentSelection ? handleMouseMove : undefined}
            onMouseLeave={hasContentSelection ? handleMouseLeave : undefined}
            onContextMenu={handleContentContextMenu}
            onPaste={handlePaste}
            onFocus={handleFocus}
            onCompositionStart={handleCompositionStart}
            onCompositionEnd={handleCompositionEnd}
            spellCheck={false}
            autoComplete="off"
          />
          {selectionRects.length > 0 && (
            <div className={styles.highlightLayer} aria-hidden>
              {selectionRects.map((r, i) => (
                <div
                  key={i}
                  className={styles.selectionHighlight}
                  style={{ left: r.x, top: r.y, width: r.width, height: r.height }}
                />
              ))}
            </div>
          )}
          <div ref={overlayRef} className={styles.textOverlay} data-text-overlay aria-hidden>
            {content}
          </div>
        </div>
      )}
      </div>
      {cancelMenuPos && (
        <>
          <div
            className={styles.cancelMenuBackdrop}
            onClick={() => setCancelMenuPos(null)}
            onContextMenu={(e) => { e.preventDefault(); setCancelMenuPos(null) }}
          />
          <div className={styles.cancelMenu} style={{ left: cancelMenuPos.x, top: cancelMenuPos.y }}>
            {cancelled ? (
              <button
                className={styles.cancelMenuItem}
                onClick={() => { setCancelMenuPos(null); controller.uncancelLine(line.effectiveId) }}
              >
                {MENU_UNCANCEL_TASK}
              </button>
            ) : (
              <button
                className={styles.cancelMenuItem}
                onClick={() => { setCancelMenuPos(null); controller.cancelTasks(line.effectiveId) }}
              >
                {MENU_CANCEL_TASK}
              </button>
            )}
          </div>
        </>
      )}
      {selectionMenuPos && (
        <SelectionContextMenu
          pos={selectionMenuPos}
          onClose={() => setSelectionMenuPos(null)}
          controller={controller}
          state={editorState}
        />
      )}
    </div>
  )
}
