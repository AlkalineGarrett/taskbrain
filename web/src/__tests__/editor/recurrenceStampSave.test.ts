import { compileTaskAttention, taskBand, VisibilityBand } from '@/dsl/taskAttention'
import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'

/**
 * Parity companion: app/src/test/java/org/alkaline/taskbrain/ui/currentnote/RecurrenceStampSaveTest.kt.
 * Verifies prepareForSave's recurring-task completion stamp — the WIRING; the
 * pure transform is pinned in recurrenceBookkeeping.test.ts. epoch 0 / UTC = "1970-01-01 00:00:00".
 */
function controllerWith(...texts: string[]): { controller: EditorController; state: EditorState } {
  const state = new EditorState()
  state.lines = texts.map((t, i) => {
    const l = new LineState(t)
    l.branchIds = [`seed${i}`]
    return l
  })
  state.focusedLineIndex = 0
  return { controller: new EditorController(state), state }
}

describe('stampResolutionOnClosedLines (prepareForSave wiring)', () => {
  it('stamps a completed recurring line at save time', () => {
    const { controller, state } = controllerWith('☑ Water plants {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")}')
    const changed = controller.stampResolutionOnClosedLines(0, 'UTC')
    expect(changed).toBe(true)
    expect(state.lines[0]!.text).toContain('{.resolved_at: parse_datetime("1970-01-01 00:00:00")}')
    expect(state.lines[0]!.text).toContain('{.due: parse_datetime("2026-01-01 09:00")}') // due untouched
  })

  it('stamps completed lines (recurring or not) but leaves unchecked lines alone', () => {
    const { controller, state } = controllerWith(
      '☑ File taxes {.due: parse_datetime("2026-04-15 17:00")}', // non-recurring completed → audit stamp
      '☐ Water plants {recur(after: "3d")}', // recurring but unchecked → untouched
    )
    expect(controller.stampResolutionOnClosedLines(0, 'UTC')).toBe(true)
    expect(state.lines[0]!.text).toContain('{.resolved_at:')
    expect(state.lines[1]!.text).not.toContain('resolved_at')
  })

  it('stamps canceled_at on a cancelled line at save time', () => {
    const { controller, state } = controllerWith('⊘ Abandoned')
    expect(controller.stampResolutionOnClosedLines(0, 'UTC')).toBe(true)
    expect(state.lines[0]!.text).toContain('{.canceled_at:')
    expect(state.lines[0]!.text).not.toContain('resolved_at') // cancel is not completion
  })

  it('is idempotent across repeated saves', () => {
    const { controller, state } = controllerWith('☑ Water plants {recur(after: "3d")}')
    controller.stampResolutionOnClosedLines(0, 'UTC')
    const afterFirst = state.lines[0]!.text
    expect(controller.stampResolutionOnClosedLines(1000, 'UTC')).toBe(false) // already stamped → no-op
    expect(state.lines[0]!.text).toBe(afterFirst)
  })

  it('prepareForSave advances and retains a save-only history write', () => {
    const { controller, state } = controllerWith('☑ Water plants {recur(after: "3d")}')
    controller.prepareForSave(0, 'UTC')
    expect(state.lines[0]!.text).not.toContain('{.resolved_at:')
    expect(state.lines[0]!.text).toContain('1970-01-04')
    expect(state.historyChanges.get('seed0')?.entry.resolvedAt).toBe('1970-01-01T00:00:00')
  })

})

describe('save-only recurring completion', () => {
  it('check then uncheck before save leaves no timestamps or history', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1m")}')
    const before = state.text
    controller.toggleCheckboxOnLine('seed0')
    expect(state.text).not.toContain('.resolved_at')
    expect(controller.reconcileOnLoad(999999, 'UTC')).toEqual([])
    controller.toggleCheckboxOnLine('seed0')
    controller.prepareForSave(0, 'UTC')
    expect(state.text).toBe(before)
    expect(state.historyChanges.size).toBe(0)
  })
  it('save appends one occurrence, advances immediately, and retries idempotently', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1m")}')
    controller.toggleCheckboxOnLine('seed0')
    controller.prepareForSave(0, 'UTC')
    const after = state.text
    expect(after).toContain('1970-01-01 00:01:00')
    expect(after.startsWith('☐')).toBe(true)
    expect(state.toTrackedLines('seed0')[0]!.historyChange?.remove).toBe(false)
    controller.prepareForSave(30000, 'UTC')
    expect(state.text).toBe(after)
    expect(state.historyChanges.size).toBe(1)
  })
  it('reopening never advances a completed recurring task', () => {
    const { controller, state } = controllerWith('☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 10:00")} {.resolved_at: parse_datetime("2026-01-01 10:00")}')
    const before = state.text
    expect(controller.reconcileOnLoad(Date.UTC(2026, 8, 1), 'UTC')).toEqual([])
    expect(state.text).toBe(before)
  })
  it('a ghost toggle is reversible before save and pops only its occurrence on save', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 10:00")}')
    const entry = { branchId: 'seed0', anchorMs: Date.UTC(2026, 0, 2, 10), glyph: '☑',
      due: '2026-01-02T10:00:00', resolvedAt: '2026-01-02T11:00:00' }
    const before = state.text
    state.occurrenceReversals.set('seed0', entry)
    state.occurrenceReversals.delete('seed0')
    expect(state.text).toBe(before)
    expect(state.historyChanges.size).toBe(0)
    state.occurrenceReversals.set('seed0', entry)
    controller.prepareForSave(Date.UTC(2026, 0, 2, 12), 'UTC')
    expect(state.text).toContain('2026-01-02 10:00:00')
    expect(state.historyChanges.get('seed0')).toEqual({ entry, remove: true })
    expect(state.lines).toHaveLength(1)
  })
})

describe('restored occurrence attention', () => {
  it('reactivates an early completion without changing the authored start rule for the next occurrence', () => {
    const start = '{.start: parse_day_time_offset("-1h")}'
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 12:00")} ' + start)
    const now = Date.UTC(2026, 0, 1)
    state.occurrenceReversals.set('seed0', { branchId: 'seed0', anchorMs: Date.UTC(2026, 0, 2, 12), glyph: '☑', due: '2026-01-02T12:00:00', resolvedAt: '2026-01-01T00:00:00' })
    controller.prepareForSave(now, 'UTC')
    expect(state.text).toContain(start)
    expect(taskBand(compileTaskAttention(state.text, 'UTC'), now)).toBe(VisibilityBand.Active)
    controller.toggleCheckboxOnLine('seed0')
    controller.prepareForSave(now, 'UTC')
    expect(state.text).toContain(start)
    expect(state.text).not.toContain('reactivated_at')
    expect(taskBand(compileTaskAttention(state.text, 'UTC'), now)).toBe(VisibilityBand.Future)
  })
  it.each(['☑', '▣', '⊘'])('advances terminal recurring glyph %s only at save and records its glyph', glyph => {
    const { controller, state } = controllerWith(glyph + ' Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}')
    controller.prepareForSave(Date.UTC(2026, 0, 1), 'UTC')
    expect(state.text).toContain('2026-01-03 12:00:00')
    expect(state.text.startsWith('☐')).toBe(true)
    expect(state.historyChanges.get('seed0')?.entry.glyph).toBe(glyph)
  })
})

it('restores a date-only historical due as a valid date directive', () => {
  const { controller, state } = controllerWith('☐ Ping {recur(after: "1d")} {.due: parse_date("2026-01-03")}')
  state.occurrenceReversals.set('seed0', { branchId: 'seed0', anchorMs: Date.UTC(2026, 0, 2), glyph: '☑', due: '2026-01-02', resolvedAt: '2026-01-02T10:00:00' })
  controller.prepareForSave(Date.UTC(2026, 0, 2, 12), 'UTC')
  expect(state.text).toContain('{.due: parse_date("2026-01-02")}')
  expect(compileTaskAttention(state.text, 'UTC').anchorMs).toBe(Date.UTC(2026, 0, 2))
})
