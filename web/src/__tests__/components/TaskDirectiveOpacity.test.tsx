import { useState } from 'react'
import { fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { EditorLineRow } from '@/components/EditorLineRow'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { DirectiveEditingContext } from '@/editor/DirectiveEditingContext'
import { UndoActionsContext } from '@/editor/UndoActionsContext'
import { LineState } from '@/editor/LineState'

const scroll = HTMLElement.prototype.scrollIntoView
afterEach(() => {
  vi.unstubAllGlobals()
  if (scroll) HTMLElement.prototype.scrollIntoView = scroll
  else Reflect.deleteProperty(HTMLElement.prototype, 'scrollIntoView')
})
it('keeps a dimmed row’s directive editor outside opacity layers and exposes Hide', () => {
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  HTMLElement.prototype.scrollIntoView = vi.fn()
  const state = new EditorState()
  state.lines = [new LineState('☐ Task {.prominence: "dimmed"}', 0, ['task'])]
  const controller = new EditorController(state)
  const hide = vi.fn()
  function Fixture() {
    const [editingKey, setEditingKey] = useState<string | null>(null)
    return <UndoActionsContext.Provider value={{handleUndo: () => {}, handleRedo: () => {}}}>
      <DirectiveEditingContext.Provider value={{editingKey, setEditingKey}}>
        <EditorLineRow faded lineIndexAttr="data-line-index" lineProps={{lineIndex: 0, controller, editorState: state,
          directiveResults: new Map(), allowAutoFocus: false, onDirectiveEdit: undefined, onDirectiveRefresh: undefined,
          onButtonClick: undefined, onLinkClick: undefined, onHideScheduled: hide}} />
      </DirectiveEditingContext.Provider>
    </UndoActionsContext.Provider>
  }
  const { container } = render(<Fixture />)
  fireEvent.click(screen.getByTitle('{.prominence: "dimmed"}'))
  const input = container.querySelector('input')!
  expect(input).not.toBeNull()
  for (let parent: HTMLElement | null = input; parent; parent = parent.parentElement) {
    expect(parent.style.opacity).not.toBe('0.4')
    expect(parent.style.opacity).not.toBe('0.55')
  }
  expect(container.querySelector('[data-line-index]')?.getAttribute('style')).toContain('--line-opacity: 0.4')
  fireEvent.click(screen.getByRole('button', {name: 'Hide'}))
  expect(hide).toHaveBeenCalledOnce()
})
