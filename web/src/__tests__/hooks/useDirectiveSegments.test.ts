import { renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { useDirectiveSegments } from '../../hooks/useDirectiveSegments'
import { segmentLine } from '../../dsl/directives/DirectiveSegmenter'
import type { DirectiveResult } from '../../dsl/directives/DirectiveResult'

describe('useDirectiveSegments', () => {
  it('shares the same mapping until a segmentation input changes', () => {
    const props = { content: 'text {once{1}}', lineId: 'line', branchId: 'branch', results: new Map<string, DirectiveResult>() }
    const { result, rerender } = renderHook(p =>
      useDirectiveSegments(p.content, p.lineId, p.branchId, p.results), { initialProps: props })
    const original = result.current
    rerender({ ...props })
    expect(result.current).toBe(original)
    for (const changed of [
      { ...props, content: 'longer {once{1}}' },
      { ...props, lineId: 'another-line' },
      { ...props, branchId: 'another-branch' },
      { ...props, results: new Map<string, DirectiveResult>() },
    ]) {
      rerender(changed)
      expect(result.current).not.toBe(original)
      expect(result.current).toEqual(segmentLine(changed.content, changed.lineId, changed.results, changed.branchId))
      rerender(props)
    }
  })

  it('handles absent results and plain text without a directive chip', () => {
    const { result } = renderHook(() => useDirectiveSegments('plain text', 'line', undefined, undefined))
    expect(result.current).toEqual([{ kind: 'Text', content: 'plain text', rangeStart: 0, rangeEnd: 10 }])
  })
})
