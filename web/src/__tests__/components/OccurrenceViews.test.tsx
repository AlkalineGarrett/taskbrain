import { act, fireEvent, render, screen } from '@testing-library/react'
import { noteStore } from '@/data/NoteStore'
import { note } from '../factories'
import { describe, expect, it } from 'vitest'
import { OccurrenceViews } from '@/components/OccurrenceViews'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'

function fixture() {
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'Title', branchIds: ['root'] },
    { text: '☐ Current prose {recur(after: "1d")} {.due: parse_datetime("2026-01-03 12:00")}', branchIds: ['task'] },
  ])
  const controller = new EditorController(state)
  const entry = { branchId: 'task', anchorMs: Date.UTC(2026, 0, 2, 12), glyph: '⊘', due: '2026-01-02T12:00:00', resolvedAt: '2026-01-02T13:00:00' }
  state.occurrenceEntries.set('task', entry)
  state.occurrenceSlots.set(1, ['task'])
  return { state, controller, entry }
}

describe('implicit occurrence views', () => {
  it('renders current prose with historical glyph and dates outside the host lines, and stages reversible checkbox drafts', () => {
    const { state, controller, entry } = fixture()
    const original = state.text
    const props = { controller, endIndex: 1, combinedSummary: null }
    const { rerender } = render(<OccurrenceViews {...props} />)
    expect(screen.getByRole('checkbox')).toHaveTextContent('⊘↺')
    expect(screen.getByText(/Current prose/)).toBeInTheDocument()
    expect(screen.getByTitle('{.due: parse_datetime("2026-01-02 12:00:00")}')).toBeInTheDocument()
    // The history dates render as task attributes, not as errors (the fixture's host isn't in the store).
    expect(document.body.textContent).not.toMatch(/Error/)
    fireEvent.click(screen.getByRole('checkbox'))
    rerender(<OccurrenceViews {...props} />)
    expect(screen.getByRole('checkbox')).toHaveAttribute('aria-checked', 'false')
    expect(state.occurrenceReversals.get('task')).toEqual(entry)
    expect(state.text).toBe(original)
    expect(state.lines).toHaveLength(2)
    fireEvent.click(screen.getByRole('checkbox'))
    expect(state.occurrenceReversals.size).toBe(0)
    expect(state.historyChanges.size).toBe(0)

    state.occurrenceEntries.set('task', { ...entry, glyph: '☑', due: '2026-01-01T12:00:00' })
    rerender(<OccurrenceViews {...props} />)
    expect(screen.getAllByRole('checkbox')).toHaveLength(1)
    expect(screen.getByTitle('{.due: parse_datetime("2026-01-01 12:00:00")}')).toBeInTheDocument()
    expect(state.lines).toHaveLength(2)
  })

  it('uses sticky collapse controls for a completed band containing only ghosts', () => {
    const { controller } = fixture()
    let collapsed = true
    controller.state.isBandCollapsed = () => collapsed
    controller.state.setBandCollapsed = (_index, value) => { collapsed = value }
    const view = () => <OccurrenceViews controller={controller} endIndex={1} combinedSummary={null} />
    const { rerender } = render(view())
    fireEvent.click(screen.getByRole('button', { name: 'Expand completed band' }))
    rerender(view())
    expect(screen.getByRole('checkbox')).toBeInTheDocument()
    expect(screen.queryByText('(1 completed)')).toBeNull()
    expect(screen.getByRole('button', { name: 'Collapse completed band' }).closest('[data-occurrence-branch-id]')).not.toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'Collapse completed band' }))
    controller.state.markCurrentLinesSaved()
    rerender(view())
    expect(screen.queryByRole('checkbox')).toBeNull()
    expect(screen.getByRole('button', { name: 'Expand completed band' })).toBeInTheDocument()
  })
})

it('renders child ghosts before parent ghosts and never shows a branch id for a ghost', () => {
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'Title', branchIds: ['rootId0'], parentBranchId: null },
    { text: '☐ Parent prose {recur(after: "1d")}', branchIds: ['parentBranch1'], parentBranchId: 'rootId0' },
    { text: '☐ Child prose {recur(after: "1d")}', branchIds: ['childBranch2'], parentBranchId: 'parentBranch1' },
  ])
  const controller = new EditorController(state)
  const entry = (branchId: string, glyph: string) => ({ branchId, anchorMs: Date.UTC(2026, 0, 2), glyph, due: '2026-01-02', resolvedAt: '2026-01-02T10:00:00' })
  state.occurrenceEntries.set('parentBranch1', entry('parentBranch1', '☑'))
  state.occurrenceEntries.set('childBranch2', entry('childBranch2', '▣'))
  state.occurrenceSlots.set(2, ['parentBranch1', 'childBranch2'])
  render(<OccurrenceViews controller={controller} endIndex={2} combinedSummary={null} />)
  expect(screen.getAllByRole('checkbox').map(c => c.textContent?.trim())).toEqual(['▣↺', '☑↺'])
  expect(screen.queryByText(/parentBranch1|childBranch2/)).toBeNull()
  // A completed occurrence isn't a document line: its gutter cell is drawn dashed, not as a line's box.
  for (const row of document.querySelectorAll('[data-occurrence-branch-id]')) {
    expect(row.querySelector('[class*="ghostGutter"]')).not.toBeNull()
  }
})

it('re-evaluates a ghost row against its host note once the store has it', () => {
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'Host title', branchIds: ['hostNote'] },
    { text: '☐ Ping {recur(after: "1d")} {.name}', branchIds: ['task'] },
  ])
  state.occurrenceEntries.set('task', { branchId: 'task', anchorMs: Date.UTC(2026, 0, 2), glyph: '☑', due: '2026-01-02', resolvedAt: '2026-01-02T10:00:00' })
  state.occurrenceSlots.set(1, ['task'])
  try {
    render(<OccurrenceViews controller={new EditorController(state)} endIndex={1} combinedSummary={null} />)
    // The store doesn't have the host yet (e.g. mid-reload): `{.}` has nothing to resolve.
    expect(document.body.textContent).toMatch(/No current note/)
    act(() => noteStore.addNote(note({ id: 'hostNote', text: 'Host title\nPing' })))
    expect(document.body.textContent).not.toMatch(/No current note/)
    expect(document.body.textContent).toMatch(/Host title/)
  } finally {
    noteStore.clearAccount()
  }
})
