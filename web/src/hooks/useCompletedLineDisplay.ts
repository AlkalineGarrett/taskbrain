import { useEffect, useMemo, useRef } from 'react'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import {
  computeCompletedDisplay,
  computeHiddenIndices,
  nearestVisibleLine,
  toTabIndentedTexts,
} from '@/editor/CompletedLineUtils'

/**
 * Derives the visible display items, faded-line indices, and effective hidden
 * set when the show-completed toggle is off, accounting for recently-checked
 * lines that should remain visible at reduced opacity until the next toggle.
 *
 * Also installs the focus-snap effect: when toggling completed OFF, if the
 * focus is on a now-hidden line, jump to the nearest visible one.
 */
export function useCompletedLineDisplay(
  editorState: EditorState,
  controller: EditorController,
  showCompleted: boolean,
) {
  // editorState.lines is mutated in place — its array reference is stable
  // across edits, so it can't be used as a useMemo dep. Memos below key on
  // lineTextsKey (a derived string) instead, which changes when content does.
  // Tab-indented view (depth from the structural chain) — the completed-line
  // algorithms compute subtree blocks from leading tabs. Keyed on the resulting
  // string so the memos recompute when content OR depth changes.
  const lineTexts = toTabIndentedTexts(editorState.lines)
  const lineTextsKey = lineTexts.join('\n')

  const hiddenIndices = useMemo(
    () => computeHiddenIndices(lineTexts, showCompleted),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [lineTextsKey, showCompleted],
  )

  // Snapshot the recently-checked Set into a stable string key — the Set is
  // mutated in place, so reference/size comparison alone won't trigger recompute.
  const recentlyChecked = controller.recentlyCheckedIndices
  const recentlyCheckedKey = [...recentlyChecked].join(',')

  // Single-sourced with the embedded editor (ViewDirectiveRenderer). The main
  // editor never runs in hopper mode, so isHopper=false here.
  const { effectiveHidden, fadedIndices, displayItems } = useMemo(
    () => computeCompletedDisplay(hiddenIndices, recentlyChecked, lineTexts, false),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [hiddenIndices, recentlyCheckedKey, lineTextsKey],
  )

  controller.hiddenIndices = effectiveHidden

  const prevShowCompletedRef = useRef(showCompleted)
  useEffect(() => {
    if (prevShowCompletedRef.current && !showCompleted) {
      if (hiddenIndices.has(editorState.focusedLineIndex)) {
        const newFocus = nearestVisibleLine(lineTexts, editorState.focusedLineIndex, hiddenIndices)
        const newFocusLine = editorState.lines[newFocus]
        if (newFocusLine) controller.setCursor(newFocusLine.effectiveId, newFocusLine.cursorPosition)
      }
      if (editorState.hasSelection) {
        editorState.clearSelection()
      }
    }
    prevShowCompletedRef.current = showCompleted
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [showCompleted])

  return { displayItems, fadedIndices }
}
