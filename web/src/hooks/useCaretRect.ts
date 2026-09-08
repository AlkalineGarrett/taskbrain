import { useLayoutEffect, useState, type RefObject } from 'react'
import type { DirectiveSegment } from '@/dsl/directives/DirectiveSegmenter'
import { getSourceCaretRectInElement } from '@/editor/TextMeasure'

export interface CaretRect {
  x: number
  y: number
  height: number
}

interface UseCaretRectOptions {
  /** Content-space caret offset, or null to hide the caret (unfocused, or a range is
   *  selected — the highlight shows instead). */
  caretOffset: number | null
  segments: DirectiveSegment[]
  /** The chip-display element the caret is measured against. */
  directiveContentRef: RefObject<HTMLDivElement | null>
  /** Bumped to force a re-measure after a layout change (focus/version) even when
   *  [caretOffset]/[content] are unchanged. */
  measureKey: unknown
}

/**
 * Pixel position of the text caret within the collapsed chip display — the custom
 * caret web draws while editing a directive line (the native textarea caret sits at
 * the RAW-source position, which doesn't match the chip layout, so it's hidden).
 *
 * Maps the content-space offset through `mapSourceOffsetToDisplay` (so an offset
 * inside a directive's source lands at its chip) and measures with
 * `getCharRectInElement` — the same source→display machinery `useSelectionRects` uses,
 * so the caret and the selection highlight can't disagree.
 */
export function useCaretRect({
  caretOffset,
  segments,
  directiveContentRef,
  measureKey,
}: UseCaretRectOptions): CaretRect | null {
  const [rect, setRect] = useState<CaretRect | null>(null)

  useLayoutEffect(() => {
    const el = directiveContentRef.current
    if (caretOffset == null || !el) {
      setRect((prev) => (prev == null ? prev : null))
      return
    }
    // Shared source→pixel machinery (also drives the move-drag drop cursor): boundary-snaps
    // to a chip's outer edge and maps source→display so the caret and the selection
    // highlight can't disagree.
    const r = getSourceCaretRectInElement(el, caretOffset, segments)
    if (!r) {
      setRect((prev) => (prev == null ? prev : null))
      return
    }
    const elRect = el.getBoundingClientRect()
    const parsedLineHeight = parseFloat(getComputedStyle(el).lineHeight)
    const lineHeight = isNaN(parsedLineHeight) ? (r.height || elRect.height) : parsedLineHeight
    // Center the caret on the glyph row, expanded to the full line height.
    setRect({ x: r.left - elRect.left, y: r.top + r.height / 2 - lineHeight / 2 - elRect.top, height: lineHeight })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [caretOffset, segments, measureKey])

  return rect
}
