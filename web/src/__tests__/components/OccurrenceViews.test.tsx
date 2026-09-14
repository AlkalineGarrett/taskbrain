import { fireEvent, render, screen } from '@testing-library/react'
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
    expect(screen.getByRole('checkbox')).toHaveTextContent('↺⊘')
    expect(screen.getByText(/Current prose/)).toBeInTheDocument()
    expect(screen.getByTitle('{.due: parse_datetime("2026-01-02 12:00:00")}')).toBeInTheDocument()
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
