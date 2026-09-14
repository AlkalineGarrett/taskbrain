import { displaySettingsStore } from '@/data/DisplaySettingsStore'
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { renderHook } from '@testing-library/react'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { useCompletedLineDisplay } from '@/hooks/useCompletedLineDisplay'

function makeEditor() {
  const state = new EditorState()
  // Index 0 (title) is never hidden — keep open lines at 0. The hidden-line
  // detector matches a leading checked-checkbox glyph (☑) after tabs.
  state.initFromNoteLines([
    { text: 'Title', branchIds: ["saved-540"] },
    { text: '☑ done one', branchIds: ["saved-583"] },
    { text: 'open one', branchIds: ["saved-624"] },
    { text: '☑ done two', branchIds: ["saved-667"] },
    { text: 'open two', branchIds: ["saved-708"] },
  ])
  const controller = new EditorController(state)
  return { state, controller }
}

describe('useCompletedLineDisplay', () => {
  let collapsed = true
  beforeEach(() => {
    collapsed = true
    vi.spyOn(displaySettingsStore, 'resolve').mockImplementation((_context, _ancestors, band) => band === 'completed' && collapsed ? 'collapsed' : 'expanded')
  })
  afterEach(() => vi.restoreAllMocks())
  it('passes through hidden indices to the controller and assigns effectiveHidden', () => {
    const { state, controller } = makeEditor()
    renderHook(() => useCompletedLineDisplay(state, controller))
    expect([...controller.hiddenIndices]).toEqual([3, 4])

  })

  it('expanded completed bands keep all lines visible', () => {
    collapsed = false
    const { state, controller } = makeEditor()
    renderHook(() => useCompletedLineDisplay(state, controller))
    expect(controller.hiddenIndices.size).toBe(0)
  })

  it('produces displayItems that collapse hidden lines into placeholders', () => {
    const { state, controller } = makeEditor()
    const { result } = renderHook(() => useCompletedLineDisplay(state, controller))
    const items = result.current.displayItems
    // Loading groups both completed lines into a single band.
    const placeholders = items.filter(i => i.type === 'placeholder')
    const visible = items.filter(i => i.type !== 'placeholder')
    expect(placeholders.length).toBe(1)
    expect(visible.length).toBe(3)
  })

  it('snaps focus to nearest visible line when toggling completed off', () => {
    const { state, controller } = makeEditor()
    // Place focus on a completed line (index 1) while showCompleted is on.
    controller.setCursor(controller.state.lines[1]!.effectiveId, 0)
    expect(state.focusedLineIndex).toBe(1)

    const { rerender } = renderHook(
      ({ show }) => { collapsed = !show; return useCompletedLineDisplay(state, controller) },
      { initialProps: { show: true } },
    )

    // Toggle off — the hook should move the cursor to a visible line.
    rerender({ show: false })

    // Focus must not be on a hidden line.
    expect(controller.hiddenIndices.has(state.focusedLineIndex)).toBe(false)
  })

  it('clears selection when toggling completed off', () => {
    const { state, controller } = makeEditor()
    // Selection that spans the first completed line.
    state.setSelection(0, 20)
    expect(state.hasSelection).toBe(true)

    const { rerender } = renderHook(
      ({ show }) => { collapsed = !show; return useCompletedLineDisplay(state, controller) },
      { initialProps: { show: true } },
    )
    rerender({ show: false })

    expect(state.hasSelection).toBe(false)
  })

  it('does not snap focus when toggling completed on', () => {
    const { state, controller } = makeEditor()
    const focusedId = state.lines[2]!.effectiveId
    controller.setCursor(controller.state.lines[2]!.effectiveId, 0)

    const { rerender } = renderHook(
      ({ show }) => { collapsed = !show; return useCompletedLineDisplay(state, controller) },
      { initialProps: { show: false } },
    )
    rerender({ show: true })

    expect(state.focusedLineId).toBe(focusedId)
  })
})
