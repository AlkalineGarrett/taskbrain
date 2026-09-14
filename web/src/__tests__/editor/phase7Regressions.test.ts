import { describe, it, expect } from 'vitest'
import { compileTaskAttention } from '@/dsl/taskAttention'
import { applyTaskAttention } from '@/editor/TaskAttentionDisplay'
import { computeCompletedDisplay } from '@/editor/CompletedLineUtils'
import { segmentLine } from '@/dsl/directives/DirectiveSegmenter'

describe('Phase 7 manual regressions', () => {
  it('dims all descendants of a revealed parent, including a newly inserted child', () => {
    const texts = ['Note', '☐ Parent {.prominence: "hidden"}', '\t☐ Child', '\t☐ New child', '☐ Peer']
    const result = applyTaskAttention(computeCompletedDisplay(new Set(), new Set(), texts, false), texts,
      texts.map(t => compileTaskAttention(t, 'UTC')), 0, new Set([1]))
    expect([...result.effectiveHidden]).toEqual([])
    expect([...result.fadedIndices]).toEqual([1, 2, 3])
  })
  it('keeps completed and scheduled groups distinct', () => {
    const texts = ['Note', '☑ Done', '☐ Hidden {.prominence: "hidden"}']
    const result = applyTaskAttention(computeCompletedDisplay(new Set([1]), new Set(), texts, false), texts,
      texts.map(t => compileTaskAttention(t, 'UTC')), 0, new Set(), false, false, false)
    expect(result.displayItems).toEqual([{ type: 'visible', realIndex: 0 },
      { type: 'placeholder', count: 1, indentLevel: 0, startIndex: 1, endIndex: 1 },
      { type: 'placeholder', count: 1, indentLevel: 0, startIndex: 2, endIndex: 2, scheduled: true }])
  })
  for (const text of ['{.start: "tomorrow"}', '{.prominence: "unknown"}', '{.prominence: "device_alarm"}', '{.start: parse_day_time_offset("-1d")}']) {
    it('explains unusable scheduling: ' + text, () => {
      const segment = segmentLine(text, 'id', new Map())[0]!
      expect(segment.kind === 'Directive' && segment.result?.error).toContain(text.includes('parse_day_time_offset') ? 'relative .start also needs .due to be set' : 'Unrecognized')
    })
  }
})
