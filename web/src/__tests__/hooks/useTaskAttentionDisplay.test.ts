import { displaySettingsStore } from '@/data/DisplaySettingsStore'
import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useTaskAttentionDisplay } from '@/hooks/useTaskAttentionDisplay'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { useCompletedLineDisplay } from '@/hooks/useCompletedLineDisplay'
import { LineState } from '@/editor/LineState'
import { noteStore } from '@/data/NoteStore'
import { computeCompletedDisplay } from '@/editor/CompletedLineUtils'

let settings: Record<string, 'collapsed' | 'expanded'>
beforeEach(() => {
  settings = {}
  vi.spyOn(noteStore, 'getBranch').mockReturnValue({ showCompleted: true } as never)
  vi.spyOn(displaySettingsStore, 'seed').mockResolvedValue()
  vi.spyOn(displaySettingsStore, 'resolve').mockImplementation((_context, ancestors, band) => settings[`${ancestors[0]}/${band}`] ?? (band === 'completed' ? 'expanded' : 'collapsed'))
  vi.spyOn(displaySettingsStore, 'set').mockImplementation(async (_context, parent, band, value) => { settings[`${parent}/${band}`] = value })
})
afterEach(() => vi.restoreAllMocks())

describe('live task prominence', () => {
  const start = new Date(2026, 0, 1).getTime()
  beforeEach(() => { vi.useFakeTimers(); vi.setSystemTime(start) })
  afterEach(() => vi.useRealTimers())
  function fixture() {
    const lines = [new LineState('Note', 0, ['root']), new LineState('☐ Task {.start: parse_datetime("2026-01-01 00:01:00")}', 0, ['task'])]
    const state = new EditorState()
    state.parentId = 'root'
    state.lines = lines
    state.markCurrentLinesSaved()
    state.parentId = 'root'
    state.parentId = state.lines[0]!.effectiveId
  const controller = new EditorController(state)
    const hook = renderHook(() => {
      const texts = lines.map(l => l.text)
      return useTaskAttentionDisplay(computeCompletedDisplay(new Set(), new Set(), texts, false), lines, texts, false, controller)
    })
    return { ...hook, lines }
  }
  it('releases without navigation and observes backward clock changes on resume', () => {
    const { result, unmount } = fixture()
    expect(result.current.effectiveHidden.has(1)).toBe(true)
    act(() => vi.advanceTimersByTime(60_000))
    expect(result.current.effectiveHidden.has(1)).toBe(false)
    act(() => { vi.setSystemTime(start); window.dispatchEvent(new Event('focus')) })
    expect(result.current.effectiveHidden.has(1)).toBe(true)
    unmount()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('catches up when suspended, rearms after edits, and reveals without a content write', () => {
    const { result, lines, rerender } = fixture()
    const original = lines[1]!.text
    act(() => result.current.expandBand(1, 1)); rerender()
    expect(result.current.effectiveHidden.has(1)).toBe(false)
    expect(lines[1]!.text).toBe(original)
    lines[1]!.text = original.replace('00:01:00', '00:02:00')
    rerender()
    expect(result.current.effectiveHidden.has(1)).toBe(false)
    act(() => { vi.setSystemTime(start + 120_000); document.dispatchEvent(new Event('visibilitychange')) })
    expect(result.current.effectiveHidden.has(1)).toBe(false)
  })
  it('keeps edited placement stable until save', () => {
    const state = new EditorState()
    state.lines = [new LineState('Note', 0, ['root']), new LineState('☐ Task', 0, ['task'])]
    state.lines[1]!.parentBranchId = 'root'
    state.markCurrentLinesSaved()
    state.parentId = state.lines[0]!.effectiveId
  const controller = new EditorController(state)
    controller.focusLine('task')
    const { rerender } = renderHook(() => useCompletedLineDisplay(state, controller))
    expect(state.focusedLineIndex).toBe(1)
    state.lines[1]!.text = '☐ Task {.start: parse_datetime("2026-01-01 00:01:00")}'
    rerender()
    expect(controller.hiddenIndices.has(1)).toBe(false)
    expect(state.focusedLineIndex).toBe(1)
    act(() => controller.focusLine('root'))
    rerender()
    expect(controller.hiddenIndices.has(1)).toBe(false)
    act(() => state.markCurrentLinesSaved())
    rerender()
    expect(controller.hiddenIndices.has(1)).toBe(true)
    act(() => vi.advanceTimersByTime(60_000))
    expect(controller.hiddenIndices.has(1)).toBe(false)
  })

})

it('pasting hidden lines keeps them visible across focus changes until save', () => {
  const state = new EditorState()
  state.lines = [new LineState('Note', 0, ['root']), new LineState('', 0, ['empty'])]
  state.lines[1]!.parentBranchId = 'root'
  state.markCurrentLinesSaved()
  state.parentId = state.lines[0]!.effectiveId
  const controller = new EditorController(state)
  controller.focusLine('empty')
  const { result, rerender } = renderHook(() => useCompletedLineDisplay(state, controller))
  act(() => controller.paste('☐ Deferred {.prominence: "hidden"}\n☐ Another {.prominence: "hidden"}'))
  rerender()
  expect(controller.hiddenIndices.size).toBe(0)
  act(() => controller.focusLine('root'))
  rerender()
  expect(controller.hiddenIndices.size).toBe(0)
  act(() => state.markCurrentLinesSaved())
  rerender()
  expect(controller.hiddenIndices.size).toBe(2)
  act(() => result.current.expandBand(1, 2)); rerender()
  expect(controller.hiddenIndices.size).toBe(0)
  act(() => result.current.collapseBand(1)); rerender()
  expect(controller.hiddenIndices.size).toBe(2)
})

it('moves within the active band after loading an interleaved note', () => {
  const state = new EditorState()
  state.lines = ['Note','☐ 1','☐ 2','☐ Deferred {.prominence: "hidden"}','☐ Visible sibling','☑ Completed']
    .map((text,i) => new LineState(text, 0, ['id'+i]))
  state.lines.slice(1).forEach(line => { line.parentBranchId = 'id0' })
  state.markCurrentLinesSaved()
  state.parentId = state.lines[0]!.effectiveId
  const controller = new EditorController(state)
  renderHook(() => useCompletedLineDisplay(state, controller))
  controller.focusLine('id4')
  controller.moveUp()
  expect(state.lines.map(l => l.effectiveId)).toEqual(['id0','id1','id4','id2','id3','id5'])
})

it('Enter in a revealed child keeps the new sibling visible and dimmed', () => {
  const state = new EditorState()
  state.lines = ['Note','☐ Parent {.prominence: "hidden"}','☐ Child'].map((t,i) => new LineState(t, t.length, ['id'+i]))
  state.lines[1]!.parentBranchId = 'id0'
  state.lines[2]!.parentBranchId = 'id1'
  state.markCurrentLinesSaved()
  state.parentId = state.lines[0]!.effectiveId
  const controller = new EditorController(state)
  const { result, rerender } = renderHook(() => useCompletedLineDisplay(state, controller))
  act(() => result.current.expandBand(1, 2)); rerender()
  act(() => { controller.setCursor('id2', state.lines[2]!.text.length); controller.splitLine('id2') })
  rerender()
  expect(state.lines).toHaveLength(4)
  expect(state.lines[3]!.parentBranchId).toBe('id1')
  expect(controller.hiddenIndices.size).toBe(0)
  expect(result.current.fadedIndices.has(2)).toBe(true)
  expect(result.current.fadedIndices.has(3)).toBe(true)
})

it('keeps unsaved placement stable when an embedded display remounts', () => {
  const state = new EditorState()
  state.initFromNoteLines([{ text: 'Title', branchIds: ['root'] }, { text: '☐ Draft', branchIds: ['task'], parentBranchId: 'root' }])
  const controller = new EditorController(state)
  const first = renderHook(() => useCompletedLineDisplay(state, controller))
  state.lines[1]!.text = '☐ Draft {.prominence: "hidden"}'
  first.rerender()
  expect(controller.hiddenIndices.size).toBe(0)
  first.unmount()
  const second = renderHook(() => useCompletedLineDisplay(state, controller))
  expect(controller.hiddenIndices.size).toBe(0)
  state.markCurrentLinesSaved()
  second.rerender()
  expect(controller.hiddenIndices.has(1)).toBe(true)
})
