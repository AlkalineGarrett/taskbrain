import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { CommandBar, type NoteMenuActions } from '@/components/CommandBar'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { COPY_LINE_REFERENCE, COPY_REFERENCE, MORE_ACTIONS, NOTE_MENU } from '@/strings'

function makeController() {
  const state = new EditorState()
  state.initFromNoteLines([{ text: 'hello', branchIds: ['n1'] }])
  return new EditorController(state)
}

function defaultProps(
  menuOverrides: Partial<NoteMenuActions> = {},
  onCopyReferenceLine: () => void = vi.fn(),
) {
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
    onCopyReferenceLine,
    onMarkCancelled: vi.fn(),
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

describe('CommandBar — More-actions chevron popup (per-line)', () => {
  it('does not render the copy-line-reference item until the chevron is clicked', () => {
    render(<CommandBar {...defaultProps()} />)
    expect(screen.queryByTitle(COPY_LINE_REFERENCE)).toBeNull()
  })

  it('reveals the copy-line-reference item after clicking the chevron', () => {
    render(<CommandBar {...defaultProps()} />)
    fireEvent.click(screen.getByTitle(MORE_ACTIONS))
    expect(screen.getByTitle(COPY_LINE_REFERENCE)).toBeInTheDocument()
  })

  it('invokes onCopyReferenceLine and closes the popup when clicked', () => {
    const onCopyReferenceLine = vi.fn()
    render(<CommandBar {...defaultProps({}, onCopyReferenceLine)} />)
    fireEvent.click(screen.getByTitle(MORE_ACTIONS))
    fireEvent.click(screen.getByTitle(COPY_LINE_REFERENCE))
    expect(onCopyReferenceLine).toHaveBeenCalledTimes(1)
    expect(screen.queryByTitle(COPY_LINE_REFERENCE)).toBeNull()
  })
})
