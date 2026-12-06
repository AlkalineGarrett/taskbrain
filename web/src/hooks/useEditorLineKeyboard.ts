import { useCallback, useRef, type ChangeEvent, type ClipboardEvent, type CompositionEvent, type KeyboardEvent, type RefObject } from 'react'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import type { LineState } from '@/editor/LineState'
import { isOnFirstVisualRow, isOnLastVisualRow } from '@/editor/TextMeasure'
import { findDirectives } from '@/dsl/directives/DirectiveFinder'
import { hasDirectives } from '@/dsl/directives/DirectiveSegmenter'
import { useUndoActions } from '@/editor/UndoActionsContext'

/**
 * Horizontal arrow step that treats a directive's collapsed source as ATOMIC: you can
 * land at its start or end, never inside (which would put the caret at the chip while
 * many key presses appear to do nothing). Returns the next caret offset in `dir`,
 * clamped to [0, content.length]. A no-op skip for lines with no directives.
 */
function atomicCaretStep(content: string, from: number, dir: -1 | 1): number {
  let target = from + dir
  for (const d of findDirectives(content)) {
    if (target > d.startOffset && target < d.endOffset) {
      target = dir < 0 ? d.startOffset : d.endOffset
      break
    }
  }
  return Math.max(0, Math.min(content.length, target))
}

interface UseEditorLineKeyboardOptions {
  controller: EditorController
  editorState: EditorState
  lineIndex: number
  line: LineState
  content: string
  inputRef: RefObject<HTMLTextAreaElement | null>
  overlayRef: RefObject<HTMLDivElement | null>
}

interface EditorLineKeyboardHandlers {
  handleKeyDown: (e: KeyboardEvent<HTMLTextAreaElement>) => void
  handleChange: (e: ChangeEvent<HTMLTextAreaElement>) => void
  handleCompositionStart: () => void
  handleCompositionEnd: (e: CompositionEvent<HTMLTextAreaElement>) => void
  handlePaste: (e: ClipboardEvent<HTMLTextAreaElement>) => void
}

/**
 * Returns true if a key event that falls through to the default case in
 * handleKeyDown should trigger a cursor sync. Navigation keys (Home, End,
 * etc.) need syncing; typing characters do not — they are handled by
 * handleChange, and syncing would overwrite the new content with stale
 * closure data.
 */
export function shouldSyncCursorForKey(key: string): boolean {
  return key.length !== 1
}

export function useEditorLineKeyboard({
  controller,
  editorState,
  lineIndex,
  line,
  content,
  inputRef,
  overlayRef,
}: UseEditorLineKeyboardOptions): EditorLineKeyboardHandlers {
  const composingRef = useRef(false)
  // Handlers capture the line id as a VALUE and resolve the line when they fire; a LineState held
  // across a reorder can come to mean another line (B2).
  const lineId = line.effectiveId
  const { handleUndo, handleRedo } = useUndoActions()
  const handleChange = useCallback(
    (e: ChangeEvent<HTMLTextAreaElement>) => {
      // If there's a cross-line selection, ignore native onChange — typing is handled in handleKeyDown.
      if (editorState.hasSelection) {
        e.target.value = content
        return
      }
      // During IME composition, don't commit intermediate text to editor state.
      if (composingRef.current) return
      const newContent = e.target.value
      const newCursor = e.target.selectionStart ?? newContent.length
      controller.updateLineContent(lineId, newContent, newCursor)
    },
    [controller, editorState, lineId, content, composingRef],
  )

  const handleCompositionStart = useCallback(() => {
    composingRef.current = true
  }, [composingRef])

  const handleCompositionEnd = useCallback(
    (e: CompositionEvent<HTMLTextAreaElement>) => {
      composingRef.current = false
      const newContent = e.currentTarget.value
      const newCursor = e.currentTarget.selectionStart ?? newContent.length
      controller.updateLineContent(lineId, newContent, newCursor)
    },
    [controller, lineId, composingRef],
  )

  /** Let the textarea handle intra-line arrow navigation, then sync the cursor position back. */
  const syncCursorAfterNativeNav = useCallback(() => {
    setTimeout(() => {
      const ta = inputRef.current
      if (!ta) return
      const newCursor = ta.selectionStart ?? 0
      // Cursor only, on the line as it is now: writing the render-time `content` back could
      // overwrite newer text, and the captured object may have moved.
      const current = editorState.lines.find((l) => l.effectiveId === lineId)
      if (!current) return
      current.updateFull(current.text, current.prefix.length + newCursor)
      editorState.requestFocusUpdate()
    }, 0)
  }, [lineId, editorState, inputRef])

  const handleKeyDown = useCallback(
    (e: KeyboardEvent<HTMLTextAreaElement>) => {
      const input = e.currentTarget
      const cursor = input.selectionStart ?? 0
      const hasSel = editorState.hasSelection

      // Single primitive for horizontal movement on a DIRECTIVE line — used identically
      // for the caret (extend=false) and selection (extend=true), so the endpoint lands
      // in the same place either way and a directive is always crossed whole. Driven
      // solely by editorState's focus (never the native textarea's selectionStart, which
      // steps char-by-char through collapsed source), so caret, selection, and rendering
      // can't drift. Plain lines keep native, grapheme-correct nav (see the arrow cases).
      const moveHorizontalOnDirectiveLine = (dir: -1 | 1, extend: boolean): void => {
        const contentStart = editorState.getContentStartOffset(lineIndex)
        // When extending a selection, pivot off its MOVING end (same as the plain-line
        // shift path) — a mouse drag can leave the per-line caret desynced from it.
        const fromGlobal = extend && editorState.hasSelection
          ? editorState.selectionMovingEnd()
          : editorState.getCursorGlobalOffset()
        const focusContent = fromGlobal - contentStart
        // At a content edge → cross to the neighbor line (or stay put at the ends).
        if (dir < 0 && focusContent <= 0) {
          const target = controller.findVisibleNeighbor(lineIndex - 1, -1)
          if (target === null) return
          const prev = editorState.lines[target]!
          if (extend) editorState.extendSelectionTo(editorState.getLineStartOffset(target) + prev.text.length)
          else controller.setCursor(prev.effectiveId, prev.text.length)
          return
        }
        if (dir > 0 && focusContent >= content.length) {
          const target = controller.findVisibleNeighbor(lineIndex + 1, 1)
          if (target === null) return
          const next = editorState.lines[target]!
          if (extend) editorState.extendSelectionTo(editorState.getContentStartOffset(target))
          else controller.setCursor(next.effectiveId, next.prefix.length)
          return
        }
        // Within the line: one atomic step, skipping any directive whole.
        const nextContent = atomicCaretStep(content, focusContent, dir)
        if (extend) editorState.extendSelectionTo(contentStart + nextContent)
        else { line.updateContent(content, nextContent); editorState.requestFocusUpdate() }
      }

      if (e.metaKey || e.ctrlKey) {
        if (e.key === 'z') {
          e.preventDefault()
          if (e.shiftKey) handleRedo()
          else handleUndo()
          return
        }
        if (e.key === 'y') {
          e.preventDefault()
          handleRedo()
          return
        }
        if (e.key === 'a') {
          e.preventDefault()
          editorState.selectAll()
          return
        }
        if (e.key === 'c' && hasSel) {
          e.preventDefault()
          controller.copySelection()
          return
        }
        if (e.key === 'x' && hasSel) {
          e.preventDefault()
          controller.cutSelection()
          return
        }
        if (e.key === 'v') {
          // Don't rely on the native paste event — clipboard-manager
          // extensions and macOS keyboard shortcuts can suppress it. Read
          // the clipboard explicitly via the async API, same as the paste
          // button. The onPaste handler still covers right-click → Paste.
          e.preventDefault()
          void controller.pasteFromClipboard().catch((err) => {
            window.alert(`Paste failed: ${err instanceof Error ? err.message : String(err)}`)
          })
          return
        }
        if (e.key === 's') {
          // Handled by the global window keydown listener (save).
          // Must not fall through to syncCursorAfterNativeNav, which would
          // queue a stale-content write via setTimeout(0) that fires after
          // sortCompletedToBottom has already updated line text.
          return
        }
        // Unhandled Cmd/Ctrl combo (e.g. Cmd+Left/Right) — let browser handle, sync cursor.
        syncCursorAfterNativeNav()
        return
      }

      if (hasSel && e.key.length === 1) {
        e.preventDefault()
        controller.paste(e.key, null)
        return
      }

      if (hasSel && (e.key === 'Backspace' || e.key === 'Delete')) {
        e.preventDefault()
        controller.deleteSelectionWithUndo()
        return
      }

      if (hasSel && e.key === 'Enter') {
        e.preventDefault()
        controller.deleteSelectionWithUndo()
        controller.splitLine(editorState.focusedLineId)
        return
      }

      if (e.shiftKey) {
        // Extend from the selection's MOVING end (the edge opposite the anchor), not
        // the per-line caret: a mouse drag can leave `cursorPosition` at the
        // selection's START (the native textarea reports its start), so extending
        // from the caret would shrink the selection to one char instead of growing it.
        const movingEnd = editorState.selectionMovingEnd()
        const [movLine, movCol] = editorState.getLineAndLocalOffset(movingEnd)
        switch (e.key) {
          case 'ArrowLeft': {
            e.preventDefault()
            if (hasDirectives(content)) moveHorizontalOnDirectiveLine(-1, true)
            else editorState.extendSelectionTo(Math.max(0, movingEnd - 1))
            return
          }
          case 'ArrowRight': {
            e.preventDefault()
            if (hasDirectives(content)) moveHorizontalOnDirectiveLine(1, true)
            else editorState.extendSelectionTo(Math.min(editorState.text.length, movingEnd + 1))
            return
          }
          case 'ArrowUp': {
            const target = controller.findVisibleNeighbor(movLine - 1, -1)
            if (target !== null) {
              e.preventDefault()
              const prevLine = editorState.lines[target]!
              const prevLineStart = editorState.getLineStartOffset(target)
              editorState.extendSelectionTo(prevLineStart + Math.min(movCol, prevLine.text.length))
            }
            return
          }
          case 'ArrowDown': {
            const target = controller.findVisibleNeighbor(movLine + 1, 1)
            if (target !== null) {
              e.preventDefault()
              const nextLine = editorState.lines[target]!
              const nextLineStart = editorState.getLineStartOffset(target)
              editorState.extendSelectionTo(nextLineStart + Math.min(movCol, nextLine.text.length))
            }
            return
          }
        }
      }

      if (hasSel && (e.key === 'ArrowLeft' || e.key === 'ArrowRight' ||
                     e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
        e.preventDefault()
        // Collapse to the correct EDGE — Left/Up → selection start, Right/Down → end
        // (standard editor behavior) — regardless of where the possibly drag-desynced
        // caret currently sits.
        const [selStart, selEnd] = editorState.getEffectiveSelectionRange()
        const collapseTo = e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? selStart : selEnd
        controller.setCursorFromGlobalOffset(collapseTo)
        return
      }

      switch (e.key) {
        case 'Enter':
          e.preventDefault()
          controller.splitLine(line.effectiveId)
          break

        case 'Backspace':
          if (cursor === 0 && input.selectionEnd === 0) {
            e.preventDefault()
            controller.deleteBackward(line.effectiveId)
          }
          break

        case 'Delete':
          if (cursor === content.length) {
            e.preventDefault()
            controller.deleteForward(line.effectiveId)
          }
          break

        case 'Tab':
          e.preventDefault()
          if (e.shiftKey) controller.unindent()
          else controller.indent()
          break

        case 'ArrowLeft': {
          if (hasDirectives(content)) {
            // Fully editorState-driven on directive lines (within-line atomic step +
            // line-boundary cross), identical to the shift path above.
            e.preventDefault()
            moveHorizontalOnDirectiveLine(-1, false)
          } else {
            const target = controller.findVisibleNeighbor(lineIndex - 1, -1)
            if (cursor === 0 && target !== null) {
              e.preventDefault()
              controller.setCursor(editorState.lines[target]!.effectiveId, editorState.lines[target]!.text.length)
            } else {
              syncCursorAfterNativeNav()
            }
          }
          break
        }

        case 'ArrowRight': {
          if (hasDirectives(content)) {
            e.preventDefault()
            moveHorizontalOnDirectiveLine(1, false)
          } else {
            const target = controller.findVisibleNeighbor(lineIndex + 1, 1)
            if (cursor === content.length && target !== null) {
              e.preventDefault()
              const nextLine = editorState.lines[target]!
              controller.setCursor(editorState.lines[target]!.effectiveId, nextLine.prefix.length)
            } else {
              syncCursorAfterNativeNav()
            }
          }
          break
        }

        case 'ArrowUp': {
          const overlay = overlayRef.current
          if (overlay && !isOnFirstVisualRow(overlay, cursor)) {
            syncCursorAfterNativeNav()
          } else {
            e.preventDefault()
            const target = controller.findVisibleNeighbor(lineIndex - 1, -1)
            if (target !== null) {
              controller.setCursor(editorState.lines[target]!.effectiveId, editorState.lines[target]!.text.length)
            }
          }
          break
        }

        case 'ArrowDown': {
          const overlay = overlayRef.current
          if (overlay && !isOnLastVisualRow(overlay, cursor, content.length)) {
            syncCursorAfterNativeNav()
          } else {
            e.preventDefault()
            const target = controller.findVisibleNeighbor(lineIndex + 1, 1)
            if (target !== null) {
              controller.setCursor(editorState.lines[target]!.effectiveId, 0)
            }
          }
          break
        }

        default:
          if (shouldSyncCursorForKey(e.key)) {
            syncCursorAfterNativeNav()
          }
          break
      }
    },
    [controller, editorState, lineIndex, content, line, syncCursorAfterNativeNav, overlayRef, handleUndo, handleRedo],
  )

  const handlePaste = useCallback(
    (e: ClipboardEvent<HTMLTextAreaElement>) => {
      e.preventDefault()
      const plainText = e.clipboardData.getData('text/plain')
      const html = e.clipboardData.getData('text/html') || null
      controller.paste(plainText, html)
    },
    [controller],
  )

  return { handleKeyDown, handleChange, handleCompositionStart, handleCompositionEnd, handlePaste }
}
