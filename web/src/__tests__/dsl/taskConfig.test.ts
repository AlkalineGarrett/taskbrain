import { executeDirective } from '@/dsl/directives/DirectiveExecutor'
import { setProperty } from '@/dsl/runtime/NotePropertyHandler'
import { describe, it, expect } from 'vitest'
import { extractTaskConfig, extractAttrs, taskAttributeDisplayError } from '../../dsl/taskConfig'
import { AttentionLevel } from '../../data/AttentionLevel'
import type { DateVal, DateTimeVal, DayTimeOffsetVal, StringVal } from '../../dsl/runtime/DslValue'

/**
 * Parity companion: app/src/test/java/org/alkaline/taskbrain/dsl/TaskConfigExtractorTest.kt
 * asserts the SAME lines produce the SAME recurrence/stages/attrs/glyph. The nine worked
 * examples are the DSL spec's feature matrix.
 */
describe('extractTaskConfig', () => {
  it('① deadline, no nag — a bare .due has no explicit escalation stages', () => {
    const c = extractTaskConfig('☐ File taxes {.due: parse_datetime("2026-04-15 17:00")}')
    expect(c.glyph).toBe('☐')
    expect(c.recurrence).toEqual({ kind: 'none' })
    expect(c.stages).toEqual([])
    expect(c.attrs.due?.kind).toBe('DateTimeVal')
    expect((c.attrs.due as DateTimeVal).value).toBe('2026-04-15T17:00:00')
  })

  it('② one-shot alarm — escalate(alarm:"0") = a single at-due stage, no recur', () => {
    const c = extractTaskConfig('☐ Call dentist {escalate(alarm: "0")} {.due: parse_datetime("2026-09-05 09:00")}')
    expect(c.recurrence).toEqual({ kind: 'none' })
    expect(c.stages).toEqual([{ level: AttentionLevel.DeviceAlarm, offsetMs: 0 }])
  })

  it('③ daily reminder — rrule + a top_n stage 2 fixed hours before due', () => {
    const c = extractTaskConfig('☐ Take vitamins {recur("FREQ=DAILY")} {escalate(top_n: "-2h")} {.due: parse_datetime("2026-01-01 08:00")}')
    expect(c.recurrence).toEqual({ kind: 'rrule', rule: 'FREQ=DAILY' })
    expect(c.stages).toEqual([{ level: AttentionLevel.DeviceTopN, offsetMs: -2 * 3_600_000 }])
  })

  it('⑤ deferred plain task — .start is an absolute date, no recur/escalate', () => {
    const c = extractTaskConfig('☐ Start tax prep {.start: parse_date("2026-03-01")}')
    expect(c.recurrence).toEqual({ kind: 'none' })
    expect(c.stages).toEqual([])
    expect(c.attrs.start?.kind).toBe('DateVal')
    expect((c.attrs.start as DateVal).value).toBe('2026-03-01')
  })

  it('⑨ after-completion recurrence — recur(after:"3d") folds to a 3-day interval', () => {
    const c = extractTaskConfig('☐ Water plants {recur(after: "3d")} {escalate(top_n: "-2h")} {.due: parse_datetime("2026-01-01 09:00")}')
    expect(c.recurrence).toEqual({ kind: 'afterCompletion', intervalMs: 3 * 86_400_000 })
    expect(c.stages).toEqual([{ level: AttentionLevel.DeviceTopN, offsetMs: -2 * 3_600_000 }])
  })

  it('⑧ weekday alarm surfaced 2 days early — every layer at once', () => {
    const c = extractTaskConfig(
      '☐ Standup prep {recur("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR")} {escalate(bleed: "-30m", alarm: "0")} {.start: parse_day_time_offset("-2d")} {.due: parse_datetime("2026-01-05 09:00")}',
    )
    expect(c.recurrence).toEqual({ kind: 'rrule', rule: 'FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR' })
    expect(c.stages).toEqual([
      { level: AttentionLevel.DeviceBleed, offsetMs: -30 * 60_000 },
      { level: AttentionLevel.DeviceAlarm, offsetMs: 0 },
    ])
    expect(c.attrs.start?.kind).toBe('DayTimeOffsetVal')
    const off = c.attrs.start as DayTimeOffsetVal
    expect(off.days).toBe(-2)
    expect(off.timeMs).toBe(0)
  })

  it('prominence override is captured as a raw string value', () => {
    const c = extractTaskConfig('☐ Dim me {.prominence: "hidden"}')
    expect(c.attrs.prominence?.kind).toBe('StringVal')
    expect((c.attrs.prominence as StringVal).value).toBe('hidden')
  })

  it('plain text with no directives → all defaults, no glyph', () => {
    const c = extractTaskConfig('just a normal line')
    expect(c.glyph).toBeNull()
    expect(c.recurrence).toEqual({ kind: 'none' })
    expect(c.stages).toEqual([])
    expect(c.attrs).toEqual({ due: null, start: null, prominence: null, resolvedAt: null, canceledAt: null, reactivatedAt: null })
  })

  it('ignores unrelated / malformed directives without throwing', () => {
    const c = extractTaskConfig('☑ Done {some_unknown_thing(} {recur("FREQ=DAILY")}')
    expect(c.glyph).toBe('☑')
    expect(c.recurrence).toEqual({ kind: 'rrule', rule: 'FREQ=DAILY' })
  })
})

describe('extractAttrs (the derived NoteBranch.attrs bag)', () => {
  it('flattens .due to a sortable ISO string', () => {
    expect(extractAttrs('☐ File taxes {.due: parse_datetime("2026-04-15 17:00")}')).toEqual({
      due: '2026-04-15T17:00:00',
    })
  })

  it('flattens an absolute .start (date) and a due-relative .start (offset display form)', () => {
    expect(extractAttrs('☐ x {.start: parse_date("2026-03-01")}')).toEqual({ start: '2026-03-01' })
    expect(extractAttrs('☐ x {.start: parse_day_time_offset("-2d")}')).toEqual({ start: '-2d' })
  })

  it('carries prominence + resolved_at, and all four together', () => {
    expect(extractAttrs('☐ x {.prominence: "hidden"}')).toEqual({ prominence: 'hidden' })
    expect(
      extractAttrs(
        '☐ Standup {recur("FREQ=DAILY")} {escalate(alarm: "0")} {.start: parse_day_time_offset("-2d")} {.due: parse_datetime("2026-01-05 09:00")} {.prominence: "hidden"}',
      ),
    ).toEqual({ start: '-2d', due: '2026-01-05T09:00:00', prominence: 'hidden' })
  })

  it('is empty for a line with no task attributes (recur/escalate are NOT in the bag)', () => {
    expect(extractAttrs('just a normal line')).toEqual({})
    expect(extractAttrs('☐ Take vitamins {recur("FREQ=DAILY")} {escalate(top_n: "-2h")}')).toEqual({})
  })

  it('recognizes .canceled_at (cancellation audit record) and flattens it', () => {
    const c = extractTaskConfig('⊘ Abandoned {.canceled_at: parse_datetime("2026-04-15 17:00")}')
    expect((c.attrs.canceledAt as DateTimeVal | null)?.value).toBe('2026-04-15T17:00:00')
    expect(extractAttrs('⊘ Abandoned {.canceled_at: parse_datetime("2026-04-15 17:00")}')).toEqual({
      canceled_at: '2026-04-15T17:00:00',
    })
  })
})

it('reactivation is an inert occurrence attribute that round-trips through the derived attrs', async () => {
  const value = { kind: 'DateTimeVal', value: '2026-01-02T12:00:00' } as const
  await expect(setProperty({} as never, 'reactivated_at', value, {} as never)).resolves.toBeUndefined()
  const text = '{.reactivated_at: parse_datetime("2026-01-02 12:00:00")}'
  expect(extractAttrs(text)).toEqual({ reactivated_at: '2026-01-02T12:00:00' })
})

// Parity: TaskConfigExtractorTest 'task attributes evaluate without a current note'.
it('task attributes evaluate without a current note (a completed occurrence row has none)', () => {
  for (const key of ['due', 'resolved_at', 'canceled_at', 'start', 'prominence', 'reactivated_at']) {
    expect(executeDirective(`{.${key}: parse_datetime("2026-01-02 12:00")}`, [], null).error).toBeNull()
  }
  // Other note access still needs the note.
  expect(executeDirective('{.name}', [], null).error).toMatch(/No current note/)
})

describe('scheduling attribute diagnostics (exact text, parity with Android)', () => {
  const error = (directive: string, line = `☐ Task ${directive}`) => taskAttributeDisplayError(directive, line)
  it('names the accepted values for each unusable attribute', () => {
    expect(error('{.start: "tomorrow"}')).toBe('Unrecognized start: use a date or datetime, or a due-relative day/time offset.')
    expect(error('{.due: "soon"}')).toBe('Unrecognized due: use a date or datetime.')
    expect(error('{.prominence: "unknown"}')).toBe('Unrecognized prominence: use "hidden", "dimmed", or "normal".')
    expect(error('{.start: parse_day_time_offset("-1d")}')).toBe('relative .start also needs .due to be set')
  })
  it('accepts a relative start once the line has a due', () => {
    expect(error('{.start: parse_day_time_offset("-1d")}', '☐ Task {.due: parse_date("2026-01-02")} {.start: parse_day_time_offset("-1d")}')).toBeNull()
    expect(error('{.prominence: "dimmed"}')).toBeNull()
  })
})

// The task glyph follows the one line-prefix convention (depth tabs, glyph, space), the same
// one the editor, completed-line hiding and hopper use; a glyph without its space, or after
// spaces, is plain text.
describe('task glyph detection matches the line-prefix convention', () => {
  it.each([
    ['☑ done', '☑'], ['\t\t⊘ x', '⊘'], ['▣ y', '▣'], ['☐ z', '☐'],
    ['☑done', null], ['  ☑ x', null], ['• bullet', null], ['plain', null],
  ])('%j → %j', (text, glyph) => {
    expect(extractTaskConfig(text).glyph).toBe(glyph)
    expect(extractTaskConfig(text + ' {.due: parse_date("2026-12-10")}').glyph).toBe(glyph)
  })
})
