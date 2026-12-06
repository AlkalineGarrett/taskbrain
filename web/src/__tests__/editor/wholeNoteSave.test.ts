import { describe, expect, it } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'
import { toTabIndentedTexts } from '../../editor/CompletedLineUtils'
import { CHECKBOX_CANCELLED } from '../../editor/LinePrefixes'

/**
 * Whole-note save: `prepareForSave` stamps closed lines, advances recurring occurrences,
 * cascades to implied descendants, and partitions every sibling group into bands — asserted
 * together on full notes. Parity: app/src/test/java/org/alkaline/taskbrain/ui/currentnote/WholeNoteSaveTest.kt.
 * Save times are 2026-01-01 10:00 UTC plus seconds per step.
 */
const ZONE = 'UTC'
const at = (seconds: number) => Date.UTC(2026, 0, 1, 10, 0, seconds)
const stamp = (seconds: number) => `2026-01-01 10:00:${String(seconds).padStart(2, '0')}`

let seq = 0
function editor(text: string) {
  const state = new EditorState()
  const lines = text.split('\n').map(t => new LineState(t))
  lines.forEach(l => { l.branchIds = [`b${seq++}`] })
  const parents = deriveParentsFromDepths(lines, lines.map(l => tabDepth(l.text)))
  lines.forEach((l, i) => { l.parentBranchId = parents[i]! })
  lines.forEach(l => l.updateFull(l.text.replace(/^\t+/, ''), 0))
  state.lines = lines
  state.focusedLineIndex = 0
  return { controller: new EditorController(state), state }
}
const text = (state: EditorState) => toTabIndentedTexts(state.lines).join('\n')
const id = (state: EditorState, prefix: string) =>
  state.lines.find(l => l.text.replace(/^. /, '').startsWith(prefix))!.effectiveId
function save(source: string, seconds: number): string {
  const { controller, state } = editor(source)
  controller.prepareForSave(at(seconds), ZONE)
  return text(state)
}

const lines = (...l: string[]) => l.join('\n')

describe('whole-note save', () => {
  it('partitions bands in a flat note and stamps closed lines', () => {
    const saved = save(lines(
      'Bands',
      '☐ Active A',
      '☐ Hidden A {.prominence: "hidden"}',
      '☐ Future soon {.due: parse_date("2099-10-01")}',
      '☑ Done A',
      '☐ Active B',
      '☐ Future far {.due: parse_date("2099-11-01")}',
      '☐ Hidden B {.prominence: "hidden"}',
      '⊘ Done B',
      '☐ Dim {.prominence: "dimmed"}',
      '☐ Future middle {.due: parse_date("2099-10-15")}',
    ), 0)
    expect(saved).toBe(lines(
      'Bands',
      '☐ Future far {.due: parse_date("2099-11-01")}',
      '☐ Future middle {.due: parse_date("2099-10-15")}',
      '☐ Future soon {.due: parse_date("2099-10-01")}',
      '☐ Active A',
      '☐ Active B',
      '☐ Dim {.prominence: "dimmed"}',
      '☐ Hidden A {.prominence: "hidden"}',
      '☐ Hidden B {.prominence: "hidden"}',
      `☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}`,
      `⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}`,
    ))

    // A newly hidden line leads HIDDEN; a line whose hidden override is removed trails ACTIVE.
    // Existing stamps are kept (stamping is idempotent).
    const hidden = save(saved.replace('☐ Active B', '☐ Active B {.prominence: "hidden"}'), 7)
    const unhidden = save(hidden.replace('☐ Hidden B {.prominence: "hidden"}', '☐ Hidden B'), 14)
    expect(unhidden).toBe(lines(
      'Bands',
      '☐ Future far {.due: parse_date("2099-11-01")}',
      '☐ Future middle {.due: parse_date("2099-10-15")}',
      '☐ Future soon {.due: parse_date("2099-10-01")}',
      '☐ Active A',
      '☐ Dim {.prominence: "dimmed"}',
      '☐ Hidden B',
      '☐ Active B {.prominence: "hidden"}',
      '☐ Hidden A {.prominence: "hidden"}',
      `☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}`,
      `⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}`,
    ))
  })

  it('sorts only within each sibling group and keeps children with their parents', () => {
    expect(save(lines(
      'Bands under parent',
      '☐ Parent',
      '\t☐ Active A',
      '\t☐ Hidden A {.prominence: "hidden"}',
      '\t\t☐ Hidden A child',
      '\t☐ Future soon {.due: parse_date("2099-10-01")}',
      '\t☑ Done A',
      '\t☐ Active B',
      '\t\t☐ Active B child',
      '\t☐ Future far {.due: parse_date("2099-11-01")}',
      '\t☐ Hidden B {.prominence: "hidden"}',
      '\t⊘ Done B',
      '\t☐ Dim {.prominence: "dimmed"}',
      '\t☐ Future middle {.due: parse_date("2099-10-15")}',
      '☐ Root sibling',
    ), 0)).toBe(lines(
      'Bands under parent',
      '☐ Parent',
      '\t☐ Future far {.due: parse_date("2099-11-01")}',
      '\t☐ Future middle {.due: parse_date("2099-10-15")}',
      '\t☐ Future soon {.due: parse_date("2099-10-01")}',
      '\t☐ Active A',
      '\t☐ Active B',
      '\t\t☐ Active B child',
      '\t☐ Dim {.prominence: "dimmed"}',
      '\t☐ Hidden A {.prominence: "hidden"}',
      '\t\t☐ Hidden A child',
      '\t☐ Hidden B {.prominence: "hidden"}',
      `\t☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}`,
      `\t⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}`,
      '☐ Root sibling',
    ))
  })

  it('never moves a line across a blank spacer', () => {
    expect(save(lines(
      'Bands with spacer',
      '☐ Active A',
      '☐ Future soon {.due: parse_date("2099-10-01")}',
      '☑ Done A',
      '',
      '☐ Active B',
      '☑ Done B',
      '☐ Future far {.due: parse_date("2099-11-01")}',
    ), 0)).toBe(lines(
      'Bands with spacer',
      '☐ Future soon {.due: parse_date("2099-10-01")}',
      '☐ Active A',
      `☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}`,
      '',
      '☐ Future far {.due: parse_date("2099-11-01")}',
      '☐ Active B',
      `☑ Done B {.resolved_at: parse_datetime("${stamp(0)}")}`,
    ))
  })

  it('places a newly hidden line, pasted lines, and a new child at save', () => {
    const first = save(lines(
      'Edit test',
      '☐ First active',
      '☐ Last active',
      '☐ Hidden parent {.prominence: "hidden"}',
      '\t☐ Hidden child',
      '\t☐ Child with error {1 + 1}',
      '☑ Done line',
    ), 0)
    const edited = save(first
      .replace('☐ First active', '☐ First active {.prominence: "hidden"}')
      .replace('\t☐ Hidden child', '\t☐ Hidden child\n\t☐ New child'), 7)
    expect(edited).toBe(lines(
      'Edit test',
      '☐ Last active',
      '☐ First active {.prominence: "hidden"}',
      '☐ Hidden parent {.prominence: "hidden"}',
      '\t☐ Hidden child',
      '\t☐ New child',
      '\t☐ Child with error {1 + 1}',
      `☑ Done line {.resolved_at: parse_datetime("${stamp(0)}")}`,
    ))
    const pasted = save(edited.replace('☐ Last active',
      '☐ Last active\n☐ Pasted hidden {.prominence: "hidden"}\n☐ Pasted future {.start: parse_datetime("2099-01-01 09:00")}\n☑ Pasted done'), 14)
    expect(pasted).toBe(lines(
      'Edit test',
      '☐ Pasted future {.start: parse_datetime("2099-01-01 09:00")}',
      '☐ Last active',
      '☐ Pasted hidden {.prominence: "hidden"}',
      '☐ First active {.prominence: "hidden"}',
      '☐ Hidden parent {.prominence: "hidden"}',
      '\t☐ Hidden child',
      '\t☐ New child',
      '\t☐ Child with error {1 + 1}',
      `☑ Pasted done {.resolved_at: parse_datetime("${stamp(14)}")}`,
      `☑ Done line {.resolved_at: parse_datetime("${stamp(0)}")}`,
    ))
  })

  // B2 ("tapping one box toggles a sibling"): the save-time sort used to move text and ids
  // between line objects, so anything holding a line object (a row's memoized click handler)
  // silently pointed at a different line after the save. Each object must stay its own line.
  it('keeps each line object bound to its own line through the save-time sort', () => {
    const { controller, state } = editor(lines('Note', '☐ Active', '☑ Done', '☐ Later'))
    const before = new Map(state.lines.map(l => [l.effectiveId, l]))
    controller.prepareForSave(at(0), ZONE)
    expect(state.lines.slice(0, 3).map(l => l.text)).toEqual(['Note', '☐ Active', '☐ Later'])
    for (const line of state.lines) expect(before.get(line.effectiveId)).toBe(line)
  })

  it('keeps a selection on the same text when a save reorders lines', () => {
    const { controller, state } = editor(lines('Note', '☑ Done', '☐ Keep me', '☐ Other'))
    const start = state.text.indexOf('Keep me')
    state.setSelection(start, start + 'Keep me'.length)
    controller.prepareForSave(at(0), ZONE)
    expect(state.getSelectedText()).toBe('Keep me')
  })

  describe('save-only completion', () => {
    const DAILY = '{recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-01 09:00")}'
    const fixture = lines(
      'Save-only test',
      '☐ Future one-shot {.start: parse_datetime("2099-01-01 09:00")}',
      '☐ One-shot',
      `☐ Daily ${DAILY}`,
      '☐ Parent',
      '\t☐ Child A',
      `\t☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}`,
      '☐ Cancel me',
      `☐ Daily cancel ${DAILY}`,
      `☐ Daily parent ${DAILY}`,
      `\t☐ Daily child ${DAILY}`,
    )
    const toggle = ['Future one-shot', 'One-shot', 'Daily {', 'Parent', 'Daily parent']

    it('changes only glyphs before save, and an unchecked round trip saves nothing', () => {
      const { controller, state } = editor(fixture)
      for (const name of toggle) controller.toggleCheckboxOnLine(id(state, name))
      expect(text(state)).toBe(lines(
        'Save-only test',
        '☑ Future one-shot {.start: parse_datetime("2099-01-01 09:00")}',
        '☑ One-shot',
        `☑ Daily ${DAILY}`,
        '☑ Parent',
        '\t▣ Child A',
        `\t☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}`,
        '☐ Cancel me',
        `☐ Daily cancel ${DAILY}`,
        `☑ Daily parent ${DAILY}`,
        `\t▣ Daily child ${DAILY}`,
      ))
      expect(state.historyChanges.size).toBe(0)

      for (const name of toggle) controller.toggleCheckboxOnLine(id(state, name))
      controller.prepareForSave(at(7), ZONE)
      expect(text(state)).toBe(fixture)
      expect(state.historyChanges.size).toBe(0)
    })

    it('stamps, advances, cascades and records each terminal glyph at save', () => {
      const { controller, state } = editor(fixture)
      for (const name of toggle) controller.toggleCheckboxOnLine(id(state, name))
      controller.setLineGlyph(id(state, 'Cancel me'), CHECKBOX_CANCELLED)
      controller.setLineGlyph(id(state, 'Daily cancel'), CHECKBOX_CANCELLED)
      controller.prepareForSave(at(14), ZONE)
      const next = '{recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-02 09:00:00")}'
      expect(text(state)).toBe(lines(
        'Save-only test',
        `☐ Daily ${next}`,
        `☐ Daily cancel ${next}`,
        `☐ Daily parent ${next}`,
        `\t☐ Daily child ${next}`,
        `☑ Future one-shot {.start: parse_datetime("2099-01-01 09:00")} {.resolved_at: parse_datetime("${stamp(14)}")}`,
        `☑ One-shot {.resolved_at: parse_datetime("${stamp(14)}")}`,
        `☑ Parent {.resolved_at: parse_datetime("${stamp(14)}")}`,
        '\t▣ Child A',
        `\t☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}`,
        `⊘ Cancel me {.canceled_at: parse_datetime("${stamp(14)}")}`,
      ))
      const recorded = Object.fromEntries([...state.historyChanges.values()].map(change => [
        state.lines.find(l => l.branchIds[0] === change.entry.branchId)!.text.slice(2).split(' {')[0],
        change.entry.glyph,
      ]))
      expect(recorded).toEqual({ 'Daily': '☑', 'Daily cancel': '⊘', 'Daily parent': '☑', 'Daily child': '▣' })
    })
  })
})
