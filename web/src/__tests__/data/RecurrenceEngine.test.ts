import { describe, it, expect } from 'vitest'
import { Instant } from '@js-joda/core'
import '@js-joda/timezone'
import { nextOccurrence, reconcile } from '../../data/RecurrenceEngine'
import { type Recurrence } from '../../data/AttentionSchedule'

/**
 * Golden vectors — the SAME (recurrence, afterMs, zone) inputs and expected
 * outputs appear verbatim in
 * app/src/test/java/org/alkaline/taskbrain/data/RecurrenceEngineTest.kt.
 * Identical results on both platforms prove the java.time / js-joda parity.
 */
const LA = 'America/Los_Angeles'
const ms = (iso: string) => Instant.parse(iso).toEpochMilli()

describe('RecurrenceEngine.nextOccurrence', () => {
  it('daily preserves wall-clock across a DST spring-forward', () => {
    // Mar 7 08:00 LA (PST, UTC-8) -> Mar 8 08:00 LA (PDT, UTC-7): a 23h jump, not 24h.
    const after = ms('2026-03-07T16:00:00Z')
    const next = nextOccurrence({ kind: 'rrule', rule: 'FREQ=DAILY' }, after, LA)
    expect(next).toBe(ms('2026-03-08T15:00:00Z'))
    expect(next! - after).toBe(23 * 3_600_000) // DST-aware: 23h, not 24h
  })

  it('weekly BYDAY finds the next matching weekday', () => {
    // Mon Mar 2 09:00 LA -> Wed Mar 4 09:00 LA (M/W/F).
    const next = nextOccurrence({ kind: 'rrule', rule: 'FREQ=WEEKLY;BYDAY=MO,WE,FR' }, ms('2026-03-02T17:00:00Z'), LA)
    expect(next).toBe(ms('2026-03-04T17:00:00Z'))
  })

  it('monthly clamps an overflowing day to the month end', () => {
    // Jan 31 09:00 LA -> Feb 28 09:00 LA (2026 is non-leap).
    const next = nextOccurrence({ kind: 'rrule', rule: 'FREQ=MONTHLY' }, ms('2026-01-31T17:00:00Z'), LA)
    expect(next).toBe(ms('2026-02-28T17:00:00Z'))
  })

  it('after-completion adds the interval as a pure duration', () => {
    const after = ms('2026-03-07T16:00:00Z')
    const interval = 3 * 24 * 3_600_000
    expect(nextOccurrence({ kind: 'afterCompletion', intervalMs: interval }, after, LA)).toBe(after + interval)
  })

  it('none has no next occurrence', () => {
    expect(nextOccurrence({ kind: 'none' }, 0, LA)).toBeNull()
  })
})

describe('RecurrenceEngine.reconcile', () => {
  // daily 8am LA in June (PDT throughout, so each day is exactly +24h)
  const daily: Recurrence = { kind: 'rrule', rule: 'FREQ=DAILY' }
  const d0 = ms('2026-06-01T15:00:00Z') // Jun 1 08:00 LA
  const d1 = ms('2026-06-02T15:00:00Z')
  const d2 = ms('2026-06-03T15:00:00Z')
  const d3 = ms('2026-06-04T15:00:00Z')
  const jun3evening = ms('2026-06-04T03:00:00Z') // Jun 3 20:00 LA — d0,d1,d2 are due, d3 is not

  it('from scratch materializes every passed anchor and reports the next', () => {
    const r = reconcile(daily, d0, null, jun3evening, LA)
    expect(r.dueAnchors).toEqual([d0, d1, d2])
    expect(r.materializedThroughMs).toBe(d2)
    expect(r.nextAnchorMs).toBe(d3)
  })

  it('is idempotent — re-running with the watermark yields nothing new', () => {
    const r = reconcile(daily, d0, d2, jun3evening, LA)
    expect(r.dueAnchors).toEqual([])
    expect(r.materializedThroughMs).toBe(d2)
    expect(r.nextAnchorMs).toBe(d3)
  })

  it('continues from an existing watermark', () => {
    const r = reconcile(daily, d0, d0, jun3evening, LA)
    expect(r.dueAnchors).toEqual([d1, d2])
    expect(r.materializedThroughMs).toBe(d2)
  })

  it('of a future first occurrence materializes nothing but schedules it', () => {
    const future = ms('2026-06-10T15:00:00Z')
    const r = reconcile(daily, future, null, jun3evening, LA)
    expect(r.dueAnchors).toEqual([])
    expect(r.materializedThroughMs).toBeNull()
    expect(r.nextAnchorMs).toBe(future)
  })

  it('of a one-shot materializes only the first, no successor', () => {
    const r = reconcile({ kind: 'none' }, d0, null, jun3evening, LA)
    expect(r.dueAnchors).toEqual([d0])
    expect(r.materializedThroughMs).toBe(d0)
    expect(r.nextAnchorMs).toBeNull()
  })

  it('of after-completion does not time-walk successors', () => {
    const oneDay = 24 * 3_600_000
    const r = reconcile({ kind: 'afterCompletion', intervalMs: oneDay }, d0, null, jun3evening, LA)
    expect(r.dueAnchors).toEqual([d0])
    expect(r.materializedThroughMs).toBe(d0)
    expect(r.nextAnchorMs).toBeNull()
  })
})
