import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { CommandBar, type NoteMenuActions } from '@/components/CommandBar'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { COPY_REFERENCE, NOTE_MENU } from '@/strings'

function makeController() {
  const state = new EditorState()
  state.initFromNoteLines([{ text: 'hello', noteIds: ['n1'] }])
  return new EditorController(state)
}

function defaultProps(menuOverrides: Partial<NoteMenuActions> = {}) {
  return {
    controller: makeController(),
    onSave: vi.fn(),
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

describe('CommandBar — Copy reference menu item', () => {
  it('does not render the menu item when onCopyReference is not provided', () => {
    render(<CommandBar {...defaultProps()} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    expect(screen.queryByText(COPY_REFERENCE)).toBeNull()
  })

  it('renders the menu item when onCopyReference is provided', () => {
    const onCopyReference = vi.fn()
    render(<CommandBar {...defaultProps({ onCopyReference })} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    expect(screen.getByText(COPY_REFERENCE)).toBeInTheDocument()
  })

  it('invokes onCopyReference and closes the menu when clicked', () => {
    const onCopyReference = vi.fn()
    render(<CommandBar {...defaultProps({ onCopyReference })} />)
    fireEvent.click(screen.getByTitle(NOTE_MENU))
    fireEvent.click(screen.getByText(COPY_REFERENCE))
    expect(onCopyReference).toHaveBeenCalledTimes(1)
    expect(screen.queryByText(COPY_REFERENCE)).toBeNull()
  })
})
