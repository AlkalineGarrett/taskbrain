import { useMemo } from 'react'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { segmentLine } from '@/dsl/directives/DirectiveSegmenter'

const emptyResults = new Map<string, DirectiveResult>()

/** Shared source-to-display mapping for a line's caret and selection. */
export function useDirectiveSegments(
  content: string,
  lineId: string,
  branchId: string | undefined,
  results: Map<string, DirectiveResult> | undefined,
) {
  // LineState mutates in place: key on the actual values, not the line object.
  return useMemo(
    () => segmentLine(content, lineId, results ?? emptyResults, branchId),
    [content, lineId, branchId, results],
  )
}
