import { useCallback, useEffect, useRef } from 'react'
import type { DirectiveSegment } from '@/dsl/directives/DirectiveSegmenter'
import type { EditorState } from './EditorState'
import type { EditorController } from './EditorController'
import type { UnifiedUndoManager } from './UnifiedUndoManager'
import { hitTestLineFromPoint, positionDropCursorAtHit } from './TextMeasure'
import { dropTargetRegistry } from './DropTargetRegistry'

// A mousedown on the selection arms a drag-move, but the pointer must travel past
// this many pixels before it counts as a real drag. Below it, the gesture is a
// plain CLICK and mouseup collapses the selection to a caret at the click point
// (standard editor behavior) instead of moving the selection onto itself.
const MOVE_DRAG_THRESHOLD_PX = 4

/**
 * Shared editor interaction handlers for both the main editor and view editors.
 * Provides drag selection, move drag, and gutter selection — all parameterized
 * by a container ref, a way to get the current EditorState/EditorController,
 * and an optional line-element data attribute.
 *
 * `getSegments`, when provided, lets the hit-tester map clicks on chip lines
 * back to source-space offsets — pass it for editors that render directive
 * chips so drag-selection lands on the right characters.
 */
export function useEditorInteractions(
  containerRef: React.RefObject<HTMLElement | null>,
  dropCursorRef: React.RefObject<HTMLElement | null>,
  getState: () => EditorState | null,
  getController: () => EditorController | null,
  lineAttr = 'data-line-index',
  getSegments: ((lineIndex: number) => DirectiveSegment[] | null) | null = null,
  unifiedUndoManager: UnifiedUndoManager | null = null,
) {
  const isDraggingRef = useRef(false)
  const isMoveDraggingRef = useRef(false)
  // Where the move-drag mousedown landed, and whether the pointer has since moved
  // past MOVE_DRAG_THRESHOLD_PX. Together they distinguish a drag from a click.
  const moveStartPointRef = useRef<[number, number]>([0, 0])
  const moveDidDragRef = useRef(false)
  const gutterAnchorRef = useRef<[number, number]>([-1, -1])

  // Register this editor as a cross-editor drop target so a move-drag started
  // anywhere can drop into it. Accessors close over the refs so a re-render
  // that swaps the container/cursor DOM nodes is picked up at hit-test time.
  useEffect(() => {
    return dropTargetRegistry.register({
      getContainer: () => containerRef.current,
      getDropCursor: () => dropCursorRef.current,
      getState,
      getController,
      lineAttr,
      getSegments,
    })
  }, [containerRef, dropCursorRef, getState, getController, lineAttr, getSegments])

  // --- Hit testing ---

  const getGlobalOffset = useCallback((clientX: number, clientY: number): number | null => {
    const el = containerRef.current
    const state = getState()
    if (!el || !state) return null
    return hitTestLineFromPoint(
      el, state.lines, (i) => state.getLineStartOffset(i),
      clientX, clientY, lineAttr, getSegments,
    )?.globalOffset ?? null
  }, [containerRef, getState, lineAttr, getSegments])

  // --- Gutter selection ---

  const selectLineRange = useCallback((fromLine: number, toLine: number) => {
    const state = getState()
    const ctrl = getController()
    if (!state || !ctrl) return
    const first = Math.max(0, Math.min(fromLine, toLine))
    const last = Math.min(state.lines.length - 1, Math.max(fromLine, toLine))
    const start = state.getLineStartOffset(first)
    const lastLine = state.lines[last]
    let end = state.getLineStartOffset(last) + (lastLine?.text.length ?? 0)
    if ((lastLine?.text.length ?? 0) === 0 && last < state.lines.length - 1) {
      end += 1
    }
    ctrl.setSelection(start, end)
  }, [getState, getController])

  const handleGutterDragStart = useCallback((lineIndex: number) => {
    gutterAnchorRef.current = [lineIndex, lineIndex]
    selectLineRange(lineIndex, lineIndex)
  }, [selectLineRange])

  const handleGutterDragUpdate = useCallback((lineIndex: number) => {
    const [anchorStart, anchorEnd] = gutterAnchorRef.current
    if (anchorStart < 0) return
    selectLineRange(Math.min(anchorStart, lineIndex), Math.max(anchorEnd, lineIndex))
  }, [selectLineRange])

  const handleDragStart = useCallback((anchorGlobalOffset: number) => {
    const state = getState()
    if (!state) return
    isDraggingRef.current = true
    // Force the text cursor for the whole drag (see index.css) — otherwise the cursor
    // flickers to a chip's pointer / the selection's grab-hand under the moving mouse.
    document.body.classList.add('text-selecting')
    state.selectionAnchor = anchorGlobalOffset
  }, [getState])

  const handleMoveStart = useCallback((clientX: number, clientY: number) => {
    isMoveDraggingRef.current = true
    moveStartPointRef.current = [clientX, clientY]
    moveDidDragRef.current = false
  }, [])

  // Single mousemove + mouseup listener for drag selection, move drag, and gutter reset.
  // Move-drag hit-tests across the cross-editor registry so a drag started here
  // can drop into another embedded editor; selection-drag stays scoped to this editor.
  useEffect(() => {
    const handleMouseMove = (e: globalThis.MouseEvent) => {
      if (isDraggingRef.current) {
        const state = getState()
        if (!state) return
        const offset = getGlobalOffset(e.clientX, e.clientY)
        if (offset != null) state.extendSelectionTo(offset)
      } else if (isMoveDraggingRef.current) {
        // Hold off showing the drop cursor until the pointer has actually dragged
        // past the threshold — otherwise a click that jitters a pixel would flash a
        // drop cursor before mouseup collapses to a caret.
        if (!moveDidDragRef.current) {
          const [sx, sy] = moveStartPointRef.current
          if (Math.hypot(e.clientX - sx, e.clientY - sy) <= MOVE_DRAG_THRESHOLD_PX) return
          moveDidDragRef.current = true
        }
        const result = dropTargetRegistry.findTargetAtPoint(e.clientX, e.clientY)
        if (!result) {
          dropTargetRegistry.hideAllDropCursorsExcept(null)
          return
        }
        const cursor = result.target.getDropCursor()
        if (cursor) positionDropCursorAtHit(cursor, result.containerEl, result.hit)
        dropTargetRegistry.hideAllDropCursorsExcept(result.target)
      }
    }
    const handleMouseUp = (e: globalThis.MouseEvent) => {
      gutterAnchorRef.current = [-1, -1]
      document.body.classList.remove('text-selecting')
      if (isMoveDraggingRef.current) {
        isMoveDraggingRef.current = false
        dropTargetRegistry.hideAllDropCursorsExcept(null)
        const sourceCtrl = getController()
        if (!sourceCtrl) return
        const result = dropTargetRegistry.findTargetAtPoint(e.clientX, e.clientY)
        if (!result) return
        // Never crossed the threshold → plain click: collapse to a caret at the
        // release point (see MOVE_DRAG_THRESHOLD_PX for the why). A click can't land
        // in another editor, so guard the caret placement to the source editor.
        if (!moveDidDragRef.current) {
          if (result.target.getController() === sourceCtrl) {
            sourceCtrl.setCursorFromGlobalOffset(result.hit.globalOffset)
          }
          return
        }
        const targetCtrl = result.target.getController()
        if (targetCtrl === sourceCtrl) {
          sourceCtrl.moveSelectionTo(result.hit.globalOffset)
        } else if (targetCtrl) {
          // Cross-editor drop: wrap source-delete + target-paste in one undo
          // group so a single press of cmd-z reverts both halves.
          const performMove = () => sourceCtrl.moveSelectionAcrossEditors(targetCtrl, result.hit.globalOffset)
          if (unifiedUndoManager) unifiedUndoManager.withGroup(performMove)
          else performMove()
        }
        return
      }
      isDraggingRef.current = false
    }
    document.addEventListener('mousemove', handleMouseMove)
    document.addEventListener('mouseup', handleMouseUp)
    return () => {
      document.removeEventListener('mousemove', handleMouseMove)
      document.removeEventListener('mouseup', handleMouseUp)
      document.body.classList.remove('text-selecting') // safety: unmount mid-drag
    }
  }, [getState, getController, getGlobalOffset, gutterAnchorRef, unifiedUndoManager])

  return {
    handleDragStart,
    handleMoveStart,
    handleGutterDragStart,
    handleGutterDragUpdate,
    selectLineRange,
    getGlobalOffset,
    gutterAnchorRef,
  }
}
