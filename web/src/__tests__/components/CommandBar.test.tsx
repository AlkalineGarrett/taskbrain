import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { CommandBar } from '@/components/CommandBar'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { COPY_LINE_REFERENCE, MORE_ACTIONS } from '@/strings'

function makeController() {
  const state = new EditorState()
  state.initFromNoteLines([{ text: 'hello', branchIds: ['n1'] }])
  return new EditorController(state)
}

function defaultProps(onCopyReferenceLine: () => void = vi.fn()) {
  return {
    controller: makeController(),
    onCopyReferenceLine,
    onMarkCancelled: vi.fn(),
  }
}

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
    render(<CommandBar {...defaultProps(onCopyReferenceLine)} />)
    fireEvent.click(screen.getByTitle(MORE_ACTIONS))
    fireEvent.click(screen.getByTitle(COPY_LINE_REFERENCE))
    expect(onCopyReferenceLine).toHaveBeenCalledTimes(1)
    expect(screen.queryByTitle(COPY_LINE_REFERENCE)).toBeNull()
  })
})
