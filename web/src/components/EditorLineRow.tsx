import { DisplayAncestorsContext } from '@/editor/DisplayContext'
import { bandAncestors } from '@/editor/BandCollapse'
import type { CSSProperties } from 'react'
import { EditorLine, type EditorLineProps } from './EditorLine'
import { rowGutterOpacity, rowOpacityStyle } from '@/editor/CompletedLineUtils'

/**
 * The single shared per-line editor row, used by BOTH the main editor
 * (`NoteEditorScreen`) and the embedded editor (`ViewDirectiveRenderer`). It owns
 * the row `<div>` + the recently-checked/closed-line opacity variable (`rowOpacityStyle`) +
 * the inner `<EditorLine>`, so text can dim while directive editors remain opaque. A new per-line render behaviour is added here once and
 * both surfaces inherit it. (Bug it prevents: the embedded editor once skipped the
 * grayed-until-save opacity because this markup was hand-rolled twice.)
 *
 * The host surface still owns everything ABOVE a row — its scroll container / gutter
 * (main) or subgrid container + activation (embedded), the completed-collapse
 * placeholders (shared `CompletedPlaceholderRow`), and — main only — pure-view-host
 * hiding + nested `ViewDirectiveRenderer`s. See docs/main-vs-inline-editor.md.
 */
export interface EditorLineRowProps {
  /** Everything forwarded to the inner `<EditorLine>`. Both surfaces wire the directive
   *  callbacks (they're required keys on [EditorLineProps] so neither can silently drop
   *  one); `allowAutoFocus`/`showFocusHighlight` differ per surface. */
  lineProps: EditorLineProps
  /** Reduced-opacity styling: a recently-checked line kept visible until save, or a
   *  still-shown closed line. Never hand-roll this — it's the whole point. */
  faded: boolean
  /** Row CSS-module class from the host (grid placement differs main vs embedded).
   *  Optional because CSS-module lookups are typed `string | undefined`. */
  rowClassName?: string
  /** Drop-router selector attribute — 'data-line-index' (main) or
   *  'data-view-line-index' (embedded). */
  lineIndexAttr: 'data-line-index' | 'data-view-line-index'
  /** Extra data-attrs (embedded passes `data-view-note-id`). */
  extraAttrs?: Record<string, string>
}

export function EditorLineRow({
  lineProps,
  faded,
  rowClassName,
  lineIndexAttr,
  extraAttrs,
}: EditorLineRowProps) {
  const text = lineProps.editorState.lines[lineProps.lineIndex]?.text
  const state = lineProps.editorState
  const index = lineProps.lineIndex
  return (<>
    <DisplayAncestorsContext.Provider value={[state.lines[index]!.effectiveId, ...bandAncestors(state.lines, index, state.parentId, state.displayAncestors)]}>
    <div
      {...{ [lineIndexAttr]: lineProps.lineIndex }}
      {...extraAttrs}
      className={rowClassName}
      style={{ '--line-text-color': lineProps.editorState.futureLineIds.has(lineProps.editorState.lines[lineProps.lineIndex]!.effectiveId) ? 'var(--color-task-future)' : 'initial', backgroundColor: lineProps.editorState.recentlyActivatedIds.has(lineProps.editorState.lines[lineProps.lineIndex]!.effectiveId) ? 'var(--color-recently-activated)' : undefined, '--line-opacity': rowOpacityStyle(faded, text)?.opacity ?? 1, '--gutter-opacity': rowGutterOpacity(faded, text, lineProps.editorState.futureLineIds.has(lineProps.editorState.lines[lineProps.lineIndex]!.effectiveId)) } as CSSProperties}
    >
      <EditorLine {...lineProps} />
    </div>
    </DisplayAncestorsContext.Provider>
  </>)
}
