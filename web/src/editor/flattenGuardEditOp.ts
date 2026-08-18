import type { EditorState } from './EditorState'
import type { LineState } from './LineState'
import {
  clearAcceptedFlatten,
  detectFromParents,
  distinctParentCount,
  isFlatten,
  isFlattenAccepted,
} from '@/data/flattenGuard'
import { flattenGuardStore } from '@/data/FlattenGuardStore'
import { flattenGuardPromptStore } from '@/data/flattenGuardPrompt'

/** Per-line forensic dump for the live-op path: index, branchId, parent, content preview. */
export function dumpEditorLines(lines: LineState[], parents: Array<string | null>): string {
  return lines
    .map((l, i) => `  [${i}] id=${l.branchIds[0]} parent=${parents[i] ?? '-'} '${l.text.replace(/\t/g, '\\t').slice(0, 60)}'`)
    .join('\n')
}

/**
 * Wire the flatten guard's live editor-op detection onto an [EditorState]: after a
 * structural op reassigns parents, re-nesting clears any prior acceptance, and an op
 * that collapses a nested note to flat records a detection and opens the prompt. The
 * forensic dumps are built ONLY when a flatten actually fires (the cheap `isFlatten`
 * predicate gates the hot per-keystroke path). Single-sourced across the main editor
 * and every embedded session, which differ only in the noteId source.
 */
export function wireFlattenGuardEditOp(editorState: EditorState, noteId: () => string | undefined): void {
  editorState.onParentsReassigned = (before, after) => {
    const id = noteId()
    if (!id) return
    if (distinctParentCount(after) >= 2) clearAcceptedFlatten(id)
    if (isFlattenAccepted(id) || !isFlatten(before, after)) return
    const detection = detectFromParents(
      before,
      after,
      id,
      'EDIT_OP',
      dumpEditorLines(editorState.lines, before),
      dumpEditorLines(editorState.lines, after),
    )
    if (detection != null) {
      flattenGuardStore.recordDetection(detection)
      flattenGuardPromptStore.show(detection, null)
    }
  }
}
