import { occurrenceViewEnd } from '@/editor/OccurrenceView'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { EditSession } from '@/editor/EditSession'
import { LineState } from '@/editor/LineState'
import { describe, expect, it } from 'vitest'
import { AttentionLevel as L } from '@/data/AttentionLevel'
import { levelAt, prominenceAt } from '@/data/AttentionSchedule'
import { compileTaskAttention, taskProminence, taskBand, taskMarker, VisibilityBand } from '@/dsl/taskAttention'
import { advanceCompletedOccurrence } from '@/dsl/recurrenceBookkeeping'
import { TaskActivationState, TaskBandOrderState } from '@/editor/TaskActivationState'
import { computeCompletedDisplay, sameInBandOrder, sortCompletedToBottomIndexed, toTabIndentedTexts } from '@/editor/CompletedLineUtils'
import { applyTaskAttention } from '@/editor/TaskAttentionDisplay'

describe('task prominence', () => {
  it('gates before start, then applies overrides without changing device escalation', () => {
    const stages = [{ level: L.DeviceAlarm, offsetMs: 0 }]
    expect(prominenceAt(99, 0, stages, 100, false, L.Normal)).toBe(L.Hidden)
    for (const override of [L.Hidden, L.Dimmed, L.Normal]) {
      expect(prominenceAt(100, 0, stages, 100, false, override)).toBe(override)
      expect(levelAt(100, 0, stages, 100, false)).toBe(L.DeviceAlarm)
    }
    expect(prominenceAt(100, 0, stages, null, false, null)).toBe(L.Normal)
    expect(prominenceAt(100, 0, stages, null, false, L.DeviceAlarm)).toBe(L.Normal)
    expect(levelAt(100, 0, stages, null, true)).toBe(L.Normal)
  })
  it('resolves date-only and datetime start boundaries in the local zone', () => {
    const start = Date.UTC(2026, 8, 9, 7)
    for (const value of ['parse_date("2026-09-09")', 'parse_datetime("2026-09-09 00:00:00")']) {
      const config = compileTaskAttention(`☐ Task {.start: ${value}}`, 'America/Los_Angeles')
      expect(config.startMs).toBe(start)
      expect(taskProminence(config, start - 1)).toBe(L.Hidden)
      expect(taskProminence(config, start)).toBe(L.Normal)
    }
  })
  it('distinguishes calendar days from elapsed hours across DST and follows due edits', () => {
    const compile = (offset: string, due = '2026-03-09 08:00:00') => compileTaskAttention(
      `☐ Task {.due: parse_datetime("${due}")} {.start: parse_day_time_offset("${offset}")}`, 'America/Los_Angeles')
    expect(compile('-1d').startMs).toBe(Date.UTC(2026, 2, 8, 15))
    expect(compile('-2d').startMs).toBe(Date.UTC(2026, 2, 7, 16))
    expect(compile('-48h').startMs).toBe(Date.UTC(2026, 2, 7, 15))
    expect(compile('-1d', '2026-03-10 08:00:00').startMs).toBe(Date.UTC(2026, 2, 9, 15))
  })
  it('leaves invalid or unanchored attributes visible', () => {
    for (const attr of ['.start: "tomorrow"', '.start: parse_day_time_offset("-1d")', '.prominence: "unknown"', '.prominence: "device_alarm"']) {
      expect(taskProminence(compileTaskAttention(`☐ Task {${attr}}`, 'UTC'), 0)).toBe(L.Normal)
    }
  })
  it('clears a manual prominence override on rollover while retaining the start rule and prose', () => {
    const text = '☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")} {.resolved_at: parse_datetime("2026-01-01 00:00:00")} {.prominence: "dimmed"} {.prominence: "hidden"} {.start: parse_day_time_offset("-10s")}'
    expect(advanceCompletedOccurrence(text, 'UTC')).not.toBeNull()
    const result = advanceCompletedOccurrence(text, 'UTC')!
    expect(result.newLineText).not.toContain('.prominence')
    expect(result.newLineText).toContain('.start:')
    expect(result.newLineText).toContain('☐ Ping')
    expect(taskProminence(compileTaskAttention(result.newLineText, 'UTC'), Date.UTC(2026, 0, 1, 0, 1))).toBe(L.Normal)
  })
})

describe('scheduled editor display', () => {
  const texts = ['Note {.prominence: "hidden"}', '☐ Parent {.start: parse_datetime("2026-01-01 00:01:00")}', '\t• Child', '☐ Dim {.prominence: "dimmed"}', '☑ Done']
  const configs = texts.map(t => compileTaskAttention(t, 'UTC'))
  const base = computeCompletedDisplay(new Set([4]), new Set(), texts, false)
  it('hides the subtree, preserves the title, dims an override, and releases exactly at the gate', () => {
    const before = applyTaskAttention(base, texts, configs, Date.UTC(2026, 0, 1), () => true)
    expect([...before.effectiveHidden]).toEqual([1, 2, 4])
    expect(before.fadedIndices.has(3)).toBe(true)
    expect(before.displayItems.some(i => i.type === 'placeholder' && i.scheduled)).toBe(true)
    expect([...applyTaskAttention(base, texts, configs, Date.UTC(2026, 0, 1, 0, 1), () => true).effectiveHidden]).toEqual([4])
  })
  it('reveals each explicitly requested band without modifying content', () => {
    const result = applyTaskAttention(base, texts, configs, Date.UTC(2026, 0, 1), () => false)
    expect([...result.effectiveHidden]).toEqual([])
    expect(texts[1]).toContain('.start:')
  })
  it('keeps completed/scheduled groups distinct and aligned with the gutter', () => {
    const lines = ['Note', '☑ Done', '☐ Hidden {.prominence: "hidden"}']
    const base = computeCompletedDisplay(new Set([1]), new Set(), lines, false)
    const result = applyTaskAttention(base, lines, lines.map(t => compileTaskAttention(t, 'UTC')), 0, () => true)
    expect(result.displayItems).toEqual([{ type: 'visible', realIndex: 0 }, {
      type: 'placeholder', count: 1, indentLevel: 0, startIndex: 1, endIndex: 1,
    }, { type: 'placeholder', count: 1, indentLevel: 0, startIndex: 2, endIndex: 2, scheduled: true,
    }])
  })
})

describe('visibility bands', () => {
  const now = Date.UTC(2026, 8, 13, 12)
  const cfg = (text: string) => compileTaskAttention(text, 'UTC')
  it('classifies default due-day curves, manual overrides, completion, and explicit starts', () => {
    expect(taskBand(cfg('☐ Later {.due: parse_date("2026-09-14")}'), now)).toBe(VisibilityBand.Future)
    expect(taskBand(cfg('☐ Today {.due: parse_datetime("2026-09-13 23:00")}'), now)).toBe(VisibilityBand.Active)
    expect(taskBand(cfg('☐ Hidden {.prominence: "hidden"}'), now)).toBe(VisibilityBand.Hidden)
    expect(taskBand(cfg('☐ Dim {.prominence: "dimmed"}'), now)).toBe(VisibilityBand.Active)
    expect(taskBand(cfg('☑ Done'), now)).toBe(VisibilityBand.Completed)
    expect(taskBand(cfg('☐ Gated {.start: parse_date("2026-09-14")} {.prominence: "normal"}'), now)).toBe(VisibilityBand.Future)
    expect(taskBand(cfg('☐ Early {.due: parse_date("2026-09-15")} {.start: parse_date("2026-09-12")}'), now)).toBe(VisibilityBand.Active)
    expect(taskBand(cfg('☐ Explicit {.due: parse_datetime("2026-09-15 12:00")} {escalate(alarm: "-3d")}'), now)).toBe(VisibilityBand.Active)
  })
  it('stably partitions ten interleaved items, with nearest future at the active boundary', () => {
    const texts = ['Note', '☐ A', '☑ C1', '☐ H1 {.prominence: "hidden"}',
      '☐ F1 {.due: parse_date("2026-09-14")}', '☐ B', '☐ F3 {.due: parse_date("2026-09-16")}',
      '⊘ C2', '☐ H2 {.prominence: "hidden"}', '☐ F2 {.due: parse_date("2026-09-15")}', '☐ C']
    expect(sortCompletedToBottomIndexed(texts, now, 'UTC')).toEqual([0, 6, 9, 4, 1, 5, 10, 3, 8, 2, 7])
    const newlyHidden = [...texts]; newlyHidden[1] += ' {.prominence: "hidden"}'
    const order = sortCompletedToBottomIndexed(newlyHidden, now, 'UTC')
    expect(order.indexOf(1)).toBeLessThan(order.indexOf(3))
    const sorted = sortCompletedToBottomIndexed(texts, now, 'UTC').map(i => texts[i]!)
    const unhidden = sorted.map(t => t.replace('H1 {.prominence: "hidden"}', 'H1'))
    const result = sortCompletedToBottomIndexed(unhidden, now, 'UTC').map(i => unhidden[i]!)
    expect(result.indexOf('☐ H1')).toBe(result.indexOf('☐ C') + 1)
  })
  it('keeps child bands local and preserves empty-line barriers', () => {
    const texts = ['Note', '☐ Parent', '\t☑ Done', '\t☐ Hidden {.prominence: "hidden"}',
      '\t☐ Active', '\t☐ Future {.due: parse_date("2026-09-14")}', '', '☐ Other']
    expect(sortCompletedToBottomIndexed(texts, now, 'UTC')).toEqual([0,1,5,4,3,2,6,7])
  })
  it('shows every band by default, with independent collapse and derived glyphs', () => {
    const texts = ['Note', '☐ Future {.due: parse_date("2026-09-14")}', '☐ Hidden {.prominence: "hidden"}']
    const configs = texts.map(cfg)
    const base = computeCompletedDisplay(new Set(), new Set(), texts, false)
    expect(applyTaskAttention(base, texts, configs, now, () => false).effectiveHidden.size).toBe(0)
    const collapsed = applyTaskAttention(base, texts, configs, now, () => true)
    expect(collapsed.displayItems).toHaveLength(3)
    expect(collapsed.displayItems[1]).toMatchObject({ future: true, count: 1 })
    expect(collapsed.displayItems[2]).toMatchObject({ scheduled: true, count: 1 })
    expect(taskMarker(configs[1]!, now)).toBe('⧖')
    expect(taskMarker(configs[1]!, now + 86400000)).toBe('')
    expect(taskMarker(cfg('☐ Repeat {recur(after: "1d")}'), now)).toBe('↺')
    expect(texts.some(t => /[↺⧖]/u.test(t))).toBe(false)
  })
  it('highlights only a clock-driven future to active transition for five seconds', () => {
    const state = new TaskActivationState()
    const configs = [cfg('☐ Future {.start: parse_datetime("2026-09-13 12:01")}')]
    expect(state.observe(['id'], configs, now).size).toBe(0)
    expect([...state.observe(['id'], configs, now + 60000)]).toEqual(['id'])
    expect(state.observe(['id'], configs, now + 65000).size).toBe(0)
    expect(state.observe(['id'], configs, now).size).toBe(0)
  })
})

it('reorders arrivals while preserving focus, clean baselines, and pending checkbox placement', () => {
  const now = Date.UTC(2026, 8, 13, 12)
  const state = new EditorState()
  state.lines = ['Note',
    '☐ Far {.due: parse_date("2026-09-16")} {.start: parse_datetime("2026-09-13 12:01")}',
    '☐ Near {.due: parse_date("2026-09-14")}', '☐ Active']
    .map((text, i) => new LineState(text, 0, ['id' + i]))
  state.lines.slice(1).forEach(line => { line.parentBranchId = 'id0' })
  state.markCurrentLinesSaved()
  const controller = new EditorController(state)
  const session = new EditSession('id0', state, controller)
  const tracker = new TaskBandOrderState()
  const reconcile = (time: number) => {
    const order = tracker.observe(state.lines.map(l => l.effectiveId), toTabIndentedTexts(state.lines),
      time, 'UTC', state.attentionSaveVersion)
    if (order) controller.applyBandDisplayOrder(order.map(i => state.lines[i]!.effectiveId), time, 'UTC')
  }
  controller.focusLine('id3')
  reconcile(now)
  expect(session.isDirty).toBe(false)
  reconcile(now + 60000)
  expect(state.lines.map(l => l.effectiveId)).toEqual(['id0','id2','id1','id3'])
  expect(state.focusedLineId).toBe('id3')
  expect(session.isDirty).toBe(false)
  controller.toggleCheckboxOnLine('id1')
  reconcile(now + 61000)
  expect(state.lines.map(l => l.effectiveId)).toEqual(['id0','id2','id1','id3'])
  expect(session.isDirty).toBe(true)
  controller.toggleCheckboxOnLine('id1')
  expect(session.isDirty).toBe(false)
})

it('history projection slots respect sibling boundaries and spacer barriers', () => {
  const texts = ['Title', '☐ Parent', '\t☐ Child', '\t• Peer', '☐ Root peer', '', '☐ Next section']
  expect(occurrenceViewEnd(texts, 1)).toBe(4)
  expect(occurrenceViewEnd(texts, 2)).toBe(3)
  expect(occurrenceViewEnd(texts, 6)).toBe(6)
})

describe('due curve and arrival edge cases', () => {
  const now = Date.UTC(2026, 8, 13, 12)
  const cfg = (text: string) => compileTaskAttention(text, 'UTC')
  it('treats a date-only due exactly like a datetime due at local midnight', () => {
    const dateOnly = cfg('☐ A {.due: parse_date("2026-09-14")}')
    const midnight = cfg('☐ B {.due: parse_datetime("2026-09-14 00:00")}')
    expect(dateOnly.anchorMs).toBe(midnight.anchorMs)
    expect(dateOnly.startMs).toBe(midnight.startMs)
    expect(taskBand(dateOnly, now)).toBe(VisibilityBand.Future)
    expect(taskBand(midnight, now)).toBe(VisibilityBand.Future)
  })
  it('lets an explicit future start override a due today', () => {
    expect(taskBand(cfg('☐ A {.due: parse_date("2026-09-13")} {.start: parse_datetime("2026-09-13 13:00")}'), now)).toBe(VisibilityBand.Future)
  })
  it('lets an escalation curve hold back a task due later today', () => {
    const c = cfg('☐ A {.due: parse_datetime("2026-09-13 12:30")} {escalate(top_n: "-10m")}')
    expect(taskBand(c, now)).toBe(VisibilityBand.Future)
    expect(taskBand(c, now + 20 * 60_000)).toBe(VisibilityBand.Active)
    // Without the curve, the default due-day reveal (local midnight) makes it active now.
    expect(taskBand(cfg('☐ A {.due: parse_datetime("2026-09-13 12:30")}'), now)).toBe(VisibilityBand.Active)
  })
  it('highlights an arrival on open only when the start passed after the last save', () => {
    const configs = [cfg('☐ Future {.start: parse_datetime("2026-09-13 11:59")}')]
    expect([...new TaskActivationState().observe(['id'], configs, now, now - 5 * 60_000)]).toEqual(['id'])
    expect(new TaskActivationState().observe(['id'], configs, now, now - 30_000).size).toBe(0)
    expect(new TaskActivationState().observe(['id'], configs, now, null).size).toBe(0)
  })
})

it('moves a visible sibling up past a collapsed HIDDEN group as one unit', () => {
  const texts = ['Edit test', '☐ First active', '☐ Last active', '☐ Hidden parent {.prominence: "hidden"}', '\t☐ Hidden child', '\t☐ Child with error {1 + 1}', '☑ Done line']
  const state = new EditorState()
  state.lines = texts.map((t, i) => { const l = new LineState(t.replace(/^\t+/, '')); l.branchIds = [`m${i}`]; return l })
  state.lines.forEach((l, i) => { l.parentBranchId = i === 0 ? null : texts[i]!.startsWith('\t') ? 'm3' : 'm0' })
  const controller = new EditorController(state)
  controller.hiddenIndices = new Set([3, 4, 5])
  state.scheduledHiddenLineIds = new Set(['m3', 'm4', 'm5'])
  state.focusedLineIndex = 6
  expect(controller.moveUp()).toBe(true)
  expect(toTabIndentedTexts(state.lines)).toEqual(['Edit test', '☐ First active', '☐ Last active', '☑ Done line', '☐ Hidden parent {.prominence: "hidden"}', '\t☐ Hidden child', '\t☐ Child with error {1 + 1}'])
})

describe('sameInBandOrder', () => {
  const now = Date.UTC(2026, 8, 13, 12)
  const stored = ['Work', '☐ A', '⊘ B', '☐ C']
  it('treats a band display reorder as the same content', () => {
    expect(sameInBandOrder(stored, ['Work', '☐ A', '☐ C', '⊘ B'], now, 'UTC')).toBe(true)
  })
  it('still detects real changes', () => {
    expect(sameInBandOrder(stored, ['Work', '☐ A', '☐ C edited', '⊘ B'], now, 'UTC')).toBe(false)
    expect(sameInBandOrder(stored, ['Work', '☐ C', '⊘ B', '☐ A'], now, 'UTC')).toBe(false) // reorder within ACTIVE
    expect(sameInBandOrder(stored, ['Work', '☐ A', '☐ C'], now, 'UTC')).toBe(false)
    expect(sameInBandOrder(stored, ['Work', '☐ A', '\t⊘ B', '☐ C'], now, 'UTC')).toBe(false) // depth change
  })
})

it('applies a live band reorder by line id, and skips it if the lines changed since it was computed', () => {
  const state = new EditorState()
  state.lines = ['Note', '☐ A', '☐ B'].map((t, i) => { const l = new LineState(t); l.branchIds = [`o${i}`]; l.parentBranchId = i ? 'o0' : null; return l })
  const controller = new EditorController(state)
  const idOrder = ['o0', 'o2', 'o1'] // computed for [Note, A, B]
  // A line is inserted before the reorder lands: the order no longer describes these lines.
  const inserted = new LineState('☐ New'); inserted.branchIds = ['o3']; inserted.parentBranchId = 'o0'
  state.lines = [...state.lines, inserted]
  controller.applyBandDisplayOrder(idOrder, 0, 'UTC')
  expect(state.lines.map(l => l.text)).toEqual(['Note', '☐ A', '☐ B', '☐ New'])
  // With matching lines it applies by id.
  state.lines = state.lines.slice(0, 3)
  controller.applyBandDisplayOrder(idOrder, 0, 'UTC')
  expect(state.lines.map(l => l.text)).toEqual(['Note', '☐ B', '☐ A'])
})
