import { describe, it, expect } from 'vitest'
import { LineState } from '../../editor/LineState'
import { getIndentLevel, getLogicalBlock } from '../../editor/IndentationUtils'
import { findMoveUpTarget, findMoveDownTarget, getMoveTarget, wouldOrphanChildren } from '../../editor/MoveTargetFinder'
import { calculateMove } from '../../editor/MoveExecutor'
import { getSelectedLineRange } from '../../editor/SelectionCoordinates'
import { SELECTION_NONE } from '../../editor/EditorSelection'
import { tabDepth, deriveParentsFromDepths } from '../../editor/deriveParentBranchIds'

// Post-flip, runtime text is tab-free and outline depth lives in
// `parentBranchId`. Fixtures here are still written with tab prefixes for
// readability; seedStructure translates those tabs into structural pointers
// (seeding a head branchId per line, deriving each line's positional parent
// from its tab depth) and then strips the tabs from the runtime text.
function seedStructure(lines: LineState[]): LineState[] {
  lines.forEach((l, i) => { if (l.branchIds.length === 0) l.branchIds = [`seed${i}`] })
  const parents = deriveParentsFromDepths(lines, lines.map((l) => tabDepth(l.text)))
  lines.forEach((l, i) => { l.parentBranchId = parents[i] ?? null })
  lines.forEach((l) => l.updateFull(l.text.replace(/^\t+/, ''), 0))
  return lines
}

function makeLines(...texts: string[]): LineState[] {
  return seedStructure(texts.map((t) => new LineState(t)))
}

describe('getIndentLevel', () => {
  it('plain text has indent 0', () => {
    const lines = makeLines('hello')
    expect(getIndentLevel(lines, 0)).toBe(0)
  })

  it('empty text has indent 0', () => {
    const lines = makeLines('')
    expect(getIndentLevel(lines, 0)).toBe(0)
  })

  it('tabs give indent level', () => {
    // Post-flip a single line is always depth 0; outline depth comes from the
    // parentBranchId chain, and line 0 is the note root. Use a contiguous
    // fixture: root(0) \u2192 one is top-level(0) \u2192 hello is one level deeper(1).
    const lines = makeLines('root', '\tone', '\t\thello')
    expect(getIndentLevel(lines, 2)).toBe(1)
  })

  it('tab + bullet', () => {
    // Nesting depth is structural, independent of the bullet prefix in the
    // text. 'bullet' is a top-level child of the root line \u2192 indent level 0.
    const lines = makeLines('root', '\t\u2022 bullet', '\t\t\u2022 hello')
    expect(getIndentLevel(lines, 2)).toBe(1)
  })

  it('invalid index returns 0', () => {
    const lines = makeLines('hello')
    expect(getIndentLevel(lines, 5)).toBe(0)
  })
})

describe('getLogicalBlock', () => {
  // Post-flip, line 0 is the note root and its tab-1 lines are top-level
  // (depth 0). To express a "parent whose block includes deeper children" the
  // parent itself must be top-level (a tab-1 child of the root) and the children
  // one tab deeper. Each fixture below therefore carries an explicit 'Root'.
  it('single line block', () => {
    const lines = makeLines('Root', '\ta', '\tb', '\tc')
    expect(getLogicalBlock(lines, 2)).toEqual([2, 2])
  })

  it('includes deeper children', () => {
    const lines = makeLines('Root', '\tparent', '\t\tchild1', '\t\tchild2', '\tsibling')
    expect(getLogicalBlock(lines, 1)).toEqual([1, 3])
  })

  it('nested blocks', () => {
    const lines = makeLines('Root', '\ta', '\t\tb', '\t\t\tc', '\t\td', '\te')
    expect(getLogicalBlock(lines, 1)).toEqual([1, 4])
  })

  it('stops at same indent level', () => {
    const lines = makeLines('Root', '\ta', '\t\tb', '\tc', '\t\td')
    expect(getLogicalBlock(lines, 1)).toEqual([1, 2])
  })

  it('handles empty lines in block', () => {
    // Empty lines are indent 0 (they never become parents), so they break the block.
    const lines = makeLines('Root', '\ta', '\t\tb', '', '\t\td')
    expect(getLogicalBlock(lines, 1)).toEqual([1, 2])
  })
})

describe('getSelectedLineRange', () => {
  it('no selection returns focused line', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(getSelectedLineRange(lines, SELECTION_NONE, 1)).toEqual([1, 1])
  })

  it('returns range of selected lines', () => {
    const lines = makeLines('abc', 'def', 'ghi')
    // Select from middle of line 0 to middle of line 2: "bc\ndef\ng"
    expect(getSelectedLineRange(lines, { start: 1, end: 9 }, 0)).toEqual([0, 2])
  })

  it('adjusts end line when selection ends at line boundary', () => {
    const lines = makeLines('abc', 'def', 'ghi')
    // Select "abc\n" = 0 to 4, end is at start of line 1
    expect(getSelectedLineRange(lines, { start: 0, end: 4 }, 0)).toEqual([0, 0])
  })
})

describe('findMoveUpTarget', () => {
  it('returns null when at first line', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(findMoveUpTarget(lines, 0, 0)).toBeNull()
  })

  it('simple move up', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(findMoveUpTarget(lines, 1, 1)).toBe(0)
  })

  it('hops over block', () => {
    // Root, a (top-level) + its children b,c, then d (top-level). Moving 'd'
    // (index 3) up should hop over a's block [1,3] and land at index 1.
    const lines = makeLines('Root', 'a', '\tb', '\tc', 'd')
    expect(findMoveUpTarget(lines, 4, 4)).toBe(1)
  })
})

describe('findMoveDownTarget', () => {
  it('returns null when at last line', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(findMoveDownTarget(lines, 2, 2)).toBeNull()
  })

  it('simple move down', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(findMoveDownTarget(lines, 0, 0)).toBe(2) // insert after line 1
  })

  it('hops over block', () => {
    // Root, a (top-level), b (top-level) + its children c,d. Moving 'a'
    // (index 1) down should hop over b's block [2,4] and land after it.
    const lines = makeLines('Root', 'a', 'b', '\tc', '\td')
    expect(findMoveDownTarget(lines, 1, 1)).toBe(5)
  })
})

describe('getMoveTarget', () => {
  it('with selection uses selected range', () => {
    const lines = makeLines('a', 'b', 'c')
    const sel = { start: 0, end: 1 } // selects line 0
    const target = getMoveTarget(lines, true, sel, 0, false)
    expect(target).not.toBeNull()
  })

  it('without selection uses logical block', () => {
    const lines = makeLines('Root', 'a', '\tb', 'c')
    const target = getMoveTarget(lines, false, SELECTION_NONE, 1, false)
    // Block of 'a' is [1,2] (a + child b), move down target should be after 'c'.
    expect(target).toBe(4)
  })
})

describe('wouldOrphanChildren', () => {
  // Post-flip, text is tab-free and line 0 is the root. Selection offsets below
  // are computed over the tab-free runtime text.
  it('returns false without selection', () => {
    const lines = makeLines('Root', 'a', '\tb', 'c')
    expect(wouldOrphanChildren(lines, false, SELECTION_NONE, 1)).toBe(false)
  })

  it('returns true when selection excludes children', () => {
    const lines = makeLines('Root', 'parent', '\tchild1', '\tchild2')
    // Runtime text: "Root\nparent\nchild1\nchild2". Select only 'parent'
    // (line 1, offsets 5..11), leaving its children — they would be orphaned.
    const sel = { start: 5, end: 11 }
    expect(wouldOrphanChildren(lines, true, sel, 1)).toBe(true)
  })

  it('returns false when selection includes all children', () => {
    const lines = makeLines('Root', 'parent', '\tchild1', '\tchild2')
    // Select parent + both children (lines 1..3): offsets 5..end.
    const sel = { start: 5, end: 100 }
    expect(wouldOrphanChildren(lines, true, sel, 1)).toBe(false)
  })

  it('returns false when selecting a single indented line with no children after', () => {
    // Root, a (top-level) + child b. Select only 'b' (line 2, indent 1). It has
    // no children after it, and it's the only selected line, so nothing is
    // orphaned.
    const lines = makeLines('Root', 'a', '\tb')
    // Runtime text: "Root\na\nb". Line 2 ('b') spans offsets 7..8.
    const sel = { start: 7, end: 8 }
    expect(wouldOrphanChildren(lines, true, sel, 2)).toBe(false)
  })
})

describe('calculateMove (moveLinesInternal)', () => {
  it('single line move up', () => {
    const lines = makeLines('a', 'b', 'c')
    const result = calculateMove(lines, 1, 1, 0, 1, null)
    expect(result).not.toBeNull()
    expect(result!.newLines).toEqual(['b', 'a', 'c'])
  })

  it('single line move down', () => {
    const lines = makeLines('a', 'b', 'c')
    const result = calculateMove(lines, 0, 0, 2, 0, null)
    expect(result).not.toBeNull()
    expect(result!.newLines).toEqual(['b', 'a', 'c'])
  })

  it('block move up', () => {
    // calculateMove is a pure text/order permutation; post-flip runtime text is
    // tab-free (depth lives in parentBranchId, which calculateMove doesn't touch).
    const lines = makeLines('a', 'b', '\tc')
    const result = calculateMove(lines, 1, 2, 0, 1, null)
    expect(result).not.toBeNull()
    expect(result!.newLines).toEqual(['b', 'c', 'a'])
  })

  it('block move down', () => {
    const lines = makeLines('a', '\tb', 'c')
    const result = calculateMove(lines, 0, 1, 3, 0, null)
    expect(result).not.toBeNull()
    expect(result!.newLines).toEqual(['c', 'a', 'b'])
  })

  it('invalid range returns null', () => {
    const lines = makeLines('a', 'b')
    expect(calculateMove(lines, -1, 0, 1, 0, null)).toBeNull()
    expect(calculateMove(lines, 0, 5, 1, 0, null)).toBeNull()
  })

  it('target within source returns null', () => {
    const lines = makeLines('a', 'b', 'c')
    expect(calculateMove(lines, 0, 2, 1, 0, null)).toBeNull()
  })

  it('adjusts focused line when within source', () => {
    const lines = makeLines('a', 'b', 'c')
    const result = calculateMove(lines, 1, 1, 0, 1, null)
    expect(result).not.toBeNull()
    expect(result!.newFocusedLineIndex).toBe(0)
  })

  it('adjusts focused line when outside source', () => {
    const lines = makeLines('a', 'b', 'c')
    // Move line 0 to after line 2 (target=3), focused on line 1
    const result = calculateMove(lines, 0, 0, 3, 1, null)
    expect(result).not.toBeNull()
    // Line 1 (b) moves to index 0
    expect(result!.newFocusedLineIndex).toBe(0)
  })

  it('updates selection during move', () => {
    const lines = makeLines('abc', 'def', 'ghi')
    const sel = { start: 0, end: 3 } // selects "abc"
    const result = calculateMove(lines, 0, 0, 2, 0, sel)
    expect(result).not.toBeNull()
    expect(result!.newSelection).not.toBeNull()
  })
})

describe('findMoveUpTarget with hiddenIndices', () => {
  it('skips hidden lines when scanning backward', () => {
    // Lines: a, ☑ done, b  — hide index 1
    const lines = makeLines('a', '☑ done', 'b')
    const hidden = new Set([1])
    expect(findMoveUpTarget(lines, 2, 2, hidden)).toBe(0)
  })

  it('returns null when all lines above are hidden', () => {
    const lines = makeLines('title', '☑ done1', '☑ done2', 'active')
    const hidden = new Set([1, 2])
    // Line 3 trying to move up, lines 1-2 are hidden, line 0 is at same indent (valid)
    expect(findMoveUpTarget(lines, 3, 3, hidden)).toBe(0)
  })

  it('returns null when only line 0 remains and target is hidden', () => {
    const lines = makeLines('☑ done', 'active')
    const hidden = new Set([0])
    expect(findMoveUpTarget(lines, 1, 1, hidden)).toBeNull()
  })

  it('skips hidden block including children', () => {
    // Lines: a, ☑ parent, \tchild, b — hide indices 1,2
    const lines = makeLines('a', '☑ parent', '\tchild', 'b')
    const hidden = new Set([1, 2])
    expect(findMoveUpTarget(lines, 3, 3, hidden)).toBe(0)
  })
})

describe('findMoveDownTarget with hiddenIndices', () => {
  it('skips hidden lines when scanning forward', () => {
    const lines = makeLines('a', '☑ done', 'b')
    const hidden = new Set([1])
    expect(findMoveDownTarget(lines, 0, 0, hidden)).toBe(3)
  })

  it('returns null when all lines below are hidden', () => {
    const lines = makeLines('active', '☑ done1', '☑ done2')
    const hidden = new Set([1, 2])
    expect(findMoveDownTarget(lines, 0, 0, hidden)).toBeNull()
  })

  it('skips hidden block and finds target after it', () => {
    const lines = makeLines('a', '☑ parent', '\tchild', 'b')
    const hidden = new Set([1, 2])
    // Moving 'a' down should skip hidden 1,2 and land after 'b'
    expect(findMoveDownTarget(lines, 0, 0, hidden)).toBe(4)
  })
})

describe('findMoveUpTarget skips hidden block above visible target', () => {
  it('jumps past hidden block between visible lines', () => {
    // Lines: unchecked, ☑ done1, ☑ done2, empty, unchecked2
    // Moving unchecked2 up should land above the hidden block, not between it and the empty line
    const lines = makeLines('unchecked1', '☑ done1', '☑ done2', '', 'unchecked2')
    const hidden = new Set([1, 2])
    expect(findMoveUpTarget(lines, 4, 4, hidden)).toBe(1)
  })

  it('skips hidden block at same indent as mover', () => {
    // Lines: ☐ parent (indent 1), ☑ child (hidden, indent 1), Root (indent 0), ☐ mover (indent 1)
    // Moving mover (indent 1) up past Root should also skip hidden ☑ child (indent 1)
    // so unchecked items end up above completed items (matching sort-on-save order)
    const lines = makeLines('\t☐ parent', '\t☑ child', 'Root', '\t☐ mover')
    const hidden = new Set([1])
    expect(findMoveUpTarget(lines, 3, 3, hidden)).toBe(1)
  })

  it('skips hidden block with children above visible target', () => {
    // Lines: unchecked, ☑ parent, \tchild (both hidden), empty, unchecked2
    const lines = makeLines('unchecked1', '☑ parent', '\tchild', '', 'unchecked2')
    const hidden = new Set([1, 2])
    expect(findMoveUpTarget(lines, 4, 4, hidden)).toBe(1)
  })
})

describe('findMoveDownTarget does not expand shallower target block', () => {
  // Post-flip the mover must be a genuine indent-1 line, so it needs a
  // top-level parent (A) above it; line 0 is the note root.
  it('slots in right after shallower target', () => {
    // Root, A (top-level), \tL1 (indent 1, moving), B (top-level target), \tL3
    // (B's child). Moving L1 down past B should land right after B (index 4),
    // not jump past L3.
    const lines = makeLines('Root', 'A', '\tL1', 'B', '\tL3')
    expect(findMoveDownTarget(lines, 2, 2)).toBe(4)
  })

  it('does not jump past multiple children of shallower target', () => {
    const lines = makeLines('Root', 'A', '\tL1', 'B', '\tL3', '\tL4', '\tL5')
    expect(findMoveDownTarget(lines, 2, 2)).toBe(4)
  })
})

describe('findMoveDownTarget does not jump past hidden block at same indent as mover', () => {
  it('stops at hidden lines at same indent as mover', () => {
    // Root, A (top-level), \tL1 (indent 1, moving), B (top-level), then two
    // hidden ☑ children of B at indent 1. Moving L1 down should land right after
    // B (index 4), not past the hidden block.
    const lines = makeLines('Root', 'A', '\tL1', 'B', '\t☑ done1', '\t☑ done2')
    const hidden = new Set([4, 5])
    expect(findMoveDownTarget(lines, 2, 2, hidden)).toBe(4)
  })

  it('includes hidden children deeper than mover in block', () => {
    // Root, A (top-level, moving), B (top-level), \t☑ hidden (B's indent-1
    // child). The hidden child is deeper than mover A — it belongs to B's block
    // and A must hop the whole block, landing at the end (index 4).
    const lines = makeLines('Root', 'A', 'B', '\t☑ hidden')
    const hidden = new Set([3])
    expect(findMoveDownTarget(lines, 1, 1, hidden)).toBe(4)
  })
})

describe('findMoveUpTarget skips hidden block at same indent with no visible anchor', () => {
  it('skips hidden block when no visible line anchors it from above', () => {
    // Lines: \t☑ done1 (hidden), \t☑ done2 (hidden), B (indent 0), \tC (indent 1, moving)
    // Moving C up past B should also skip the hidden block (same indent as mover)
    const lines = makeLines('\t☑ done1', '\t☑ done2', 'B', '\tC')
    const hidden = new Set([0, 1])
    expect(findMoveUpTarget(lines, 3, 3, hidden)).toBe(0)
  })

  it('does not skip hidden block deeper than mover', () => {
    // Root, A (top-level), \t☑ hidden (A's indent-1 child, hidden), B
    // (top-level), C (top-level, moving). The hidden block is DEEPER than the
    // mover, so moving C up past B must stop after B (index 3) and NOT skip the
    // deeper hidden block above it.
    const lines = makeLines('Root', 'A', '\t☑ hidden', 'B', 'C')
    const hidden = new Set([2])
    expect(findMoveUpTarget(lines, 4, 4, hidden)).toBe(3)
  })
})

describe('findMoveDownTarget does not expand block through hidden siblings', () => {
  it('stops block expansion at hidden sibling', () => {
    // Lines: unchecked1, unchecked2, ☑ done1, ☑ done2, empty
    // Moving unchecked1 down should swap with unchecked2, not jump past hidden lines
    const lines = makeLines('unchecked1', 'unchecked2', '☑ done1', '☑ done2', '')
    const hidden = new Set([2, 3])
    expect(findMoveDownTarget(lines, 0, 0, hidden)).toBe(2)
  })

  it('still includes visible children in block expansion', () => {
    // Lines: unchecked1, unchecked2, \tchild, ☑ done (hidden), empty
    // Moving unchecked1 down should swap past unchecked2 + its child, stop at hidden sibling
    const lines = makeLines('unchecked1', 'unchecked2', '\tchild', '☑ done', '')
    const hidden = new Set([3])
    expect(findMoveDownTarget(lines, 0, 0, hidden)).toBe(3)
  })
})

describe('getMoveTarget with hiddenIndices', () => {
  it('uses hiddenIndices for move up', () => {
    const lines = makeLines('a', '☑ done', 'b')
    const hidden = new Set([1])
    const target = getMoveTarget(lines, false, SELECTION_NONE, 2, true, hidden)
    expect(target).toBe(0)
  })

  it('uses hiddenIndices for move down', () => {
    const lines = makeLines('a', '☑ done', 'b')
    const hidden = new Set([1])
    const target = getMoveTarget(lines, false, SELECTION_NONE, 0, false, hidden)
    expect(target).toBe(3)
  })
})

describe('empty line handling in moves', () => {
  it('empty lines have indent 0 and affect block boundaries', () => {
    const lines = makeLines('a', '', 'b')
    // Empty line breaks block
    expect(getLogicalBlock(lines, 0)).toEqual([0, 0])
  })
})
