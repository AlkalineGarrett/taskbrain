import { describe, expect, it } from 'vitest'
import { bandAncestors } from '@/editor/BandCollapse'
import { LineState } from '@/editor/LineState'
import { applyTaskAttention } from '@/editor/TaskAttentionDisplay'
import { compileTaskAttention } from '@/dsl/taskAttention'
import { computeCompletedDisplay } from '@/editor/CompletedLineUtils'

function line(id: string, parent: string | null) {
  const result = new LineState(id, 0, [id]); result.parentBranchId = parent; return result
}
describe('rendered band ancestry', () => {
  it('crosses two embed boundaries while stopping at the rendered root of a branch view', () => {
    const lines = [line('B', 'outside-view'), line('parent', 'B'), line('child', 'parent')]
    expect(bandAncestors(lines, 2, 'B', ['A-view', 'A', 'N-view', 'N'])).toEqual(['parent', 'B', 'A-view', 'A', 'N-view', 'N'])
  })
  it('ignores a parent absent from the render and terminates a structural cycle', () => {
    expect(bandAncestors([line('root', null), line('child', 'missing')], 1, 'root', ['view', 'container'])).toEqual(['root', 'view', 'container'])
    expect(bandAncestors([line('a', 'b'), line('b', 'a'), line('child', 'a')], 2, 'root')).toEqual(['a', 'b', 'root'])
  })
  it('never collapses ACTIVE, while a collapsed parent still owns its descendants', () => {
    const texts = ['Title', '☐ Active', '☐ Hidden {.prominence: "hidden"}', '\t☐ Child']
    const result = applyTaskAttention(computeCompletedDisplay(new Set(), new Set(), texts, false), texts, texts.map(t => compileTaskAttention(t, 'UTC')), 0, () => true)
    expect([...result.effectiveHidden]).toEqual([2, 3])
  })
})
