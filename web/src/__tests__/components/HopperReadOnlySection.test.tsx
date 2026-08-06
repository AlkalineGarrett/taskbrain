import { describe, it, expect, vi } from 'vitest'
import { render, screen } from '@testing-library/react'
import { HopperReadOnlySection } from '@/components/ViewDirectiveRenderer'
import { note } from '../factories'

/**
 * Phase 7 Step 2: a synthesized (hopper) note renders READ-ONLY — plain,
 * non-editable lines (no textarea → no edits → no save that could clobber the
 * filtered-out siblings), the label, an "open backing note" affordance, and
 * "(nothing to do)" when there are no children.
 */
describe('HopperReadOnlySection', () => {
  it('renders the label + child lines as non-editable text (no textarea)', () => {
    const n = note({
      id: 'h1',
      text: 'Tasks\n☐ A\n\t☐ A1',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '\t☐ A1', branchId: 'a1', parentBranchId: 'a' },
      ],
      synthesized: true,
    })
    const { container } = render(<HopperReadOnlySection note={n} onOpenNote={() => {}} />)

    expect(screen.getByText('Tasks')).toBeTruthy()
    expect(screen.getByText('☐ A')).toBeTruthy()
    // Grandchild's leading tab is stripped for display (indent comes from padding).
    expect(screen.getByText('☐ A1')).toBeTruthy()
    // READ-ONLY: no editable inputs anywhere.
    expect(container.querySelector('textarea')).toBeNull()
    expect(container.querySelector('input')).toBeNull()
    expect(screen.queryByText('(nothing to do)')).toBeNull()
  })

  it('shows "(nothing to do)" for an empty hopper (label only)', () => {
    const n = note({
      id: 'h1',
      text: 'Work',
      lines: [{ content: 'Work', branchId: 'n1', parentBranchId: null }],
      synthesized: true,
    })
    render(<HopperReadOnlySection note={n} onOpenNote={() => {}} />)
    expect(screen.getByText('Work')).toBeTruthy() // label still shows (which context)
    expect(screen.getByText('(nothing to do)')).toBeTruthy()
  })

  it('exposes the open-backing-note affordance (the way to edit a read-only hopper)', () => {
    const onOpenNote = vi.fn()
    const n = note({ id: 'h1', text: 'Tasks\n☐ A', synthesized: true })
    render(<HopperReadOnlySection note={n} onOpenNote={onOpenNote} />)
    const openBtn = screen.getByLabelText('Open note')
    expect(openBtn).toBeTruthy()
  })
})
