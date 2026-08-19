import { useLayoutEffect, useState, type RefObject } from 'react'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import type { LineState } from '@/editor/LineState'
import { segmentLine } from '@/dsl/directives/DirectiveSegmenter'
import { mapSourceOffsetToDisplay } from '@/editor/TextMeasure'

interface UseSelectionRectsOptions {
  /** Inclusive-exclusive content-relative selection range, or null for no selection on this line. */
  contentSelection: [number, number] | null
  content: string
  line: LineState
  directiveResults: Map<string, DirectiveResult> | undefined
  /** Overlay element used by regular (non-directive) lines. Preferred when present. */
  overlayRef: RefObject<HTMLDivElement | null>
  /** Directive content element used by chip lines (when overlay is absent). */
  directiveContentRef: RefObject<HTMLDivElement | null>
}

/**
 * Computes selection-highlight rectangles for the content range on a single
 * editor line. Walks text nodes inside whichever element is rendered (overlay
 * or directive chip content), builds a Range, and returns one DOMRect per
 * visual row, expanded to the element's full line-height so the highlight
 * doesn't sit only behind the glyph cap.
 */
export function useSelectionRects({
  contentSelection,
  content,
  line,
  directiveResults,
  overlayRef,
  directiveContentRef,
}: UseSelectionRectsOptions): DOMRect[] {
  const [selectionRects, setSelectionRects] = useState<DOMRect[]>([])
  const hasContentSelection = contentSelection != null && contentSelection[0] < contentSelection[1]

  useLayoutEffect(() => {
    if (!hasContentSelection || !contentSelection) {
      if (selectionRects.length > 0) setSelectionRects([])
      return
    }

    const el = overlayRef.current ?? directiveContentRef.current
    if (!el) {
      if (selectionRects.length > 0) setSelectionRects([])
      return
    }

    let selStart = contentSelection[0]
    let selEnd = contentSelection[1]
    if (!overlayRef.current && directiveContentRef.current) {
      const segments = segmentLine(content, line.effectiveId, directiveResults ?? new Map(), line.branchIds[0])
      selStart = mapSourceOffsetToDisplay(selStart, segments)
      selEnd = mapSourceOffsetToDisplay(selEnd, segments)
    }

    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT)
    let startNode: Node | null = null
    let startOffset = 0
    let endNode: Node | null = null
    let endOffset = 0
    let accumulated = 0
    let textNode = walker.nextNode()
    while (textNode) {
      const len = textNode.textContent?.length ?? 0
      if (!startNode && accumulated + len > selStart) {
        startNode = textNode
        startOffset = selStart - accumulated
      }
      if (accumulated + len >= selEnd) {
        endNode = textNode
        endOffset = selEnd - accumulated
        break
      }
      accumulated += len
      textNode = walker.nextNode()
    }
    if (!startNode || !endNode) {
      if (selectionRects.length > 0) setSelectionRects([])
      return
    }
    const range = document.createRange()
    range.setStart(startNode, startOffset)
    range.setEnd(endNode, endOffset)
    const elRect = el.getBoundingClientRect()
    const parsedLineHeight = parseFloat(getComputedStyle(el).lineHeight)
    const lineHeight = isNaN(parsedLineHeight) ? el.getBoundingClientRect().height : parsedLineHeight
    const rawRects = range.getClientRects()
    // A Range returns MULTIPLE rects on the same visual row when the selection spans an
    // inline chip (text-before | chip | text-after are separate fragments). Union each
    // row's fragments into one spanning rect — dropping all-but-the-first (an earlier
    // dedup-by-top) hid everything past the directive. Grouped by row so a wrapped line
    // still yields one rect per visual row.
    const rows: { left: number; right: number; top: number; height: number }[] = []
    for (let i = 0; i < rawRects.length; i++) {
      const r = rawRects[i]!
      if (r.width === 0 && r.height === 0) continue
      const row = rows.find((x) => Math.abs(x.top - r.top) < 2)
      if (row) {
        row.left = Math.min(row.left, r.left)
        row.right = Math.max(row.right, r.right)
      } else {
        rows.push({ left: r.left, right: r.right, top: r.top, height: r.height })
      }
    }
    const rects = rows.map((row) => {
      // Expand to full line-height, centered on the glyph center.
      const top = row.top + row.height / 2 - lineHeight / 2
      return new DOMRect(row.left - elRect.left, top - elRect.top, row.right - row.left, lineHeight)
    })
    setSelectionRects(rects)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [contentSelection?.[0], contentSelection?.[1], content, hasContentSelection, directiveResults])

  return selectionRects
}
