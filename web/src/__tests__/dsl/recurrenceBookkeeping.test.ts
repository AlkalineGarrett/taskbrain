import { describe, it, expect } from 'vitest'
import {
  stampResolvedAt,
  stampCanceledAt,
  setTemporalDirective,
  removeDirective,
  advanceCompletedOccurrence,
  wallClock,
} from '../../dsl/recurrenceBookkeeping'
import { extractTaskConfig } from '../../dsl/taskConfig'
import type { DateTimeVal } from '../../dsl/runtime/DslValue'

/**
 * Parity companion: app/src/test/java/org/alkaline/taskbrain/dsl/RecurrenceBookkeepingTest.kt
 * asserts the SAME lines + epoch produce the SAME stamped text.
 *
 * epoch 0 pins the format deterministically without timezone arithmetic:
 *   UTC → "1970-01-01 00:00:00", America/Los_Angeles (PST, UTC-8) → "1969-12-31 16:00:00".
 */
describe('wallClock', () => {
  it('formats epoch 0 as a parse_datetime-ready wall-clock in the given zone', () => {
    expect(wallClock(0, 'UTC')).toBe('1970-01-01 00:00:00')
    expect(wallClock(0, 'America/Los_Angeles')).toBe('1969-12-31 16:00:00')
  })
})

describe('stampResolvedAt', () => {
  const resolvedIso = (text: string) => (extractTaskConfig(text).attrs.resolvedAt as DateTimeVal | null)?.value ?? null
  const dueIso = (text: string) => (extractTaskConfig(text).attrs.due as DateTimeVal | null)?.value ?? null

  it('stamps resolved_at on a completed recurring line, keeping the existing due', () => {
    const line = '☑ Water plants {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")}'
    const out = stampResolvedAt(line, 0, 'UTC')!
    expect(out).not.toBeNull()
    expect(resolvedIso(out)).toBe('1970-01-01T00:00:00')
    expect(dueIso(out)).toBe('2026-01-01T09:00:00') // due untouched
  })

  it('works for calendar (rrule) recurrence too', () => {
    const line = '☑ Standup {recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-01 09:00")}'
    expect(resolvedIso(stampResolvedAt(line, 0, 'UTC')!)).toBe('1970-01-01T00:00:00')
  })

  it('inserts a due (= now) when the recurring line had none', () => {
    const line = '☑ Water plants {recur(after: "3d")}'
    const out = stampResolvedAt(line, 0, 'UTC')!
    expect(dueIso(out)).toBe('1970-01-01T00:00:00')
    expect(resolvedIso(out)).toBe('1970-01-01T00:00:00')
  })

  it('stamps a non-recurring completed task as an audit record, without inserting a due', () => {
    const out = stampResolvedAt('☑ File taxes {.due: parse_datetime("2026-04-15 17:00")}', 0, 'UTC')!
    expect(resolvedIso(out)).toBe('1970-01-01T00:00:00')
    expect(dueIso(out)).toBe('2026-04-15T17:00:00') // due untouched — no occurrence anchor for a plain task
  })

  it('a non-recurring completed task with no due gets resolved_at but no due', () => {
    const out = stampResolvedAt('☑ File taxes', 0, 'UTC')!
    expect(resolvedIso(out)).toBe('1970-01-01T00:00:00')
    expect(dueIso(out)).toBeNull()
  })

  it('returns null for an unchecked recurring line', () => {
    expect(stampResolvedAt('☐ Water plants {recur(after: "3d")}', 0, 'UTC')).toBeNull()
  })

  it('stamps a recurring cancelled occurrence but NOT a standalone implied one', () => {
    expect(stampResolvedAt('⊘ Water plants {recur(after: "3d")}', 0, 'UTC')).not.toBeNull()
    // A ▣ never gains resolved_at on its own — it advances only when its parent advances.
    expect(stampResolvedAt('▣ Water plants {recur(after: "3d")}', 0, 'UTC')).toBeNull()
  })

  it('is idempotent — already-stamped line returns null', () => {
    const line = '☑ Water plants {recur(after: "3d")} {.resolved_at: parse_datetime("1970-01-01 00:00:00")}'
    expect(stampResolvedAt(line, 0, 'UTC')).toBeNull()
  })
})

describe('stampCanceledAt', () => {
  const canceledIso = (text: string) => (extractTaskConfig(text).attrs.canceledAt as DateTimeVal | null)?.value ?? null
  const dueIso = (text: string) => (extractTaskConfig(text).attrs.due as DateTimeVal | null)?.value ?? null

  it('stamps canceled_at on a cancelled task (recurring or not), without a due anchor', () => {
    const out = stampCanceledAt('⊘ Water plants {recur(after: "3d")}', 0, 'UTC')!
    expect(canceledIso(out)).toBe('1970-01-01T00:00:00')
    expect(dueIso(out)).toBeNull() // cancel never advances → no occurrence anchor
  })

  it('returns null for a non-cancelled line (☑ / ☐ / ▣)', () => {
    expect(stampCanceledAt('☑ Water plants {recur(after: "3d")}', 0, 'UTC')).toBeNull()
    expect(stampCanceledAt('☐ Water plants {recur(after: "3d")}', 0, 'UTC')).toBeNull()
    expect(stampCanceledAt('▣ Water plants {recur(after: "3d")}', 0, 'UTC')).toBeNull()
  })

  it('is idempotent — already-stamped cancelled line returns null', () => {
    expect(stampCanceledAt('⊘ Abandoned {.canceled_at: parse_datetime("1970-01-01 00:00:00")}', 0, 'UTC')).toBeNull()
  })
})

describe('setTemporalDirective', () => {
  it('appends a new directive with a leading space', () => {
    expect(setTemporalDirective('☑ Task', 'resolved_at', '1970-01-01 00:00:00')).toBe(
      '☑ Task {.resolved_at: parse_datetime("1970-01-01 00:00:00")}',
    )
  })

  it('replaces an existing directive in place, preserving surrounding text', () => {
    const line = '☑ Task {.due: parse_datetime("2020-01-01 00:00")} trailing'
    expect(setTemporalDirective(line, 'due', '2030-06-15 12:00:00')).toBe(
      '☑ Task {.due: parse_datetime("2030-06-15 12:00:00")} trailing',
    )
  })
})

describe('removeDirective', () => {
  it('removes a directive with its leading separator space', () => {
    const line = '☑ Task {.due: parse_datetime("2026-01-01 09:00")} {.resolved_at: parse_datetime("2026-01-01 10:00")}'
    expect(removeDirective(line, 'resolved_at')).toBe('☑ Task {.due: parse_datetime("2026-01-01 09:00")}')
  })

  it('is a no-op when the key is absent', () => {
    const line = '☑ Task {.due: parse_datetime("2026-01-01 09:00")}'
    expect(removeDirective(line, 'resolved_at')).toBe(line)
  })
})

describe('advanceCompletedOccurrence', () => {
  const AFTER =
    '☑ Water {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")} {.resolved_at: parse_datetime("2026-01-01 10:00")}'

  it('advances an after: line to resolved_at + interval once that time arrives', () => {
    const now = Date.UTC(2026, 0, 5, 0, 0, 0) // past nextDue = Jan 1 10:00 + 3d = Jan 4 10:00
    const r = advanceCompletedOccurrence(AFTER, now, 'UTC')!
    expect(r).not.toBeNull()
    expect(r.newLineText.startsWith('☐ ')).toBe(true)
    expect(r.newLineText).toContain('{.due: parse_datetime("2026-01-04 10:00:00")}')
    expect(r.newLineText).not.toContain('resolved_at')
    expect(r.anchorMs).toBe(Date.UTC(2026, 0, 1, 9, 0, 0)) // finished occurrence's due
    expect(r.dueIso).toBe('2026-01-01T09:00:00')
    expect(r.resolvedAtIso).toBe('2026-01-01T10:00:00')
  })

  it('advances at save even before the next occurrence is due', () => {
    const now = Date.UTC(2026, 0, 2, 0, 0, 0) // before Jan 4 10:00
    expect(advanceCompletedOccurrence(AFTER, now, 'UTC')).not.toBeNull()
  })

  it('advances a calendar (rrule) line to the next occurrence of the rule', () => {
    const line =
      '☑ Standup {recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-01 09:00")} {.resolved_at: parse_datetime("2026-01-01 09:30")}'
    const r = advanceCompletedOccurrence(line, Date.UTC(2026, 0, 3, 0, 0, 0), 'UTC')!
    expect(r.newLineText).toContain('{.due: parse_datetime("2026-01-02 09:00:00")}')
    expect(r.newLineText.startsWith('☐ ')).toBe(true)
    expect(r.anchorMs).toBe(Date.UTC(2026, 0, 1, 9, 0, 0))
  })

  it('returns null for a non-completed or non-recurring line', () => {
    expect(advanceCompletedOccurrence(AFTER.replace('☑', '☐'), Date.UTC(2026, 0, 5), 'UTC')).toBeNull()
    expect(
      advanceCompletedOccurrence('☑ File taxes {.due: parse_datetime("2026-01-01 09:00")}', Date.UTC(2026, 0, 5), 'UTC'),
    ).toBeNull()
  })

  it('returns null when a completed recurring line was never stamped (no resolved_at)', () => {
    const line = '☑ Water {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")}'
    expect(advanceCompletedOccurrence(line, Date.UTC(2030, 0, 1), 'UTC')).toBeNull()
  })
})
