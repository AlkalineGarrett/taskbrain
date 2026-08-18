import { beforeEach, describe, expect, it } from 'vitest'
import { flattenGuardStore } from '../../data/FlattenGuardStore'

/**
 * One user action fires the guard several times for the same note (live op, then
 * save + echo). The store collapses those into one record with an occurrence count,
 * so the counter reflects distinct triggers — not internal re-fires.
 */
describe('FlattenGuardStore same-trigger dedup', () => {
  beforeEach(() => flattenGuardStore.clear())

  it('collapses same-note detections within the window into one record', () => {
    flattenGuardStore.record('n1', 'EDIT_OP', 'summary', 'detail')
    flattenGuardStore.record('n1', 'SAVE', 'summary', 'detail')
    flattenGuardStore.record('n1', 'LOAD', 'summary', 'detail')
    expect(flattenGuardStore.count).toBe(1)
  })

  it('keeps a separate record for a different note', () => {
    flattenGuardStore.record('n1', 'EDIT_OP', 'summary', 'detail')
    flattenGuardStore.record('n2', 'EDIT_OP', 'summary', 'detail')
    expect(flattenGuardStore.count).toBe(2)
  })
})
