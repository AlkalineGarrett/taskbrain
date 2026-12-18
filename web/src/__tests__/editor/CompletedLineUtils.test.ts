import { describe, it, expect } from 'vitest'
import {
  rowGutterOpacity,
  isClosedCheckbox,
  computeHiddenIndices,
  computeDisplayItems,
  computeDisplayItemsForHopper,
  computeCompletedDisplay,
  sortCompletedToBottom,
  sortCompletedToBottomIndexed,
  nearestVisibleLine,
} from '../../editor/CompletedLineUtils'

describe('isClosedCheckbox', () => {
  it('returns true for checked line', () => {
    expect(isClosedCheckbox('☑ Done')).toBe(true)
  })

  it('returns true for cancelled line', () => {
    expect(isClosedCheckbox('⊘ Abandoned')).toBe(true)
  })

  it('returns true for indented checked line', () => {
    expect(isClosedCheckbox('\t\t☑ Done')).toBe(true)
  })

  it('returns true for indented cancelled line', () => {
    expect(isClosedCheckbox('\t\t⊘ Abandoned')).toBe(true)
  })

  it('returns true for implied-complete line (hidden/faded like ☑)', () => {
    expect(isClosedCheckbox('▣ Implied')).toBe(true)
    expect(isClosedCheckbox('\t\t▣ Implied')).toBe(true)
  })

  it('returns false for unchecked line', () => {
    expect(isClosedCheckbox('☐ Todo')).toBe(false)
  })

  it('returns false for plain line', () => {
    expect(isClosedCheckbox('Plain text')).toBe(false)
  })

  it('returns false for empty line', () => {
    expect(isClosedCheckbox('')).toBe(false)
  })
})

describe('computeHiddenIndices', () => {
  it('showCompleted true returns empty set', () => {
    const lines = ['Title', '☑ Done', '☐ Active']
    expect(computeHiddenIndices(lines, true)).toEqual(new Set())
  })

  it('no checked lines returns empty set', () => {
    const lines = ['Title', '☐ Active', '• Bullet']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set())
  })

  it('checked line is hidden', () => {
    const lines = ['Title', '☑ Done', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([1]))
  })

  it('cancelled line is hidden uniformly with checked (#1)', () => {
    const lines = ['Title', '⊘ Abandoned', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([1]))
  })

  it('cancelled line with children hides entire subtree', () => {
    const lines = ['Title', '⊘ Abandoned', '\tChild 1', '\tChild 2', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([1, 2, 3]))
  })

  it('checked line with children hides entire subtree', () => {
    const lines = ['Title', '☑ Done', '\tChild 1', '\tChild 2', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([1, 2, 3]))
  })

  it('nested checked hides subtree', () => {
    const lines = ['Title', 'Parent', '\t☑ Done', '\t\tGrandchild', '\tSibling']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([2, 3]))
  })

  it('title line is never hidden even if checked', () => {
    const lines = ['☑ Checked Title', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set())
  })

  it('multiple checked lines with children', () => {
    const lines = ['Title', '☑ Done1', '\tChild1', '☑ Done2', '\tChild2', '☐ Active']
    expect(computeHiddenIndices(lines, false)).toEqual(new Set([1, 2, 3, 4]))
  })
})

describe('computeDisplayItems', () => {
  it('showCompleted true returns all visible lines', () => {
    const lines = ['Title', '☑ Done', '☐ Active']
    const items = computeDisplayItems(lines, true)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      { type: 'visible', realIndex: 2 },
    ])
  })

  it('hidden lines produce placeholder with correct count', () => {
    const lines = ['Title', '☑ Done1', '☑ Done2', '☐ Active']
    const items = computeDisplayItems(lines, false)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'placeholder', count: 2, indentLevel: 0, startIndex: 1, endIndex: 2 },
      { type: 'visible', realIndex: 3 },
    ])
  })

  it('placeholder counts only top-level hidden items', () => {
    const lines = ['Title', '☑ Done', '\tChild1', '\tChild2', '☐ Active']
    const items = computeDisplayItems(lines, false)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'placeholder', count: 1, indentLevel: 0, startIndex: 1, endIndex: 3 },
      { type: 'visible', realIndex: 4 },
    ])
  })

  it('indented placeholder has correct indent level', () => {
    const lines = ['Title', 'Parent', '\t☑ Done', '\t☐ Active']
    const items = computeDisplayItems(lines, false)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      { type: 'placeholder', count: 1, indentLevel: 1, startIndex: 2, endIndex: 2 },
      { type: 'visible', realIndex: 3 },
    ])
  })

  it('splits a contiguous hidden run that spans two indent groups', () => {
    // Repro of a real note: a bullet's completed children (indent 1), immediately followed by the root's
// completed children (indent 0), with nothing visible between them.
    const lines = [
      'Title',
      '• Shopping',
      '\t☑ Groceries',
      '\t\t☑ Milk',
      '\t☑ Electronics',
      '☑ Pay rent',
      '☑ Enroll',
    ]
    const items = computeDisplayItems(lines, false)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      // Shopping's 2 completed children (Groceries, Electronics); Milk subsumed.
      { type: 'placeholder', count: 2, indentLevel: 1, startIndex: 2, endIndex: 4 },
      // Root's 2 completed children.
      { type: 'placeholder', count: 2, indentLevel: 0, startIndex: 5, endIndex: 6 },
    ])
  })

  it('subsumes deeper hidden lines into the shallower group (no false split)', () => {
    // A completed top-level item with completed children: still ONE placeholder
    // at indent 0 counting only the top-level item (children are its subtree).
    const lines = ['Title', '☑ Parent', '\t☑ Child', '\t\t☑ Grandchild']
    const items = computeDisplayItems(lines, false)
    expect(items).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'placeholder', count: 1, indentLevel: 0, startIndex: 1, endIndex: 3 },
    ])
  })

})

describe('computeCompletedDisplay (main + embedded, single-sourced)', () => {
  const lines = ['Title', '☑ Done', '☐ Active']
  const rawHidden = new Set([1]) // the checked "Done" line

  it('without recently-checked: the completed line collapses into a placeholder', () => {
    const { effectiveHidden, fadedIndices, displayItems } = computeCompletedDisplay(
      rawHidden, new Set(), lines, false,
    )
    expect(effectiveHidden).toEqual(new Set([1]))
    expect(fadedIndices).toEqual(new Set())
    expect(displayItems.some((it) => it.type === 'placeholder')).toBe(true)
    expect(displayItems.some((it) => it.type === 'visible' && it.realIndex === 1)).toBe(false)
  })

  it('a recently-checked line stays visible and faded (grayed until save) — the embedded-note bug', () => {
    const { effectiveHidden, fadedIndices, displayItems } = computeCompletedDisplay(
      rawHidden, new Set([1]), lines, false,
    )
    expect(effectiveHidden.has(1)).toBe(false) // kept visible for logic + render
    expect(fadedIndices.has(1)).toBe(true) // rendered grayed
    expect(displayItems.some((it) => it.type === 'visible' && it.realIndex === 1)).toBe(true)
    expect(displayItems.some((it) => it.type === 'placeholder')).toBe(false)
  })

  it('hopper mode ignores recently-checked (its window is frozen until save)', () => {
    const { effectiveHidden, fadedIndices } = computeCompletedDisplay(
      rawHidden, new Set([1]), lines, true,
    )
    expect(effectiveHidden).toEqual(rawHidden)
    expect(fadedIndices).toEqual(new Set())
  })
})

describe('computeDisplayItemsForHopper', () => {
  it('consolidates INTERSPERSED hidden items into ONE trailing placeholder (no mid-list split)', () => {
    // label, then a visible task, a hidden checked sibling BETWEEN visibles,
    // two more visible tasks, then two hidden deferred tasks. The per-run
    // algorithm would emit a mid-list "(1 more)" + a trailing "(2 more)"; the
    // hopper must show a single trailing "(3 more)".
    const lines = ['Other', '\t☐ Corn', '\t☑ Done', '\t☐ Cheese', '\t☐ Chicken', '\t☐ Def1', '\t☐ Def2']
    const hidden = new Set([2, 5, 6])
    expect(computeDisplayItemsForHopper(lines, hidden)).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      { type: 'visible', realIndex: 3 },
      { type: 'visible', realIndex: 4 },
      { type: 'placeholder', count: 3, indentLevel: 1, startIndex: 2, endIndex: 6 },
    ])
  })

  it('counts only top-level hidden items; deeper hidden descendants are subsumed', () => {
    const lines = ['Other', '\t☐ A', '\t☑ B', '\t\t☑ B1']
    const hidden = new Set([2, 3])
    expect(computeDisplayItemsForHopper(lines, hidden)).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      { type: 'placeholder', count: 1, indentLevel: 1, startIndex: 2, endIndex: 3 },
    ])
  })

  it('no placeholder when nothing is hidden', () => {
    const lines = ['Other', '\t☐ A', '\t☐ B']
    expect(computeDisplayItemsForHopper(lines, new Set())).toEqual([
      { type: 'visible', realIndex: 0 },
      { type: 'visible', realIndex: 1 },
      { type: 'visible', realIndex: 2 },
    ])
  })
})

describe('sortCompletedToBottom', () => {
  it('empty input returns empty', () => {
    expect(sortCompletedToBottom([])).toEqual([])
  })

  it('single line returns unchanged', () => {
    expect(sortCompletedToBottom(['Title'])).toEqual(['Title'])
  })

  it('no checked lines returns unchanged', () => {
    const lines = ['Title', '☐ A', '☐ B']
    expect(sortCompletedToBottom(lines)).toEqual(lines)
  })

  it('checked lines move to bottom', () => {
    const lines = ['Title', '☑ Done', '☐ Active']
    expect(sortCompletedToBottom(lines)).toEqual(['Title', '☐ Active', '☑ Done'])
  })

  it('cancelled lines move to bottom uniformly with checked (#1)', () => {
    const lines = ['Title', '⊘ Abandoned', '☐ Active']
    expect(sortCompletedToBottom(lines)).toEqual(['Title', '☐ Active', '⊘ Abandoned'])
  })

  it('checked and cancelled both sort below open items, preserving order among closed', () => {
    const lines = ['Title', '☑ Done', '☐ Active', '⊘ Abandoned']
    expect(sortCompletedToBottom(lines)).toEqual(['Title', '☐ Active', '☑ Done', '⊘ Abandoned'])
  })

  it('multiple checked and unchecked sort correctly', () => {
    const lines = ['Title', '☑ Done A', '☐ Active B', '☐ Active C', '☑ Done D']
    expect(sortCompletedToBottom(lines)).toEqual([
      'Title',
      '☐ Active B',
      '☐ Active C',
      '☑ Done A',
      '☑ Done D',
    ])
  })

  it('checked subtrees stay intact', () => {
    const lines = ['Title', '☑ Done', '\tChild', '☐ Active']
    expect(sortCompletedToBottom(lines)).toEqual(['Title', '☐ Active', '☑ Done', '\tChild'])
  })

  it('nested levels sort independently', () => {
    const lines = ['Title', 'Parent', '\t☑ Done child', '\t☐ Active child']
    expect(sortCompletedToBottom(lines)).toEqual([
      'Title',
      'Parent',
      '\t☐ Active child',
      '\t☑ Done child',
    ])
  })

  it('empty lines act as barriers', () => {
    const lines = ['Title', '☑ Done A', '☐ Active B', '', '☑ Done C', '☐ Active D']
    expect(sortCompletedToBottom(lines)).toEqual([
      'Title',
      '☐ Active B',
      '☑ Done A',
      '',
      '☐ Active D',
      '☑ Done C',
    ])
  })

  it('already sorted is idempotent', () => {
    const lines = ['Title', '☐ Active', '☑ Done']
    expect(sortCompletedToBottom(lines)).toEqual(lines)
  })

  it('deep nesting sorts at each level', () => {
    const lines = [
      'Title',
      'Parent',
      '\tChild',
      '\t\t☑ Done grandchild',
      '\t\t☐ Active grandchild',
    ]
    expect(sortCompletedToBottom(lines)).toEqual([
      'Title',
      'Parent',
      '\tChild',
      '\t\t☐ Active grandchild',
      '\t\t☑ Done grandchild',
    ])
  })
})

describe('sortCompletedToBottomIndexed', () => {
  it('empty input returns empty', () => {
    expect(sortCompletedToBottomIndexed([])).toEqual([])
  })

  it('single line returns identity', () => {
    expect(sortCompletedToBottomIndexed(['Title'])).toEqual([0])
  })

  it('no checked lines returns identity', () => {
    const lines = ['Title', '☐ A', '☐ B']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 1, 2])
  })

  it('checked lines move to bottom', () => {
    const lines = ['Title', '☑ Done', '☐ Active']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 2, 1])
  })

  it('multiple checked and unchecked', () => {
    const lines = ['Title', '☑ Done A', '☐ Active B', '☐ Active C', '☑ Done D']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 2, 3, 1, 4])
  })

  it('checked subtrees stay intact', () => {
    const lines = ['Title', '☑ Done', '\tChild', '☐ Active']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 3, 1, 2])
  })

  it('nested levels sort independently', () => {
    const lines = ['Title', 'Parent', '\t☑ Done child', '\t☐ Active child']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 1, 3, 2])
  })

  it('empty lines act as barriers', () => {
    const lines = ['Title', '☑ Done A', '☐ Active B', '', '☑ Done C', '☐ Active D']
    expect(sortCompletedToBottomIndexed(lines)).toEqual([0, 2, 1, 3, 5, 4])
  })

  it('permutation produces same text as sortCompletedToBottom', () => {
    const lines = ['Title', '☑ Done A', '☐ Active B', 'Parent', '\t☑ Child done', '\t☐ Child active']
    const sortedTexts = sortCompletedToBottom(lines)
    const permutation = sortCompletedToBottomIndexed(lines)
    const textsFromPermutation = permutation.map((i) => lines[i])
    expect(textsFromPermutation).toEqual(sortedTexts)
  })
})

describe('nearestVisibleLine', () => {
  it('returns same index if not hidden', () => {
    expect(nearestVisibleLine(['a', 'b', 'c'], 2, new Set())).toBe(2)
  })

  it('prefers line above', () => {
    const lines = ['Title', 'Visible', '☑ Hidden', 'Below']
    expect(nearestVisibleLine(lines, 2, new Set([2]))).toBe(1)
  })

  it('falls back to line below', () => {
    const lines = ['☑ Hidden', '☑ Hidden2', 'Visible']
    expect(nearestVisibleLine(lines, 0, new Set([0, 1]))).toBe(2)
  })

  it('returns 0 when all hidden', () => {
    const lines = ['a', 'b']
    expect(nearestVisibleLine(lines, 1, new Set([0, 1]))).toBe(0)
  })
})

// A row's gutter box looks as dim as the row: faded and closed rows by opacity, and future rows
// (greyed by text colour) too.
describe('rowGutterOpacity', () => {
  it('dims the box for every row that looks dimmed', () => {
    expect(rowGutterOpacity(false, '☐ Active', false)).toBe(1)
    expect(rowGutterOpacity(true, '☐ Dimmed or hidden', false)).toBe(0.4)
    expect(rowGutterOpacity(false, '☑ Done', false)).toBe(0.55)
    expect(rowGutterOpacity(false, '☐ Future', true)).toBeLessThan(1)
  })
})
