import { describe, it, expect } from 'vitest'
import { controllerWithTabs } from './idStabilityHelpers'
import { structuralIndentLevels, findStructuralPointerAnomalies } from '@/editor/deriveParentBranchIds'
import type { EditorController } from '@/editor/EditorController'

/**
 * Robustness net for the tab / structural-depth boundary. Post-flip, editor text is
 * tab-free and hierarchy lives in `parentBranchId`; the recurring bug class is an op
 * handling depth in the wrong representation (reading tabs off a tab-free line,
 * comparing tab-convention depth where a pointer was needed, emitting stray tabs).
 *
 * Two invariants are swept after each op:
 *  - TAB-FREE: no `LineState.text` ever contains a '\t' (tabs live only at the
 *    clipboard / render boundary, never in editor text).
 *  - CONSISTENT: `findStructuralPointerAnomalies` is empty (no dangling / forward parent).
 *
 * Plus depth-PRESERVATION matrices: split and paste land content at the intended
 * depth across depths 0..2 — the property the paste-unindent and split-inherit bugs
 * violated (and which a pure structural-consistency check would NOT catch, since
 * those produced valid trees at the wrong depth).
 *
 * Cross-platform mirror: app/.../ui/currentnote/TabDepthRobustnessTest.kt.
 */
describe('tab / structural-depth robustness', () => {
  const assertTabFreeAndConsistent = (c: EditorController, label: string) => {
    c.state.lines.forEach((l, i) => {
      expect(l.text.includes('\t'), `${label}: line ${i} text must be tab-free but was '${l.text}'`).toBe(false)
    })
    const anomalies = findStructuralPointerAnomalies(c.state.lines)
    expect(anomalies, `${label}: structural pointer anomalies`).toEqual([])
  }

  // Fixture whose LAST line ("• target", id "t") sits at structural depth `depth`.
  const targetAtDepth = (depth: number): EditorController => {
    const entries: { text: string; branchIds: string[] }[] = [{ text: 'Root', branchIds: ['root'] }]
    for (let k = 0; k < depth; k++) entries.push({ text: '\t'.repeat(k) + `• p${k}`, branchIds: [`p${k}`] })
    entries.push({ text: '\t'.repeat(depth) + '• target', branchIds: ['t'] })
    return controllerWithTabs(...entries)
  }

  const depthOf = (c: EditorController, index: number): number =>
    structuralIndentLevels(c.state.lines)[index]!

  it('split of a childless line keeps the new line at the same depth', () => {
    for (let depth = 0; depth <= 2; depth++) {
      const c = targetAtDepth(depth)
      const ti = c.state.lines.length - 1
      c.state.focusedLineIndex = ti
      c.state.clearSelection()
      c.state.lines[ti]!.cursorPosition = c.state.lines[ti]!.text.length
      c.splitLine(c.state.lines[ti]!.effectiveId)
      expect(depthOf(c, ti + 1), `depth ${depth}: new line depth`).toBe(depth)
      assertTabFreeAndConsistent(c, `split depth=${depth}`)
    }
  })

  it('single-line paste lands at the destination depth', () => {
    for (let depth = 0; depth <= 2; depth++) {
      const c = targetAtDepth(depth)
      const ti = c.state.lines.length - 1
      c.state.focusedLineIndex = ti
      c.state.clearSelection()
      c.state.lines[ti]!.cursorPosition = c.state.lines[ti]!.text.length
      c.paste('• pasted')
      expect(depthOf(c, ti + 1), `depth ${depth}: pasted line depth`).toBe(depth)
      assertTabFreeAndConsistent(c, `paste depth=${depth}`)
    }
  })

  it('indent then unindent restores depth and stays consistent', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '• b', branchIds: ['b'] },
    )
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    const before = depthOf(c, 2)
    c.indent()
    expect(depthOf(c, 2)).toBe(before + 1)
    assertTabFreeAndConsistent(c, 'after indent')
    c.unindent()
    expect(depthOf(c, 2)).toBe(before)
    assertTabFreeAndConsistent(c, 'after unindent')
  })

  it('structural depth reflects nesting, not the tab-free text', () => {
    // Genuinely nested tree (a1 under a) whose editor text is tab-free. Deriving depth
    // from the leading tabs of the (now tab-free) text would give all zeros → the whole
    // note flattens on the next structural op. Web derives depth structurally; this pins it.
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• a1', branchIds: ['a1'] },
      { text: '• b', branchIds: ['b'] },
    )
    expect(structuralIndentLevels(c.state.lines)).toEqual([0, 0, 1, 0])
    expect(c.state.tabDepthsFromStructure()).toEqual([0, 0, 1, 0])
  })

  it("a structural op preserves an unrelated line's existing nesting", () => {
    // Indent 'b'. The already-nested 'a1' must KEEP depth 1. A wholesale flatten still
    // leaves a valid, tab-free, anomaly-free tree — so the tab-free + consistency sweeps
    // PASS on it. Only depth-preservation of the UNTOUCHED subtree catches it.
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• a1', branchIds: ['a1'] },
      { text: '• b', branchIds: ['b'] },
    )
    const a1 = c.state.lines.findIndex((l) => l.text.includes('a1'))
    c.state.focusedLineIndex = c.state.lines.findIndex((l) => l.text.endsWith('b'))
    c.state.clearSelection()
    c.indent()
    expect(depthOf(c, a1), 'a1 must stay nested after an unrelated indent').toBe(1)
    assertTabFreeAndConsistent(c, 'after unrelated indent')
  })

  it('move up keeps the tree tab-free and consistent', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• a1', branchIds: ['a1'] },
      { text: '• b', branchIds: ['b'] },
    )
    c.state.focusedLineIndex = 3
    c.state.clearSelection()
    c.moveUp()
    assertTabFreeAndConsistent(c, 'after moveUp')
  })

  it('backspace-merge keeps the tree tab-free and consistent', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: '• a', branchIds: ['a'] },
      { text: '\t• a1', branchIds: ['a1'] },
      { text: '• b', branchIds: ['b'] },
    )
    c.mergeToPreviousLine(c.state.lines.findIndex((l) => l.text.includes('a1')))
    assertTabFreeAndConsistent(c, 'after backspace-merge')
  })

  it('gutter cut leaves the source tab-free and consistent', () => {
    const c = controllerWithTabs(
      { text: 'Root', branchIds: ['root'] },
      { text: 'parent', branchIds: ['p'] },
      { text: '\tchild', branchIds: ['c'] },
    )
    c.state.focusedLineIndex = 1
    c.state.selectLineRange(1, 1)
    c.state.deleteSelectionInternal()
    assertTabFreeAndConsistent(c, 'after gutter cut')
  })
})
