import { describe, it, expect } from 'vitest'
import { LineState } from '../../editor/LineState'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import {
  findRecycleTarget,
  getRecyclePlan,
  lineRecycleState,
} from '../../editor/MoveTargetFinder'
import { SELECTION_NONE } from '../../editor/EditorSelection'
import { CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, BULLET } from '../../editor/LinePrefixes'

const U = (s: string) => `${CHECKBOX_UNCHECKED}${s}`
const C = (s: string) => `${CHECKBOX_CHECKED}${s}`
const B = (s: string) => `${BULLET}${s}`

function makeLines(...texts: string[]): LineState[] {
  return texts.map((t) => new LineState(t))
}

function controllerWithLines(...texts: string[]): EditorController {
  const state = new EditorState()
  state.lines = texts.map((t) => new LineState(t))
  state.focusedLineIndex = 0
  return new EditorController(state)
}

describe('lineRecycleState', () => {
  it('empty string is empty', () => {
    expect(lineRecycleState('')).toBe('empty')
  })

  it('unchecked checkbox', () => {
    expect(lineRecycleState(U('task'))).toBe('unchecked')
  })

  it('checked checkbox', () => {
    expect(lineRecycleState(C('task'))).toBe('checked')
  })

  it('plain text is plain', () => {
    expect(lineRecycleState('plain text')).toBe('plain')
  })

  it('tabbed unchecked is unchecked', () => {
    expect(lineRecycleState(`\t\t${U('nested')}`)).toBe('unchecked')
  })

  it('bullet without checkbox is plain', () => {
    expect(lineRecycleState(B('item'))).toBe('plain')
  })

  it('whitespace-only is plain (not empty)', () => {
    expect(lineRecycleState('   ')).toBe('plain')
  })
})

describe('findRecycleTarget', () => {
  it('returns null when no following sibling', () => {
    const lines = makeLines(U('only'))
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('returns null when next sibling is checked (different state)', () => {
    const lines = makeLines(U('a'), C('b'))
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('returns null when next line is empty (terminates run)', () => {
    const lines = makeLines(U('a'), '', U('b'))
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('returns null when next line is at different indent', () => {
    const lines = makeLines(U('a'), `\t${U('child')}`, U('b'))
    // Source is line 0 (the focused unchecked at indent 0); rangeLast must
    // include the child. With rangeFirst=0,rangeLast=1 there's an eligible
    // sibling. With rangeLast=0 (no child included) the next line is the
    // child at deeper indent — different indent, no leapfrog.
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('leapfrogs all contiguous unchecked siblings to the bottom of the run', () => {
    const lines = makeLines(U('a'), U('b'), U('c'))
    // "Bottom of unchecked siblings" = past everything contiguous. Target = 3 (end of list).
    expect(findRecycleTarget(lines, 0, 0)).toBe(3)
  })

  it('stops at the first checked sibling', () => {
    const lines = makeLines(U('a'), U('b'), U('c'), C('d'))
    // Recycle 'a' past b and c, stop before checked d. Target = 3.
    expect(findRecycleTarget(lines, 0, 0)).toBe(3)
  })

  it('leapfrogs sibling and its subtree as a unit', () => {
    const lines = makeLines(
      U('a'),
      U('b'),
      `\t${U('b-child')}`,
      U('c'),
    )
    // Recycle 'a' past b (and b's child subtree), then past c. Target = 4.
    expect(findRecycleTarget(lines, 0, 0)).toBe(4)
  })

  it('moves source plus its subtree (range covers children)', () => {
    const lines = makeLines(
      U('a'),
      `\t${U('a-child')}`,
      U('b'),
      U('c'),
    )
    // Source range [0,1] (a + child), leapfrog b and c. Target = 4.
    expect(findRecycleTarget(lines, 0, 1)).toBe(4)
  })

  it('plain source leapfrogs plain siblings to the bottom of the run', () => {
    const lines = makeLines('idea 1', 'idea 2', 'idea 3')
    expect(findRecycleTarget(lines, 0, 0)).toBe(3)
  })

  it('plain source stops at unchecked sibling (different state)', () => {
    const lines = makeLines('plain a', U('checkbox b'))
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('returns null when source is checked', () => {
    const lines = makeLines(C('a'), C('b'))
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })

  it('returns null when source is empty', () => {
    const lines = makeLines('', '')
    expect(findRecycleTarget(lines, 0, 0)).toBeNull()
  })
})

describe('getRecyclePlan — no selection', () => {
  it('uses logical block as source', () => {
    const lines = makeLines(
      U('a'),
      `\t${U('a-child')}`,
      U('b'),
      U('c'),
    )
    // Focus on 'a' (line 0); block is [0,1]. Leapfrog b,c. Target = 4.
    expect(getRecyclePlan(lines, false, SELECTION_NONE, 0)).toEqual({ rangeFirst: 0, rangeLast: 1, target: 4 })
  })

  it('returns null on checked focused line', () => {
    const lines = makeLines(C('a'), C('b'))
    expect(getRecyclePlan(lines, false, SELECTION_NONE, 0)).toBeNull()
  })

  it('returns null when nothing to leapfrog', () => {
    const lines = makeLines(U('a'))
    expect(getRecyclePlan(lines, false, SELECTION_NONE, 0)).toBeNull()
  })
})

describe('getRecyclePlan — with selection', () => {
  function selOverLines(lines: LineState[], firstLine: number, lastLine: number): { start: number; end: number } {
    let start = 0
    for (let i = 0; i < firstLine; i++) start += lines[i]!.text.length + 1
    let end = start
    for (let i = firstLine; i <= lastLine; i++) end += lines[i]!.text.length + (i < lastLine ? 1 : 0)
    return { start, end }
  }

  it('multi-line unchecked selection leapfrogs further unchecked', () => {
    const lines = makeLines(U('a'), U('b'), U('c'), U('d'))
    const sel = selOverLines(lines, 0, 1) // select a + b
    expect(getRecyclePlan(lines, true, sel, 1)).toEqual({ rangeFirst: 0, rangeLast: 1, target: 4 })
  })

  it('disabled when selection mixes states', () => {
    const lines = makeLines(U('a'), C('b'), U('c'))
    const sel = selOverLines(lines, 0, 1) // a (unchecked) + b (checked)
    expect(getRecyclePlan(lines, true, sel, 1)).toBeNull()
  })

  it('disabled when selection has any checked top-level', () => {
    const lines = makeLines(C('a'), C('b'), U('c'))
    const sel = selOverLines(lines, 0, 1)
    expect(getRecyclePlan(lines, true, sel, 1)).toBeNull()
  })

  it('disabled when selection would orphan children', () => {
    const lines = makeLines(
      U('parent'),
      `\t${U('child')}`,
      U('sibling'),
    )
    // Select only 'parent' — would orphan its child.
    const sel = selOverLines(lines, 0, 0)
    expect(getRecyclePlan(lines, true, sel, 0)).toBeNull()
  })

  it('allows selection that includes complete subtrees', () => {
    const lines = makeLines(
      U('parent'),
      `\t${U('child')}`,
      U('sibling'),
      U('after'),
    )
    const sel = selOverLines(lines, 0, 1) // parent + child
    expect(getRecyclePlan(lines, true, sel, 1)).toEqual({ rangeFirst: 0, rangeLast: 1, target: 4 })
  })

  it('disabled when first selected line is deeper than others', () => {
    const lines = makeLines(
      U('a'),
      `\t${U('a-child')}`,
      U('b'),
    )
    // Select from \tchild to b — first is deeper than 'b'.
    const sel = selOverLines(lines, 1, 2)
    expect(getRecyclePlan(lines, true, sel, 2)).toBeNull()
  })
})

describe('EditorController.recycle', () => {
  it('moves focused unchecked line to the bottom of the unchecked run', () => {
    const ctrl = controllerWithLines(U('a'), U('b'), U('c'), C('d'))
    expect(ctrl.recycle()).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([
      U('b'), U('c'), U('a'), C('d'),
    ])
  })

  it('returns false when disabled', () => {
    const ctrl = controllerWithLines(U('only'))
    expect(ctrl.recycle()).toBe(false)
  })

  it('returns false on checked source', () => {
    const ctrl = controllerWithLines(C('a'), C('b'))
    expect(ctrl.recycle()).toBe(false)
  })

  it('moves subtree together (children follow parent)', () => {
    const ctrl = controllerWithLines(
      U('a'),
      `\t${U('a-child')}`,
      U('b'),
      U('c'),
    )
    expect(ctrl.recycle()).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([
      U('b'),
      U('c'),
      U('a'),
      `\t${U('a-child')}`,
    ])
  })

  it('getRecycleState reflects enable/disable', () => {
    const enabled = controllerWithLines(U('a'), U('b'))
    expect(enabled.getRecycleState().isEnabled).toBe(true)

    const disabledChecked = controllerWithLines(C('a'), C('b'))
    expect(disabledChecked.getRecycleState().isEnabled).toBe(false)

    const disabledLastSibling = controllerWithLines(U('a'), C('b'))
    expect(disabledLastSibling.getRecycleState().isEnabled).toBe(false)

    const disabledSolo = controllerWithLines(U('only'))
    expect(disabledSolo.getRecycleState().isEnabled).toBe(false)
  })

  it('focus stays at the original line index, bringing up the next sibling', () => {
    const ctrl = controllerWithLines(U('a'), U('b'), U('c'), U('d'))
    expect(ctrl.recycle()).toBe(true)
    // 'a' moved to bottom; cursor stays at index 0, now occupied by 'b'.
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('b'), U('c'), U('d'), U('a')])
    expect(ctrl.state.focusedLineIndex).toBe(0)
    // Still recyclable from this position — repeated taps defer in order.
    expect(ctrl.getRecycleState().isEnabled).toBe(true)
  })

  it('each recycle is its own undo entry', () => {
    const ctrl = controllerWithLines(U('a'), U('b'), U('c'), U('d'))
    // Recycle 'a' (line 0) → leapfrogs b, c, d → [b, c, d, a], focus stays at 0 (now 'b').
    expect(ctrl.recycle()).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('b'), U('c'), U('d'), U('a')])

    // Tap recycle again — 'b' leapfrogs c, d, a → [c, d, a, b], focus stays at 0 (now 'c').
    expect(ctrl.recycle()).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('c'), U('d'), U('a'), U('b')])

    // Undo once → previous state (after first recycle)
    expect(ctrl.undo()).not.toBeNull()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('b'), U('c'), U('d'), U('a')])

    // Undo again → original state
    expect(ctrl.undo()).not.toBeNull()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('a'), U('b'), U('c'), U('d')])
  })

  it('redo round-trip', () => {
    const ctrl = controllerWithLines(U('a'), U('b'), U('c'))
    ctrl.recycle()
    ctrl.undo()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('a'), U('b'), U('c')])
    expect(ctrl.redo()).not.toBeNull()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([U('b'), U('c'), U('a')])
  })
})
