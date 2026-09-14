import { useTaskAttentionDisplay } from './useTaskAttentionDisplay'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'
import { computeCompletedDisplay, toTabIndentedTexts } from '@/editor/CompletedLineUtils'

/** Shared band display, including save-time fading and focus correction. */
export function useCompletedLineDisplay(editorState: EditorState, controller: EditorController) {
  const texts = toTabIndentedTexts(editorState.lines)
  const base = computeCompletedDisplay(new Set(), controller.recentlyCheckedIndices, texts, false)
  const attention = useTaskAttentionDisplay(base, editorState.lines, texts, false, controller)
  controller.hiddenIndices = attention.effectiveHidden
  return attention
}
