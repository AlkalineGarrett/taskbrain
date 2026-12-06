import { compileTaskAttention, taskBand, VisibilityBand } from '@/dsl/taskAttention'
import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'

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
    expect(state.text).toContain('{.reactivated_at: parse_datetime("2026-01-02 12:00:00")}')
    expect(state.historyChanges.get('seed0')).toEqual({ entry, remove: true })
    expect(state.lines).toHaveLength(1)
  })
  it('a ghost unchecked then rechecked before save leaves the save a no-op', () => {
    const { controller, state } = controllerWith('☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 10:00")}')
    const entry = { branchId: 'seed0', anchorMs: Date.UTC(2026, 0, 2, 10), glyph: '☑',
      due: '2026-01-02T10:00:00', resolvedAt: '2026-01-02T11:00:00' }
    const before = state.text
    state.occurrenceReversals.set('seed0', entry)
    state.occurrenceReversals.delete('seed0')
    controller.prepareForSave(Date.UTC(2026, 0, 2, 12), 'UTC')
    expect(state.text).toBe(before)
    expect(state.historyChanges.size).toBe(0)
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
  // Standalone ▣ is excluded — it no longer advances on its own (see the parent-cascade test).
  it.each(['☑', '⊘'])('advances explicitly-closed recurring glyph %s only at save and records its glyph', glyph => {
    const { controller, state } = controllerWith(glyph + ' Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}')
    controller.prepareForSave(Date.UTC(2026, 0, 1), 'UTC')
    expect(state.text).toContain('2026-01-03 12:00:00')
    expect(state.text.startsWith('☐')).toBe(true)
    expect(state.historyChanges.get('seed0')?.entry.glyph).toBe(glyph)
  })
})

describe('parent advance cascades to implied descendants', () => {
  // Structure seeded from leading tabs (like CancelBulkLogic): line 0 is the note title
  // (non-task root); the recurring parent and standalone line are top-level; the two ▣
  // children are nested under the parent.
  function nestedController(...texts: string[]): { controller: EditorController; state: EditorState } {
    const state = new EditorState()
    const lines = texts.map((t) => new LineState(t))
    lines.forEach((l, i) => { l.branchIds = [`seed${i}`] })
    const parents = deriveParentsFromDepths(lines, lines.map((l) => tabDepth(l.text)))
    lines.forEach((l, i) => { l.parentBranchId = parents[i]! })
    lines.forEach((l) => l.updateFull(l.text.replace(/^\t+/, ''), 0))
    state.lines = lines
    state.focusedLineIndex = 0
    return { controller: new EditorController(state), state }
  }
  const byContent = (state: EditorState, needle: string): LineState =>
    state.lines.find((l) => l.text.includes(needle))!

  it('rolls recurring implied descendants, reverts non-recurring ones, and leaves a standalone implied line alone', () => {
    const { controller, state } = nestedController(
      'My note',
      '☑ Parent {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}',
      '\t▣ Recurring child {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}',
      '\t▣ Non-recurring child',
      '▣ Standalone {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}',
    )
    controller.prepareForSave(Date.UTC(2026, 0, 1), 'UTC')

    // Parent (☑ recurring) advanced.
    const parent = byContent(state, 'Parent')
    expect(parent.text.startsWith('☐')).toBe(true)
    expect(parent.text).toContain('2026-01-03 12:00:00')
    expect(state.historyChanges.get('seed1')?.entry.glyph).toBe('☑')

    // Recurring ▣ child advanced (→ ☐, due moved) and logged history.
    const recurChild = byContent(state, 'Recurring child')
    expect(recurChild.text.startsWith('☐')).toBe(true)
    expect(recurChild.text).toContain('2026-01-03 12:00:00')
    expect(recurChild.text).not.toContain('resolved_at')
    expect(state.historyChanges.get('seed2')?.entry.glyph).toBe('▣')

    // Non-recurring ▣ child reverted to ☐ (no history, no resolved_at).
    const nonRecurChild = byContent(state, 'Non-recurring child')
    expect(nonRecurChild.text.startsWith('☐')).toBe(true)
    expect(nonRecurChild.text).not.toContain('resolved_at')

    // Standalone recurring ▣ (no advancing parent) is left untouched.
    const standalone = byContent(state, 'Standalone')
    expect(standalone.text.startsWith('▣')).toBe(true)
    expect(standalone.text).toContain('2026-01-02 12:00')
    expect(standalone.text).not.toContain('resolved_at')
  })
})

it('restores a date-only historical due as a valid date directive', () => {
  const { controller, state } = controllerWith('☐ Ping {recur(after: "1d")} {.due: parse_date("2026-01-03")}')
  state.occurrenceReversals.set('seed0', { branchId: 'seed0', anchorMs: Date.UTC(2026, 0, 2), glyph: '☑', due: '2026-01-02', resolvedAt: '2026-01-02T10:00:00' })
  controller.prepareForSave(Date.UTC(2026, 0, 2, 12), 'UTC')
  expect(state.text).toContain('{.due: parse_date("2026-01-02")}')
  expect(compileTaskAttention(state.text, 'UTC').anchorMs).toBe(Date.UTC(2026, 0, 2))
})
