import { describe, it, expect, beforeEach, vi } from 'vitest'
import { useRef } from 'react'
import { act, renderHook } from '@testing-library/react'

const { interactionsSpy, baseHandlers } = vi.hoisted(() => {
  const handlers = {
    handleDragStart: vi.fn(),
    handleMoveStart: vi.fn(),
    handleGutterDragStart: vi.fn(),
    handleGutterDragUpdate: vi.fn(),
    selectLineRange: vi.fn(),
    gutterAnchorRef: { current: [-1, -1] as [number, number] },
  }
  return {
    interactionsSpy: vi.fn(() => handlers),
    baseHandlers: handlers,
  }
})

vi.mock('@/editor/useEditorInteractions', () => ({
  useEditorInteractions: interactionsSpy,
}))

import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { InlineEditSession } from '@/editor/InlineEditSession'
import { UnifiedUndoManager } from '@/editor/UnifiedUndoManager'
import { linesFromContent } from '../editor/inlineEditSessionTestHelpers'
import { useGutterRouting } from '@/hooks/useGutterRouting'

function makeParent() {
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'parent A', branchIds: [] },
    { text: 'parent B', branchIds: [] },
  ])
  return { state, controller: new EditorController(state) }
}

interface RoutingSetup {
  activeSession?: InlineEditSession | null
  moveDraggingClassName?: string
}

function setup(opts: RoutingSetup = {}) {
  const parent = makeParent()
  const activate = vi.fn()
  const deactivate = vi.fn(() => null)

  const { result } = renderHook(() => {
    const activeSessionRef = useRef<InlineEditSession | null>(opts.activeSession ?? null)
    return useGutterRouting({
      controller: parent.controller,
      editorState: parent.state,
      activeSessionRef,
      activateSession: activate,
      deactivateSession: deactivate,
      unifiedUndoManager: new UnifiedUndoManager(),
      moveDraggingClassName: opts.moveDraggingClassName,
    })
  })

  return { parent, activate, deactivate, result }
}

describe('useGutterRouting', () => {
  let elementsFromPointMock: ReturnType<typeof vi.fn>
  beforeEach(() => {
    Object.values(baseHandlers).forEach(v => {
      if (typeof v === 'function' && 'mockClear' in v) (v as ReturnType<typeof vi.fn>).mockClear()
    })
    interactionsSpy.mockClear()
    baseHandlers.gutterAnchorRef.current = [-1, -1]
    // jsdom does not implement elementsFromPoint; stub it for each test.
    elementsFromPointMock = vi.fn(() => [] as Element[])
    ;(document as unknown as { elementsFromPoint: typeof elementsFromPointMock }).elementsFromPoint = elementsFromPointMock
  })

  it('forwards parent gutter clicks to the underlying interactions when no view line is hit', () => {
    elementsFromPointMock.mockReturnValue([])
    const { result } = setup()
    act(() => result.current.handleGutterDragStart(1, 100))
    expect(baseHandlers.handleGutterDragStart).toHaveBeenCalledWith(1)
  })

  it('routes gutter clicks on a view line to the matching session and selects the line there', () => {
    // "view A\nview B": line 1 "view B" spans offsets 7..13.
    const session = new InlineEditSession('view1', linesFromContent('view1', 'view A\nview B'))

    const fakeEl = document.createElement('div')
    fakeEl.setAttribute('data-view-line-index', '1')
    fakeEl.setAttribute('data-view-note-id', 'view1')
    elementsFromPointMock.mockReturnValue([fakeEl])

    const { result, activate, parent } = setup({ activeSession: session })
    act(() => result.current.handleGutterDragStart(99, 200))

    expect(activate).toHaveBeenCalledWith(session)
    // The line is selected in the SESSION (single line → caret at its end, anchor start).
    expect(session.editorState.hasSelection).toBe(true)
    expect(session.editorState.selectionAnchor).toBe(7)
    expect(session.editorState.getCursorGlobalOffset()).toBe(13)
    // The base parent handler must NOT fire when a view line was hit.
    expect(baseHandlers.handleGutterDragStart).not.toHaveBeenCalled()
    expect(parent.state.hasSelection).toBe(false)
  })

  it('deactivates an active session when the parent gutter is clicked outside any view', () => {
    const session = new InlineEditSession('view1', linesFromContent('view1', 'A'))
    elementsFromPointMock.mockReturnValue([])

    const { result, deactivate } = setup({ activeSession: session })
    act(() => result.current.handleGutterDragStart(0, 50))

    expect(deactivate).toHaveBeenCalled()
    expect(baseHandlers.handleGutterDragStart).toHaveBeenCalledWith(0)
  })

  it('extends an existing view-line gutter selection when dragging within the view', () => {
    // "L0\nL1\nL2\nL3": line offsets 0/3/6/9; line 2 "L2" ends at 8.
    const session = new InlineEditSession('view1', linesFromContent('view1', 'L0\nL1\nL2\nL3'))

    const fakeEl = document.createElement('div')
    fakeEl.setAttribute('data-view-line-index', '2')
    fakeEl.setAttribute('data-view-note-id', 'view1')
    elementsFromPointMock.mockReturnValue([fakeEl])

    const { result } = setup({ activeSession: session })
    // Pretend a previous gutter-start set the anchor to line 0.
    baseHandlers.gutterAnchorRef.current = [0, 0]

    act(() => result.current.handleGutterDragUpdate(99, 300))
    // Dragging DOWN from anchor line 0 to line 2 selects lines 0..2 with the caret
    // at the end of line 2 (drag end), anchor at the start of line 0.
    expect(session.editorState.hasSelection).toBe(true)
    expect(session.editorState.selectionAnchor).toBe(0)
    expect(session.editorState.getCursorGlobalOffset()).toBe(8)
    expect(baseHandlers.handleGutterDragUpdate).not.toHaveBeenCalled()
  })

  it('falls through to the parent gutter update when no view line is hit', () => {
    elementsFromPointMock.mockReturnValue([])
    const { result } = setup()
    act(() => result.current.handleGutterDragUpdate(3, 400))
    expect(baseHandlers.handleGutterDragUpdate).toHaveBeenCalledWith(3)
  })

  it('handleMoveStart adds the moveDragging class and mouseup removes it', () => {
    const { result } = setup({ moveDraggingClassName: 'moveDragging' })
    const editorEl = document.createElement('div')
    document.body.appendChild(editorEl)
    // Manually attach the ref so the class is added/removed on the right element.
    ;(result.current.editorRef as { current: HTMLDivElement | null }).current = editorEl

    act(() => result.current.handleMoveStart(10, 20))
    expect(editorEl.classList.contains('moveDragging')).toBe(true)
    expect(baseHandlers.handleMoveStart).toHaveBeenCalledWith(10, 20)

    document.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }))
    expect(editorEl.classList.contains('moveDragging')).toBe(false)
    document.body.removeChild(editorEl)
  })

  it('handleMoveStart skips the CSS class when no className is provided', () => {
    const { result } = setup()
    const editorEl = document.createElement('div')
    ;(result.current.editorRef as { current: HTMLDivElement | null }).current = editorEl

    act(() => result.current.handleMoveStart(10, 20))
    // No class added, but the underlying base handler still fires.
    expect(editorEl.classList.length).toBe(0)
    expect(baseHandlers.handleMoveStart).toHaveBeenCalledWith(10, 20)
  })
})
