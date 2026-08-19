import { useCallback, useState, type MouseEvent, type RefObject } from 'react'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import type { LineState } from '@/editor/LineState'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { segmentLine } from '@/dsl/directives/DirectiveSegmenter'
import { getSourceCharOffsetInLine, getWordBoundsAt } from '@/editor/TextMeasure'

interface UseEditorLineMouseOptions {
  controller: EditorController
  editorState: EditorState
  lineIndex: number
  line: LineState
  content: string
  prefix: string
  directiveResults: Map<string, DirectiveResult> | undefined
  inputRef: RefObject<HTMLTextAreaElement | null>
  overlayRef: RefObject<HTMLDivElement | null>
  directiveContentRef: RefObject<HTMLDivElement | null>
  onDragStart?: (anchorGlobalOffset: number) => void
  onMoveStart?: () => void
}

interface EditorLineMouseHandlers {
  handleMouseDown: (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => void
  handleContextMenu: (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => void
  /** Track whether the pointer is over the active selection, so the caller can show
   *  the grab (drag-move) cursor only there — not across the whole line. */
  handleMouseMove: (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => void
  handleMouseLeave: () => void
  isOverSelection: boolean
}

/**
 * Mouse handlers for an editor line. Resolves the source-space char index from
 * a click using whichever element is rendered (textarea overlay for plain
 * lines, directive content for chip lines), then routes to:
 *   - shift-click → extend selection
 *   - double-click → select word
 *   - triple+ click → select line
 *   - click inside existing selection → drag-move
 *   - plain click → place cursor + start drag-select
 */
export function useEditorLineMouse({
  controller,
  editorState,
  lineIndex,
  line,
  content,
  prefix,
  directiveResults,
  inputRef,
  overlayRef,
  directiveContentRef,
  onDragStart,
  onMoveStart,
}: UseEditorLineMouseOptions): EditorLineMouseHandlers {
  const getSourceCharIndex = useCallback(
    (e: MouseEvent): number => {
      const resolveSegments = () =>
        segmentLine(content, line.effectiveId, directiveResults ?? new Map(), line.branchIds[0])
      return getSourceCharOffsetInLine(
        overlayRef.current, directiveContentRef.current, inputRef.current,
        resolveSegments, content.length, e.clientX, e.clientY,
      )
    },
    [content, line, directiveResults, inputRef, overlayRef, directiveContentRef],
  )

  // Whether [globalOffset] is over the CURRENT selection, capped to THIS line's text.
  // The cap + strict end mean the empty area past the text — including a selected
  // trailing newline, whose selEnd runs into the NEXT line — does NOT count. This is
  // the single source of truth for BOTH the grab cursor and the drag-move hit region:
  // they must be identical, or the cursor lies about where a click starts a move.
  const isOffsetOverSelection = useCallback(
    (globalOffset: number): boolean => {
      if (!editorState.hasSelection) return false
      const lineTextStart = editorState.getLineStartOffset(lineIndex) + prefix.length
      const [selStart, selEnd] = editorState.getEffectiveSelectionRange()
      const cappedEnd = Math.min(selEnd, lineTextStart + content.length)
      return globalOffset >= selStart && globalOffset < cappedEnd
    },
    [editorState, lineIndex, prefix.length, content],
  )

  const handleContextMenu = useCallback(
    (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => {
      const charIdx = getSourceCharIndex(e)
      const globalOffset = editorState.getLineStartOffset(lineIndex) + prefix.length + charIdx
      if (!editorState.hasSelection) {
        controller.setCursorFromGlobalOffset(globalOffset)
      }
    },
    [getSourceCharIndex, controller, editorState, lineIndex, prefix.length],
  )

  const handleMouseDown = useCallback(
    (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => {
      e.preventDefault()

      const charIdx = getSourceCharIndex(e)
      const globalOffset = editorState.getLineStartOffset(lineIndex) + prefix.length + charIdx

      // Drag-move starts only where the grab cursor shows (same predicate).
      if (!e.shiftKey && e.detail === 1 && isOffsetOverSelection(globalOffset)) {
        onMoveStart?.()
        return
      }

      if (e.shiftKey) {
        editorState.extendSelectionTo(globalOffset)
      } else if (e.detail === 2) {
        const wordBounds = getWordBoundsAt(content, charIdx)
        const lineStart = editorState.getLineStartOffset(lineIndex) + prefix.length
        controller.setSelection(lineStart + wordBounds[0], lineStart + wordBounds[1])
      } else if (e.detail >= 3) {
        const lineStart = editorState.getLineStartOffset(lineIndex)
        const lineEnd = lineStart + line.text.length
        controller.setSelection(lineStart, lineEnd)
      } else {
        controller.setCursorFromGlobalOffset(globalOffset)
        onDragStart?.(globalOffset)
      }
    },
    [getSourceCharIndex, controller, editorState, lineIndex, prefix.length, content, line, onDragStart, onMoveStart, isOffsetOverSelection],
  )

  const [isOverSelection, setIsOverSelection] = useState(false)

  const handleMouseMove = useCallback(
    (e: MouseEvent<HTMLTextAreaElement | HTMLDivElement>) => {
      const globalOffset = editorState.getLineStartOffset(lineIndex) + prefix.length + getSourceCharIndex(e)
      // setState bails the re-render when the boolean is unchanged, so this stays
      // cheap even firing per mouse-move.
      setIsOverSelection(isOffsetOverSelection(globalOffset))
    },
    [getSourceCharIndex, editorState, lineIndex, prefix.length, isOffsetOverSelection],
  )

  const handleMouseLeave = useCallback(() => setIsOverSelection(false), [])

  return { handleMouseDown, handleContextMenu, handleMouseMove, handleMouseLeave, isOverSelection }
}
