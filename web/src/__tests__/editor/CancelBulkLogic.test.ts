import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { deriveParentsFromDepths, tabDepth } from '../../editor/deriveParentBranchIds'

/**
 * Post-flip, depth lives in `parentBranchId`, not tabs in text. Seed structure
 * from the leading tabs, then strip them (mirroring the runtime tab-free text).
 */
function seedStructure(lines: LineState[]): LineState[] {
  lines.forEach((l, i) => { if (l.branchIds.length === 0) l.branchIds = [`seed${i}`] })
  const parents = deriveParentsFromDepths(lines, lines.map((l) => tabDepth(l.text)))
  lines.forEach((l, i) => { l.parentBranchId = parents[i]! })
  lines.forEach((l) => l.updateFull(l.text.replace(/^\t+/, ''), 0))
  return lines
}

function controllerWithLines(...texts: string[]): { controller: EditorController; state: EditorState } {
  const state = new EditorState()
  state.lines = seedStructure(texts.map((t) => new LineState(t)))
  state.focusedLineIndex = 0
  return { controller: new EditorController(state), state }
}

function selectLines(state: EditorState, startIdx: number, endIdx: number): void {
  const start = state.getLineStartOffset(startIdx)
  const end = state.getLineStartOffset(endIdx) + state.lines[endIdx]!.text.length
  state.setSelection(start, end)
}

const id = (state: EditorState, i: number) => state.lines[i]!.effectiveId

describe('check propagation across a same-level selection (#3/#5)', () => {
  it('checking a box sets same-level task lines in the selection to checked', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '☐ C')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☑ B', '☑ C'])
  })

  it('sets to the anchor final state — unchecking propagates unchecked', () => {
    const { controller, state } = controllerWithLines('Tasks', '☑ A', '☑ B')
    selectLines(state, 1, 2)
    controller.toggleCheckboxOnLine(id(state, 1)) // A: checked -> unchecked
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☐ A', '☐ B'])
  })

  it('overrides a cancelled sibling when bulk-checking (D2)', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '⊘ B')
    selectLines(state, 1, 2)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☑ B'])
  })

  it('propagates ☑ to same-level siblings; the anchor’s child gets ▣ via the parent-clear cascade', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '\t☐ A1', '☐ B')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1)) // A is level 0; A1 is A's child
    // Sibling B → ☑ (same-level propagation); A1 → ▣ (parent-clear cascade), NOT ☑.
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '▣ A1', '☑ B'])
  })

  it('skips non-task lines inside the selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', 'plain', '☐ B')
    selectLines(state, 1, 3)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', 'plain', '☑ B'])
  })

  it('does not propagate without a multi-line selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☐ B'])
  })

  it('does not propagate when the tapped box is outside the selection (D4)', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '☐ C')
    selectLines(state, 2, 3) // B..C selected; tap A (outside)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☑ A', '☐ B', '☐ C'])
  })
})

describe('cancelTasks across a same-level selection (#2/#4)', () => {
  it('cancels same-level task lines in the selection; children are implied-completed not cancelled', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B', '\t☐ B1', '☐ C')
    selectLines(state, 1, 4)
    controller.cancelTasks(id(state, 1))
    // A/B/C cancelled (⊘); B's child B1 is implied-complete (▣), not cancelled — cancel closes B.
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '⊘ B', '▣ B1', '⊘ C'])
  })

  it('cancels checked and unchecked siblings alike', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☑ B')
    selectLines(state, 1, 2)
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '⊘ B'])
  })

  it('cancels just the anchor line when there is no multi-line selection', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ A', '☐ B'])
  })

  it('is a no-op when the anchor is not a task line', () => {
    const { controller, state } = controllerWithLines('Tasks', 'plain', '☐ B')
    controller.cancelTasks(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', 'plain', '☐ B'])
  })

  it('marks cancelled lines recently-closed so they fade before hiding', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ A', '☐ B')
    selectLines(state, 1, 2)
    controller.cancelTasks(id(state, 1))
    expect(controller.recentlyCheckedIndices).toEqual(new Set([1, 2]))
  })

  it('cancelling a parent implies-completes its descendants like checking', () => {
    const { controller, state } = controllerWithLines('Tasks', '☐ Parent', '\t☐ Child', '\t\t☐ Grandchild', '\t☑ Done')
    controller.cancelTasks(id(state, 1))
    // Parent → ⊘; still-☐ governed descendants → ▣; the ☑ Done child (subtree) untouched.
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '⊘ Parent', '▣ Child', '▣ Grandchild', '☑ Done'])
  })

  it('uncancelling a parent reverts its implied descendants', () => {
    const { controller, state } = controllerWithLines('Tasks', '⊘ Parent', '\t▣ Child', '\t\t▣ Grandchild')
    controller.uncancelLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Tasks', '☐ Parent', '☐ Child', '☐ Grandchild'])
  })
})

describe('parent-clear cascade (Phase 6 ▣)', () => {
  // Checking a parent implies-completes its still-☐ descendants (▣); already-closed
  // (☑/⊘) and non-task descendants are untouched. Fires only on check (☐→☑), and only
  // for parents that have descendants. See docs/unified-schedule.md. Text is tab-free
  // (structure lives in parentBranchId), so expectations carry no leading tabs.

  it('checking a parent flips its still-unchecked descendants to implied-complete', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child1', '\t☐ Child2')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '▣ Child1', '▣ Child2'])
  })

  it('cascade reaches grandchildren', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child', '\t\t☐ Grandchild')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '▣ Child', '▣ Grandchild'])
  })

  it('leaves already-closed children as they are', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☑ Done', '\t⊘ Cancelled', '\t☐ Open')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '☑ Done', '⊘ Cancelled', '▣ Open'])
  })

  it('skips non-task descendants', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\tplain note', '\t☐ Open')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', 'plain note', '▣ Open'])
  })

  it('unchecking a parent reverts its implied-complete descendants to unchecked', () => {
    const { controller, state } = controllerWithLines('Root', '☑ Parent', '\t▣ Done-by-implication', '\t☑ Done', '\t⊘ Cancelled')
    controller.toggleCheckboxOnLine(id(state, 1))
    // ▣ reverts to ☐; explicit ☑ and ⊘ are left alone.
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ Done-by-implication', '☑ Done', '⊘ Cancelled'])
  })

  it('check then uncheck of a parent round-trips its descendants', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child1', '\t\t☐ Grandchild', '\t☐ Child2')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '▣ Child1', '▣ Grandchild', '▣ Child2'])
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ Child1', '☐ Grandchild', '☐ Child2'])
  })

  it('reactivating a cancelled or implied parent reverts its implied descendants', () => {
    const a = controllerWithLines('Root', '⊘ Parent', '\t▣ Child')
    a.controller.toggleCheckboxOnLine(id(a.state, 1)) // ⊘ → ☐ opens the parent → revert
    expect(a.state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ Child'])

    const b = controllerWithLines('Root', '▣ Parent', '\t▣ Child')
    b.controller.toggleCheckboxOnLine(id(b.state, 1)) // ▣ → ☐ opens the parent → revert
    expect(b.state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ Child'])
  })

  it("bulk-unchecking a selection reverts each same-level parent's implied descendants", () => {
    const { controller, state } = controllerWithLines('Root', '☑ A', '\t▣ A1', '☑ B', '\t▣ B1')
    selectLines(state, 1, 4)
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☐ A', '☐ A1', '☐ B', '☐ B1'])
  })

  it('does not descend into a checked child’s subtree (check and uncheck)', () => {
    // Check: a ☐ grandchild under an explicitly-☑ child is NOT implied-completed.
    const c1 = controllerWithLines('Root', '☐ Parent', '\t☑ Child', '\t\t☐ Grandchild')
    c1.controller.toggleCheckboxOnLine(id(c1.state, 1))
    expect(c1.state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '☑ Child', '☐ Grandchild'])

    // Uncheck: a ▣ grandchild under a still-☑ child is NOT reverted (the child still implies it).
    const c2 = controllerWithLines('Root', '☑ Parent', '\t☑ Child', '\t\t▣ Grandchild')
    c2.controller.toggleCheckboxOnLine(id(c2.state, 1))
    expect(c2.state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☑ Child', '▣ Grandchild'])
  })

  it('does not descend into a cancelled child’s subtree', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t⊘ Child', '\t\t☐ Grandchild')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '⊘ Child', '☐ Grandchild'])
  })

  it('bulk-checking a selection cascades each same-level parent to its own descendants', () => {
    const { controller, state } = controllerWithLines('Root', '☐ A', '\t☐ A1', '☐ B', '\t☐ B1')
    selectLines(state, 1, 4)
    controller.toggleCheckboxOnLine(id(state, 1))
    // A and B both propagate to ☑; each cascades to its own child.
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ A', '▣ A1', '☑ B', '▣ B1'])
  })

  it('checking a childless task does not affect siblings', () => {
    const { controller, state } = controllerWithLines('Root', '☐ A', '☐ B')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ A', '☐ B'])
  })

  it('command-bar checkbox toggle cascades to descendants like a gutter tap', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child', '\t\t☐ Grandchild')
    state.focusedLineIndex = 1
    state.clearSelection()
    controller.toggleCheckbox() // ☐ Parent → ☑ via the command bar
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '▣ Child', '▣ Grandchild'])
  })

  it("command-bar removing a checked parent's checkbox reverts its implied descendants", () => {
    const { controller, state } = controllerWithLines('Root', '☑ Parent', '\t▣ Child')
    state.focusedLineIndex = 1
    state.clearSelection()
    controller.toggleCheckbox() // ☑ → (checkbox removed) opens the parent → revert
    expect(state.lines.map((l) => l.text)).toEqual(['Root', 'Parent', '☐ Child'])
  })

  it('marks cascaded descendants recently-closed so they fade', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child1', '\t☐ Child2')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(controller.recentlyCheckedIndices).toEqual(new Set([1, 2, 3]))
  })

  it('undo reverts the parent check and the cascade together', () => {
    const { controller, state } = controllerWithLines('Root', '☐ Parent', '\t☐ Child')
    controller.toggleCheckboxOnLine(id(state, 1))
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☑ Parent', '▣ Child'])
    controller.undo()
    expect(state.lines.map((l) => l.text)).toEqual(['Root', '☐ Parent', '☐ Child'])
  })
})

describe('uncancelLine', () => {
  it('reactivates a cancelled line to unchecked', () => {
    const { controller, state } = controllerWithLines('Tasks', '⊘ A')
    controller.uncancelLine(id(state, 1))
    expect(state.lines[1]!.text).toBe('☐ A')
  })

  it('is a no-op on a non-task line', () => {
    const { controller, state } = controllerWithLines('Tasks', 'plain')
    controller.uncancelLine(id(state, 1))
    expect(state.lines[1]!.text).toBe('plain')
  })
})
