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
