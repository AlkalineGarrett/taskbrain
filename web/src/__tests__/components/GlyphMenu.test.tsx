import { fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { EditorLine } from '@/components/EditorLine'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { UndoActionsContext } from '@/editor/UndoActionsContext'
import { LineState } from '@/editor/LineState'

describe('glyph menu', () => {
  const originalScrollIntoView = HTMLElement.prototype.scrollIntoView
  beforeEach(() => {
    vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
    HTMLElement.prototype.scrollIntoView = vi.fn()
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    if (originalScrollIntoView) HTMLElement.prototype.scrollIntoView = originalScrollIntoView
    else Reflect.deleteProperty(HTMLElement.prototype, 'scrollIntoView')
  })
  for (const prefix of ['☐ ', '☑ ', '▣ ', '⊘ ', '• ']) {
    it(`offers every glyph and marks the current ${prefix} choice`, () => {
      const state = new EditorState()
      state.lines = [new LineState(prefix + 'Task', undefined, ['task'])]
      const controller = new EditorController(state)
      render(<UndoActionsContext.Provider value={{ handleUndo: () => { controller.undo() }, handleRedo: () => { controller.redo() } }}><EditorLine lineIndex={0} controller={controller} editorState={state}
        allowAutoFocus={false}
        onDirectiveEdit={undefined} onDirectiveRefresh={undefined}
        onButtonClick={undefined} onLinkClick={undefined} /></UndoActionsContext.Provider>)
      fireEvent.contextMenu(screen.getByText(prefix.trim()), { clientX: 20, clientY: 30 })
      const options = screen.getAllByRole('menuitemradio')
      expect(options).toHaveLength(6)
      const labels = ['Unchecked', 'Checked', 'Implied checked', 'Canceled', 'Bullet', 'Plain text']
      const glyphs = ['☐', '☑', '▣', '⊘', '•', '—']
      options.forEach((option, i) => {
        expect(option).toHaveTextContent(labels[i]!)
        expect(option).toHaveTextContent(glyphs[i]!)
        expect(option).toHaveAttribute('aria-checked', String(glyphs[i] === prefix.trim()))
      })
      const current = screen.getByRole('menuitemradio', { checked: true })
      expect(current).toHaveTextContent('✓')
      expect(current).toHaveFocus()
      fireEvent.keyDown(current, { key: 'End' })
      expect(options[5]).toHaveFocus()
      fireEvent.click(screen.getByRole('menuitemradio', { name: 'Plain text' }))
      expect(state.lines[0]!.text).toBe('Task')
      expect(screen.queryByRole('menu')).toBeNull()
      controller.undo()
      expect(state.lines[0]!.text).toBe(prefix + 'Task')
    })
  }
})
