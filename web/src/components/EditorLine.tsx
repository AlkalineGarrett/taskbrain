import { BandCaret } from './BandCaret'
import { useRef, useEffect, useState, useCallback, type MouseEvent, type PointerEvent as ReactPointerEvent } from 'react'
import { createPortal } from 'react-dom'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { hasCheckbox, hasAnyPrefix, getPrefix, CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_IMPLIED, CHECKBOX_CANCELLED, BULLET } from '@/editor/LinePrefixes'
import { isCancelledLine } from '@/data/checkbox'
import { GLYPH_LABELS } from '@/strings'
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
import { useDirectiveSegments } from '@/hooks/useDirectiveSegments'
import { useCaretRect } from '@/hooks/useCaretRect'
import { useTextareaAutoResize } from '@/hooks/useTextareaAutoResize'
import { useEditorLineKeyboard } from '@/hooks/useEditorLineKeyboard'
import { useEditorLineMouse } from '@/hooks/useEditorLineMouse'
import styles from './EditorLine.module.css'

export interface EditorLineProps {
  lineIndex: number
  controller: EditorController
  editorState: EditorState
  directiveResults?: Map<string, DirectiveResult>
  // The directive-interaction callbacks are REQUIRED KEYS (value may be `undefined`) —
  // NOT optional props — on purpose: the main editor (`NoteEditorScreen`) and the embedded
  // editor (`ViewDirectiveRenderer`) each build their own `lineProps`, and an optional
  // callback silently omitted at one surface is a main/embedded parity hole (this is how
  // Android's embedded note-link `onLinkClick` gap shipped). Requiring the key forces each
  // surface to wire a handler or write an explicit `undefined` a reviewer can question, and
  // a newly-added callback breaks both `lineProps` literals until addressed. Consumers still
  // gate on the value being defined (e.g. DirectiveChip's `&& onLinkClick`).
  onDirectiveEdit: ((key: string, newSourceText: string) => void) | undefined
  onDirectiveRefresh: ((key: string, sourceText: string) => void) | undefined
  onButtonClick: ((sourceText: string) => Promise<void> | void) | undefined
  onLinkClick: ((noteId: string) => void) | undefined
  onDragStart?: (anchorGlobalOffset: number) => void
  onGutterDragStart?: (lineIndex: number, clientY?: number) => void
  onGutterDragUpdate?: (lineIndex: number, clientY?: number) => void
  onMoveStart?: (clientX: number, clientY: number) => void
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
  // depth comes from the structural `parentBranchId` chain, not tabs.
  const indentLevel = structuralIndentLevels(editorState.lines)[lineIndex] ?? 0
  const displayPrefix = (editorState.taskMarkers.get(line.effectiveId) ?? '') + prefix

  const lineSelection = editorState.getLineSelection(lineIndex)
  const contentSelection = lineSelection
    ? [
        Math.max(0, lineSelection[0] - prefix.length),
        Math.min(content.length, lineSelection[1] - prefix.length),
      ] as [number, number]
    : null
  const hasContentSelection = contentSelection != null && contentSelection[0] < contentSelection[1]

  const segments = useDirectiveSegments(content, line.effectiveId, line.branchIds[0], directiveResults)
  const selectionRects = useSelectionRects({
    contentSelection,
    segments,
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

  const { handleMouseDown, handleMouseDownCapture, handleContextMenu, handleMouseMove, handleMouseLeave, isOverSelection } = useEditorLineMouse({
    controller, editorState, lineIndex, line, content, directiveResults,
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

  // Glyph menu opened by right-click or long-press on a checkbox or bullet.
  const [glyphMenuPos, setGlyphMenuPos] = useState<{ x: number; y: number } | null>(null)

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
    // [cbx] debug: which line's gutter was actually clicked.
    console.log(
      `[cbx] gutter click → lineIndex=${lineIndex} id=${line.effectiveId.slice(0, 8)} ` +
        `parent=${line.parentBranchId?.slice(0, 8) ?? 'null'} text=${JSON.stringify(line.text)}`,
    )
    if (hasCheckbox(line.text)) {
      controller.toggleCheckboxOnLine(line.effectiveId)
    } else {
      controller.focusLine(line.effectiveId)
    }
  }, [controller, line.text, line.effectiveId, line.parentBranchId, lineIndex])

  const handleGutterContextMenu = useCallback((e: MouseEvent<HTMLDivElement>) => {
    if (!hasAnyPrefix(line.text)) return
    e.preventDefault()
    setGlyphMenuPos({ x: e.clientX, y: e.clientY })
  }, [line.text])

  const handleGutterPointerDown = useCallback((e: ReactPointerEvent<HTMLDivElement>) => {
    if (!hasAnyPrefix(line.text)) return
    longPressFired.current = false
    const { clientX, clientY } = e
    longPressTimer.current = window.setTimeout(() => {
      longPressFired.current = true
      setGlyphMenuPos({ x: clientX, y: clientY })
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

  const hasDir = !!(directiveResults && hasDirectives(content))
  // Chips render whenever the line has directives — focused OR not — matching
  // Android's collapsed-while-editing display, so tapping into a directive line no
  // longer expands it to raw source and shifts the text out from under the tap.
  // URL-only lines still swap to the plain textarea on focus (a linkified URL is the
  // same width as its text, so there's no jump to avoid).
  const showChips = hasDir || (hasUrls(content) && !isFocused)
  // A focused directive line edits "behind" the chips: a transparent,
  // pointer-events:none textarea (below) captures keyboard/IME + holds the native
  // selection, while a custom caret marks the cursor in chip-display space (the
  // native caret would sit at the raw-source position, mismatching the chip layout).
  const chipEditing = hasDir && isFocused
  // Draw the custom caret at the focus position even during a selection — a directive
  // line's native textarea caret is hidden (caret-color: transparent), so without this
  // a drag/selection endpoint on a directive line would show NO caret at all (a plain
  // line still shows its native caret at the endpoint). Only the focus line is
  // chipEditing (isFocused is true only there), so no stray carets on other lines.
  const caretOffset = chipEditing ? line.contentCursorPosition : null
  const caretRect = useCaretRect({
    caretOffset, segments, directiveContentRef,
    measureKey: editorState.stateVersion,
  })

  const branchIdText = line.branchIds.join(', ')

  const cancelled = isCancelledLine(line.text)

  return (
    <div className={`${styles.line} ${isFocused ? styles.focused : ''}${cancelled ? ` ${styles.cancelled}` : ''}`}>
      <div className={styles.noteIdCell}>
        <span>{branchIdText || '\u00A0'}</span>
        <span className={styles.lineNumber}>{lineIndex + 1}</span>
      </div>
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
      {showChips ? (
        <div ref={directiveContentRef} className={`${styles.directiveContent}${grabbable ? ` ${styles.grabbable}` : ''}`} data-directive-content onMouseDownCapture={handleMouseDownCapture} onMouseDown={handleMouseDown} onMouseMove={hasContentSelection ? handleMouseMove : undefined} onMouseLeave={hasContentSelection ? handleMouseLeave : undefined} onContextMenu={handleContentContextMenu}>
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
          {chipEditing && (
            <>
              {/* Transparent input BEHIND the chips: keyboard/IME + native selection
                  only (pointer-events:none — clicks land on the chips/text above). */}
              <textarea
                ref={inputRef}
                className={styles.inputBehindChips}
                value={content}
                rows={1}
                onChange={handleChange}
                onKeyDown={handleKeyDown}
                onContextMenu={handleContentContextMenu}
                onPaste={handlePaste}
                onFocus={handleFocus}
                onCompositionStart={handleCompositionStart}
                onCompositionEnd={handleCompositionEnd}
                spellCheck={false}
                autoComplete="off"
              />
              {caretRect && (
                <div
                  className={styles.customCaret}
                  style={{ left: caretRect.x, top: caretRect.y, height: caretRect.height }}
                  aria-hidden
                />
              )}
            </>
          )}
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
            onMouseDownCapture={handleMouseDownCapture}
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
      {editorState.bandHeaders.get(lineIndex) && <BandCaret band={editorState.bandHeaders.get(lineIndex)!.band} expanded
        onToggle={() => editorState.setBandCollapsed(lineIndex, true, editorState.bandHeaders.get(lineIndex)!.band)} />}
      {glyphMenuPos && createPortal(
        // Portal to the body: rendered in-place it would sit inside the row's
        // reduced-opacity, stacking-context-creating wrapper (completed/cancelled/
        // implied lines dim), so the menu inherited that transparency and the next
        // row painted over its lower half. At the body it renders opaque and on top.
        <>
          <div
            className={styles.glyphMenuBackdrop}
            onClick={() => setGlyphMenuPos(null)}
            onContextMenu={(e) => { e.preventDefault(); setGlyphMenuPos(null) }}
          />
          <div className={styles.glyphMenu} role="menu" aria-label="Line glyph"
            onKeyDown={(e) => {
              if (e.key === 'Escape' || e.key === 'Tab') {
                setGlyphMenuPos(null)
                if (e.key === 'Escape') inputRef.current?.focus({ preventScroll: true })
              }
              if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) {
                e.preventDefault()
                const items = Array.from(e.currentTarget.querySelectorAll('button'))
                const current = items.indexOf(document.activeElement as HTMLButtonElement)
                const next = e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1
                  : (current + (e.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length
                items[next]?.focus()
              }
            }}
            style={{ left: Math.max(8, Math.min(glyphMenuPos.x, window.innerWidth - 232)), top: Math.max(8, Math.min(glyphMenuPos.y, window.innerHeight - 260)) }}>
            {[CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_IMPLIED, CHECKBOX_CANCELLED, BULLET, ''].map((glyph, index) => (
              <button key={glyph} className={styles.glyphMenuItem} role="menuitemradio"
                aria-checked={(getPrefix(line.text) ?? '') === glyph}
                autoFocus={(getPrefix(line.text) ?? '') === glyph}
                onClick={() => { setGlyphMenuPos(null); controller.setLineGlyph(line.effectiveId, glyph) }}>
                <span aria-hidden="true">{glyph.trim() || '—'}</span>
                <span>{GLYPH_LABELS[index]}</span>
                <span aria-hidden="true">{(getPrefix(line.text) ?? '') === glyph ? '✓' : ''}</span>
              </button>
            ))}
          </div>
        </>,
        document.body,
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
