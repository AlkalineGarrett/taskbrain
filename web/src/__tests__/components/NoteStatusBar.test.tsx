import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { NoteStatusBar, type NoteMenuActions } from '@/components/NoteStatusBar'
import { COPY_REFERENCE, NOTE_MENU } from '@/strings'

function defaultProps(menuOverrides: Partial<NoteMenuActions> = {}) {
  return {
    onSave: vi.fn(),
    onNewNote: vi.fn(),
    onUndo: vi.fn(),
    onRedo: vi.fn(),
    canUndo: false,
    canRedo: false,
    anyDirty: false,
    saveStatus: 'idle' as const,
    menu: {
      showCompleted: true,
      onToggleShowCompleted: vi.fn(),
      ...menuOverrides,
    },
  }
}

describe('NoteStatusBar — Copy reference menu item', () => {
  it('does not render the menu item when onCopyReference is not provided', () => {
    render(<NoteStatusBar {...defaultProps()} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    expect(screen.queryByText(COPY_REFERENCE)).toBeNull()
  })

  it('renders the menu item when onCopyReference is provided', () => {
    render(<NoteStatusBar {...defaultProps({ onCopyReference: vi.fn() })} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    expect(screen.getByText(COPY_REFERENCE)).toBeInTheDocument()
  })

  it('invokes onCopyReference and closes the menu when clicked', () => {
    const onCopyReference = vi.fn()
    render(<NoteStatusBar {...defaultProps({ onCopyReference })} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    fireEvent.click(screen.getByText(COPY_REFERENCE))
    expect(onCopyReference).toHaveBeenCalledTimes(1)
    expect(screen.queryByText(COPY_REFERENCE)).toBeNull()
  })
})

it('keeps band toggles in the note menu with current-state glyphs and closes after choosing one', () => {
  const onToggleBand = vi.fn()
  render(<NoteStatusBar {...defaultProps({ showFuture: false, showActive: true, showHidden: false, onToggleBand })} />)
  expect(screen.queryByText('Show future')).toBeNull()
  fireEvent.click(screen.getByTitle(NOTE_MENU))
  expect(screen.getByText('Show future').closest('button')).toHaveTextContent('☐')
  expect(screen.getByText('Show active').closest('button')).toHaveTextContent('☑')
  expect(screen.getByText('Show hidden').closest('button')).toHaveTextContent('☐')
  expect(screen.getByText('Show completed')).toBeInTheDocument()
  fireEvent.click(screen.getByText('Show future'))
  expect(onToggleBand).toHaveBeenCalledWith('Future')
  expect(screen.queryByText('Show active')).toBeNull()
})
