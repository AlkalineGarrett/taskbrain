import { Instant, LocalDate, ZoneId, ZonedDateTime } from '@js-joda/core'
import '@js-joda/timezone'
import { type Recurrence } from './AttentionSchedule'

/**
 * Zone-aware next-occurrence engine for the unified schedule model
 * (`docs/unified-schedule.md`). Phase 0 — pure, wired to nothing.
 *
 * **Timezone is fundamental, never UTC.** Recurrence is computed in an explicit
 * IANA `zoneId` (e.g. `"America/Los_Angeles"`), carried by a user-level timezone
 * setting — so "daily at 8am" keeps its wall-clock across DST and the day turns
 * over in the user's zone, not UTC. This uses `@js-joda` (JSR-310); the Android
 * mirror (app/.../data/RecurrenceEngine.kt) uses `java.time`, the same model, so
 * results are identical (pinned by the golden-vector tests).
 *
 * Supported RRULE subset (matching the alarm stack's `RRuleParser`): `FREQ =
 * DAILY | WEEKLY | MONTHLY`, `INTERVAL` (default 1), `BYDAY` (weekday list).
 * Time-of-day is preserved from the anchor; MONTHLY clamps an overflowing day to
 * the month end. `afterCompletion` adds the interval as a pure duration (ms).
 */

// ISO day-of-week values: MON=1 .. SUN=7 (matches java.time / js-joda DayOfWeek.value).
const DAY_VALUE: Record<string, number> = {
  MO: 1, TU: 2, WE: 3, TH: 4, FR: 5, SA: 6, SU: 7,
}

interface Parsed {
  freq: string
  interval: number
  byDay: Set<number>
}

/** The next occurrence strictly after `afterMs`, in `zoneId`; null if there is none. */
export function nextOccurrence(recurrence: Recurrence, afterMs: number, zoneId: string): number | null {
  switch (recurrence.kind) {
    case 'none':
      return null
    case 'afterCompletion':
      return afterMs + recurrence.intervalMs
    case 'rrule':
      return nextRrule(recurrence.rule, afterMs, ZoneId.of(zoneId))
  }
}

/** The outcome of `reconcile`: anchors that came due, the advanced watermark, and the next future anchor. */
export interface ReconcileResult {
  dueAnchors: number[]
  materializedThroughMs: number | null
  nextAnchorMs: number | null
}

/** Safety backstop + natural chunk size: at most this many anchors per `reconcile` call. */
export const MAX_PER_RECONCILE = 10_000

/**
 * Idempotently materialize every occurrence whose anchor has passed since
 * `materializedThroughMs` (exclusive) up to `nowMs` (inclusive), advancing the
 * watermark. Re-running with the returned watermark yields no new anchors.
 *
 * Only **calendar** recurrence (`rrule`) time-walks successors; `none` and
 * `afterCompletion` materialize just the first occurrence — an `afterCompletion`
 * successor is anchored on *resolution time*, not the clock, so it is spawned by
 * the completion event (Phase 6), not here.
 *
 * A backlog larger than `MAX_PER_RECONCILE` is returned in a chunk with the
 * watermark advanced to the last chunked anchor; call again to continue (the
 * Phase-10 work-budget horizon wraps this).
 */
export function reconcile(
  recurrence: Recurrence,
  firstAnchorMs: number,
  materializedThroughMs: number | null,
  nowMs: number,
  zoneId: string,
): ReconcileResult {
  const dueAnchors: number[] = []
  let watermark = materializedThroughMs

  // First occurrence — materialize if due and not yet materialized (all kinds).
  if (watermark === null && firstAnchorMs <= nowMs) {
    dueAnchors.push(firstAnchorMs)
    watermark = firstAnchorMs
  }

  let nextAnchorMs: number | null
  if (recurrence.kind === 'rrule') {
    const zone = ZoneId.of(zoneId)
    const rule = parse(recurrence.rule) // parse once; the loop reuses it
    let anchor: number | null = watermark === null ? firstAnchorMs : nextFromParsed(rule, watermark, zone)
    let guard = 0
    while (anchor !== null && anchor <= nowMs && guard < MAX_PER_RECONCILE) {
      dueAnchors.push(anchor)
      watermark = anchor
      anchor = nextFromParsed(rule, anchor, zone)
      guard++
    }
    nextAnchorMs = anchor
  } else {
    // none / afterCompletion: only an unmaterialized future first occurrence is time-scheduled.
    nextAnchorMs = watermark === null && firstAnchorMs > nowMs ? firstAnchorMs : null
  }

  return { dueAnchors, materializedThroughMs: watermark, nextAnchorMs }
}

function parse(rrule: string): Parsed {
  const parts: Record<string, string> = {}
  for (const part of rrule.split(';')) {
    const eq = part.indexOf('=')
    if (eq > 0) parts[part.slice(0, eq).trim().toUpperCase()] = part.slice(eq + 1).trim()
  }
  const freq = parts['FREQ']?.toUpperCase()
  if (!freq) throw new Error(`RRULE missing FREQ: ${rrule}`)
  const interval = Math.max(1, parseInt(parts['INTERVAL'] ?? '1', 10) || 1)
  const byDay = new Set<number>()
  if (parts['BYDAY']) {
    for (const tok of parts['BYDAY'].split(',')) {
      const v = DAY_VALUE[tok.trim().toUpperCase()]
      if (v !== undefined) byDay.add(v)
    }
  }
  return { freq, interval, byDay }
}

function nextRrule(rrule: string, afterMs: number, zone: ZoneId): number | null {
  return nextFromParsed(parse(rrule), afterMs, zone)
}

function nextFromParsed(rule: Parsed, afterMs: number, zone: ZoneId): number | null {
  const zdt = Instant.ofEpochMilli(afterMs).atZone(zone)
  let next: ZonedDateTime
  switch (rule.freq) {
    case 'DAILY':
      next = zdt.plusDays(rule.interval)
      break
    case 'MONTHLY':
      next = zdt.plusMonths(rule.interval) // JSR-310 clamps an invalid day to month end
      break
    case 'WEEKLY':
      if (rule.byDay.size === 0) {
        next = zdt.plusWeeks(rule.interval)
      } else {
        const cand = nextByDay(zdt.toLocalDate(), rule.byDay, rule.interval)
        if (cand === null) return null
        next = cand.atTime(zdt.toLocalTime()).atZone(zone)
      }
      break
    default:
      return null
  }
  return next.toInstant().toEpochMilli()
}

/** Soonest date strictly after `start` whose day-of-week is in `byDay` and whose week is `interval`-aligned. */
function nextByDay(start: LocalDate, byDay: Set<number>, interval: number): LocalDate | null {
  const maxScan = interval * 7 + 7
  for (let d = 1; d <= maxScan; d++) {
    const cand = start.plusDays(d)
    if (byDay.has(cand.dayOfWeek().value()) && weekAligned(start, cand, interval)) return cand
  }
  return null
}

function weekAligned(start: LocalDate, cand: LocalDate, interval: number): boolean {
  if (interval <= 1) return true
  const startMonday = start.toEpochDay() - (start.dayOfWeek().value() - 1)
  const candMonday = cand.toEpochDay() - (cand.dayOfWeek().value() - 1)
  return (Math.floor((candMonday - startMonday) / 7) % interval) === 0
}
