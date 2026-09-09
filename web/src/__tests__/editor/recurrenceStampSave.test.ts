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
    const { controller, state } = controllerWith('⊘ Abandoned {recur(after: "3d")}')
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

  it('prepareForSave runs the stamp (uses the device clock/zone)', () => {
    const { controller, state } = controllerWith('☑ Water plants {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")}')
    controller.prepareForSave()
    expect(state.lines[0]!.text).toContain('{.resolved_at:')
  })
})

describe('reconcileOnLoad', () => {
  const STAMPED =
    '☑ Water {recur(after: "3d")} {.due: parse_datetime("2026-01-01 09:00")} {.resolved_at: parse_datetime("2026-01-01 10:00")}'

  it('advances a due occurrence, resets the line, and returns its branchId + rollover', () => {
    const { controller, state } = controllerWith(STAMPED)
    const rollovers = controller.reconcileOnLoad(Date.UTC(2026, 0, 5), 'UTC') // past nextDue Jan 4 10:00
    expect(rollovers).toHaveLength(1)
    const [branchId, rollover] = rollovers[0]!
    expect(branchId).toBe('seed0')
    expect(rollover.anchorMs).toBe(Date.UTC(2026, 0, 1, 9, 0))
    expect(state.lines[0]!.text.startsWith('☐ ')).toBe(true)
    expect(state.lines[0]!.text).toContain('{.due: parse_datetime("2026-01-04 10:00:00")}')
    expect(state.lines[0]!.text).not.toContain('resolved_at')
  })

  it('returns nothing and leaves lines untouched when nothing is due', () => {
    const { controller, state } = controllerWith(STAMPED)
    const before = state.lines[0]!.text
    expect(controller.reconcileOnLoad(Date.UTC(2026, 0, 2), 'UTC')).toHaveLength(0) // before Jan 4
    expect(state.lines[0]!.text).toBe(before)
  })

  it('is idempotent — a second reconcile after advancing does nothing', () => {
    const { controller } = controllerWith(STAMPED)
    controller.reconcileOnLoad(Date.UTC(2026, 0, 5), 'UTC')
    expect(controller.reconcileOnLoad(Date.UTC(2026, 0, 6), 'UTC')).toHaveLength(0)
  })

  it('skips a line with no branchId (history is keyed by branchId)', () => {
    const { controller, state } = controllerWith(STAMPED)
    state.lines[0]!.branchIds = []
    expect(controller.reconcileOnLoad(Date.UTC(2026, 0, 5), 'UTC')).toHaveLength(0)
  })
})

describe('live recurring completion', () => {
  it('starts the countdown on check without saving, preserving identity through rollover', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1m")}')
    controller.toggleCheckboxOnLine('seed0', 0, 'UTC')
    expect(state.lines[0]!.text).toContain('1970-01-01 00:00:00')
    expect(controller.reconcileOnLoad(59_999, 'UTC')).toHaveLength(0)
    expect(controller.reconcileOnLoad(60_000, 'UTC')).toHaveLength(1)
    expect(state.lines[0]!.text.startsWith('☐ Ping')).toBe(true)
    expect(state.lines[0]!.branchIds).toEqual(['seed0'])
  })

  it('rechecking restarts the interval at the new completion time', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1m")}')
    controller.toggleCheckboxOnLine('seed0', 0, 'UTC')
    controller.toggleCheckboxOnLine('seed0', 10_000, 'UTC')
    controller.toggleCheckboxOnLine('seed0', 30_000, 'UTC')
    expect(controller.reconcileOnLoad(60_000, 'UTC')).toHaveLength(0)
    expect(controller.reconcileOnLoad(90_000, 'UTC')).toHaveLength(1)
    expect(state.lines[0]!.branchIds).toEqual(['seed0'])
  })
})
