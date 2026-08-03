import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { UndoManager } from '../../editor/UndoManager'
import { executePaste } from '../../editor/PasteHandler'
import { parseInternalLines } from '../../editor/ClipboardParser'
import { SELECTION_NONE } from '../../editor/EditorSelection'
import { matchLinesToIds } from '../../data/NoteRepository'
import { isSentinelBranchId, originOfSentinel } from '../../data/BranchIdSentinel'
import type { NoteLine } from '../../data/Note'

/** True iff the line has no real Firestore id — either empty or only sentinels. */
function hasNoRealNoteId(branchIds: string[]): boolean {
  return branchIds.length === 0 || branchIds.every((id) => isSentinelBranchId(id))
}

// --- Helpers ---

function stateWithNoteLines(
  ...entries: Array<{ text: string; branchIds: string[] }>
): EditorState {
  const state = new EditorState()
  state.initFromNoteLines(entries)
  return state
}

function controllerWithNoteLines(
  ...entries: Array<{ text: string; branchIds: string[] }>
): EditorController {
  const state = stateWithNoteLines(...entries)
  return new EditorController(state)
}

// ==================== LineState branchIds ====================

describe('LineState branchIds', () => {
  it('preserves branchIds from constructor', () => {
    const line = new LineState('Hello', undefined, ['note1'])
    expect(line.branchIds).toEqual(['note1'])
  })

  it('defaults to empty branchIds', () => {
    const line = new LineState('Hello')
    expect(line.branchIds).toEqual([])
  })

  it('preserves multiple branchIds', () => {
    const line = new LineState('Hello', undefined, ['note1', 'note2'])
    expect(line.branchIds).toEqual(['note1', 'note2'])
  })
})

// ==================== EditorState.initFromNoteLines ====================

describe('EditorState.initFromNoteLines', () => {
  it('sets branchIds on each line', () => {
    const state = stateWithNoteLines(
      { text: 'First line', branchIds: ['note1'] },
      { text: 'Second line', branchIds: ['note2'] },
      { text: '', branchIds: [] },
    )

    expect(state.lines.length).toBe(3)
    expect(state.lines[0]!.branchIds).toEqual(['note1'])
    expect(state.lines[1]!.branchIds).toEqual(['note2'])
    expect(state.lines[2]!.branchIds).toEqual([])
  })

  it('resets focus and selection', () => {
    const state = new EditorState()
    state.focusedLineIndex = 5
    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
    ])

    expect(state.focusedLineIndex).toBe(0)
    expect(state.hasSelection).toBe(false)
  })
})

// ==================== updateFromText preserves branchIds ====================

describe('updateFromText preserves branchIds', () => {
  it('preserves branchIds via exact content match', () => {
    const state = stateWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
    )

    // Reorder: B, A, C
    state.updateFromText('Line B\nLine A\nLine C')

    // parentId ('noteA') is enforced as first element on line 0
    expect(state.lines[0]!.branchIds).toEqual(['noteA', 'noteB'])
    expect(state.lines[1]!.branchIds).toEqual(['noteA'])
    expect(state.lines[2]!.branchIds).toEqual(['noteC'])
  })

  it('uses positional fallback for modified lines', () => {
    const state = stateWithNoteLines(
      { text: 'Original', branchIds: ['note1'] },
      { text: 'Line B', branchIds: ['note2'] },
    )

    // Modify first line, keep second
    state.updateFromText('Modified\nLine B')

    expect(state.lines[0]!.branchIds).toEqual(['note1']) // positional fallback
    expect(state.lines[1]!.branchIds).toEqual(['note2']) // exact match
  })

  it('gives empty branchIds to new lines', () => {
    const state = stateWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
    )

    state.updateFromText('Line A\nNew line\nAnother new')

    expect(state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(state.lines[1]!.branchIds).toEqual([])
    expect(state.lines[2]!.branchIds).toEqual([])
  })

  it('handles duplicate content lines correctly', () => {
    const state = stateWithNoteLines(
      { text: 'Same', branchIds: ['note1'] },
      { text: 'Same', branchIds: ['note2'] },
      { text: 'Different', branchIds: ['note3'] },
    )

    state.updateFromText('Same\nSame\nDifferent')

    // First "Same" matches first old "Same" (note1), second matches second (note2)
    expect(state.lines[0]!.branchIds).toEqual(['note1'])
    expect(state.lines[1]!.branchIds).toEqual(['note2'])
    expect(state.lines[2]!.branchIds).toEqual(['note3'])
  })
})

// ==================== Split line propagation ====================

describe('splitLine preserves branchIds', () => {
  it('gives branchIds to the longer fragment when splitting in the middle', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello World', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('Hello World', 5) // cursor after "Hello"

    controller.splitLine(controller.state.lines[0]!.effectiveId)

    expect(controller.state.lines[0]!.text).toBe('Hello')
    expect(controller.state.lines[1]!.text).toBe(' World')
    // " World" (6 chars) > "Hello" (5 chars), so after half gets the real id;
    // shorter "Hello" side gets a SPLIT sentinel.
    expect(hasNoRealNoteId(controller.state.lines[0]!.branchIds)).toBe(true)
    expect(controller.state.lines[1]!.branchIds).toEqual(['note1'])
  })

  it('gives new empty line a fresh id when splitting at end', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('Hello', 5) // cursor at end

    controller.splitLine(controller.state.lines[0]!.effectiveId)

    expect(controller.state.lines[0]!.text).toBe('Hello')
    expect(controller.state.lines[0]!.branchIds).toEqual(['note1'])
    // Enter at edge creates a fresh empty line — TYPED sentinel, not SPLIT.
    expect(hasNoRealNoteId(controller.state.lines[1]!.branchIds)).toBe(true)
    expect(controller.state.lines[1]!.branchIds).toHaveLength(1)
    expect(originOfSentinel(controller.state.lines[1]!.branchIds[0]!)).toBe('typed')
  })

  it('gives original empty line a fresh id when splitting at beginning', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('Hello', 0) // cursor at beginning

    controller.splitLine(controller.state.lines[0]!.effectiveId)

    // Enter at edge leaves the original line fresh-empty — TYPED sentinel.
    expect(controller.state.lines[0]!.text).toBe('')
    expect(hasNoRealNoteId(controller.state.lines[0]!.branchIds)).toBe(true)
    expect(controller.state.lines[0]!.branchIds).toHaveLength(1)
    expect(originOfSentinel(controller.state.lines[0]!.branchIds[0]!)).toBe('typed')
    // New line has the content, should keep branchIds
    expect(controller.state.lines[1]!.text).toBe('Hello')
    expect(controller.state.lines[1]!.branchIds).toEqual(['note1'])
  })

  it('gives new empty line a fresh id when splitting prefixed line at end', () => {
    const controller = controllerWithNoteLines(
      { text: '• Content here', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('• Content here', 14) // cursor at end

    controller.splitLine(controller.state.lines[0]!.effectiveId)

    expect(controller.state.lines[0]!.branchIds).toEqual(['note1'])
    expect(hasNoRealNoteId(controller.state.lines[1]!.branchIds)).toBe(true)
    expect(controller.state.lines[1]!.branchIds).toHaveLength(1)
  })

  it('gives original line a fresh id when splitting prefixed line at prefix boundary', () => {
    const controller = controllerWithNoteLines(
      { text: '• Content here', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('• Content here', 2) // cursor after prefix

    controller.splitLine(controller.state.lines[0]!.effectiveId)

    // Original line has just prefix (no content) — gets a SPLIT sentinel.
    expect(hasNoRealNoteId(controller.state.lines[0]!.branchIds)).toBe(true)
    expect(controller.state.lines[0]!.branchIds).toHaveLength(1)
    // New line has the content, should keep branchIds
    expect(controller.state.lines[1]!.branchIds).toEqual(['note1'])
  })
})

// ==================== updateLineContent newline (IME path) ====================

describe('updateLineContent newline assigns branchIds correctly', () => {
  it('gives new empty line a fresh id when newline at end of content', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0

    // IME sends "Hello\n" — newline at end
    controller.updateLineContent(controller.state.lines[0]!.effectiveId, 'Hello\n', 6)

    expect(controller.state.lines[0]!.content).toBe('Hello')
    expect(controller.state.lines[0]!.branchIds).toEqual(['note1'])
    // Empty halves get a SPLIT sentinel under the new empty-line-as-doc model.
    expect(hasNoRealNoteId(controller.state.lines[1]!.branchIds)).toBe(true)
    expect(controller.state.lines[1]!.branchIds).toHaveLength(1)
  })

  it('gives original line a fresh id when newline at beginning of content', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0

    // IME sends "\nHello" — newline at beginning
    controller.updateLineContent(controller.state.lines[0]!.effectiveId, '\nHello', 0)

    expect(controller.state.lines[0]!.content).toBe('')
    // Empty halves get a SPLIT sentinel under the new empty-line-as-doc model.
    expect(hasNoRealNoteId(controller.state.lines[0]!.branchIds)).toBe(true)
    expect(controller.state.lines[0]!.branchIds).toHaveLength(1)
    expect(controller.state.lines[1]!.content).toBe('Hello')
    expect(controller.state.lines[1]!.branchIds).toEqual(['note1'])
  })

  it('gives branchIds to the longer fragment when newline in middle', () => {
    const controller = controllerWithNoteLines(
      { text: 'HelloWorld', branchIds: ['note1'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0

    controller.updateLineContent(controller.state.lines[0]!.effectiveId, 'Hello\nWorld', 5)

    // "Hello" (5 chars) = "World" (5 chars), so before half gets the real id;
    // the other side gets a SPLIT sentinel.
    expect(controller.state.lines[0]!.branchIds).toEqual(['note1'])
    expect(hasNoRealNoteId(controller.state.lines[1]!.branchIds)).toBe(true)
  })
})

// ==================== Merge line propagation ====================

describe('mergeToPreviousLine combines branchIds', () => {
  it('branchIds follow text order (previous line first)', () => {
    const controller = controllerWithNoteLines(
      { text: 'Short', branchIds: ['noteA'] },
      { text: 'Much longer content', branchIds: ['noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 1
    controller.state.lines[1]!.updateFull('Much longer content', 0) // cursor at start

    controller.mergeToPreviousLine(1)

    expect(controller.state.lines[0]!.text).toBe('ShortMuch longer content')
    // branchIds follow text order: previous line (noteA) first
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA', 'noteB'])
  })
})

describe('mergeNextLine combines branchIds', () => {
  it('longer content branchIds come first', () => {
    const controller = controllerWithNoteLines(
      { text: 'Long first line here', branchIds: ['noteA'] },
      { text: 'Short', branchIds: ['noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0
    controller.state.lines[0]!.updateFull('Long first line here', 20) // cursor at end

    controller.mergeNextLine(0)

    expect(controller.state.lines[0]!.text).toBe('Long first line hereShort')
    // noteA had longer content, so it should be first (primary)
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA', 'noteB'])
  })

  it('deduplicates shared branchIds', () => {
    const controller = controllerWithNoteLines(
      { text: 'Line A', branchIds: ['shared', 'noteA'] },
      { text: 'Line B longer', branchIds: ['shared', 'noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 0

    controller.mergeNextLine(0)

    // lineA's branchIds come first (text order); 'shared' appears once
    expect(controller.state.lines[0]!.branchIds).toEqual(['shared', 'noteA', 'noteB'])
  })
})

// ==================== Merge→split round-trip (noteId distribution) ====================

describe('merge then split distributes branchIds by content overlap', () => {
  it('backspace merge then enter restores original branchIds', () => {
    const controller = controllerWithNoteLines(
      { text: 'Hello', branchIds: ['noteA'] },
      { text: 'World', branchIds: ['noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 1
    controller.state.lines[1]!.updateFull('World', 0) // cursor at start

    // Merge: backspace at start of line 1 → merges into line 0
    controller.mergeToPreviousLine(1)
    expect(controller.state.lines[0]!.text).toBe('HelloWorld')
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA', 'noteB'])

    // Split: enter at the original boundary (after "Hello")
    controller.state.lines[0]!.cursorPosition = 5
    controller.splitLine(controller.state.lines[0]!.effectiveId)

    // noteA should stay with "Hello", noteB with "World"
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['noteB'])
  })

  it('merge then split with uneven content distributes correctly', () => {
    const controller = controllerWithNoteLines(
      { text: 'AB', branchIds: ['noteA'] },
      { text: 'CDEFGH', branchIds: ['noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 1
    controller.state.lines[1]!.updateFull('CDEFGH', 0)

    controller.mergeToPreviousLine(1)
    expect(controller.state.lines[0]!.text).toBe('ABCDEFGH')

    // Split at position 3 — noteA's content (2 chars) ends at offset 2,
    // so noteA has 2 chars before split (all of it), noteB has 1 before + 5 after
    controller.state.lines[0]!.cursorPosition = 3
    controller.splitLine(controller.state.lines[0]!.effectiveId)

    // noteA (2 chars, all before split) → before; noteB (6 chars, 1 before + 5 after) → after
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['noteB'])
  })

  it('merge then split at original boundary with prefixed lines', () => {
    const controller = controllerWithNoteLines(
      { text: '\t\u2022 First', branchIds: ['noteA'] },
      { text: '\t\u2022 Second', branchIds: ['noteB'] },
      { text: '', branchIds: [] },
    )
    controller.state.focusedLineIndex = 1
    controller.state.lines[1]!.updateFull('\t\u2022 Second', 0)

    controller.mergeToPreviousLine(1)
    // After merge: "\t• FirstSecond" (content of line 1 appended without its prefix)
    expect(controller.state.lines[0]!.text).toBe('\t\u2022 FirstSecond')

    // Split after "First": prefix is "\t• " (3 chars), so "First" ends at position 8
    controller.state.lines[0]!.cursorPosition = 8
    controller.splitLine(controller.state.lines[0]!.effectiveId)

    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['noteB'])
  })
})

// ==================== Move lines propagation ====================

describe('moveLinesInternal preserves branchIds', () => {
  it('preserves branchIds when moving down', () => {
    const state = stateWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
    )

    // Move line 0 to after line 1 (targetIndex=2)
    state.moveLinesInternal(0, 0, 2)

    expect(state.lines[0]!.text).toBe('Line B')
    expect(state.lines[1]!.text).toBe('Line A')
    expect(state.lines[2]!.text).toBe('Line C')
    expect(state.lines[0]!.branchIds).toEqual(['noteB'])
    expect(state.lines[1]!.branchIds).toEqual(['noteA'])
    expect(state.lines[2]!.branchIds).toEqual(['noteC'])
  })

  it('preserves branchIds when moving up', () => {
    const state = stateWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
    )

    // Move line 2 to position 0
    state.moveLinesInternal(2, 2, 0)

    expect(state.lines[0]!.text).toBe('Line C')
    expect(state.lines[1]!.text).toBe('Line A')
    expect(state.lines[2]!.text).toBe('Line B')
    expect(state.lines[0]!.branchIds).toEqual(['noteC'])
    expect(state.lines[1]!.branchIds).toEqual(['noteA'])
    expect(state.lines[2]!.branchIds).toEqual(['noteB'])
  })

  it('preserves branchIds when moving a range', () => {
    const state = stateWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
      { text: 'Line D', branchIds: ['noteD'] },
    )

    // Move lines 0-1 to after line 2 (targetIndex=3)
    state.moveLinesInternal(0, 1, 3)

    expect(state.lines[0]!.text).toBe('Line C')
    expect(state.lines[1]!.text).toBe('Line A')
    expect(state.lines[2]!.text).toBe('Line B')
    expect(state.lines[3]!.text).toBe('Line D')
    expect(state.lines[0]!.branchIds).toEqual(['noteC'])
    expect(state.lines[1]!.branchIds).toEqual(['noteA'])
    expect(state.lines[2]!.branchIds).toEqual(['noteB'])
    expect(state.lines[3]!.branchIds).toEqual(['noteD'])
  })
})

// ==================== Undo/Redo preserves branchIds ====================

describe('undo/redo preserves branchIds', () => {
  it('undo restores branchIds', () => {
    const state = new EditorState()
    const undoManager = new UndoManager()
    const controller = new EditorController(state, undoManager)

    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
    ])
    undoManager.setBaseline(state.lines, state.focusedLineIndex)
    undoManager.beginEditingLine(state.lines, state.focusedLineIndex, 'l0')

    // Make a change
    state.lines[0]!.updateFull('Modified A', 10)
    controller.commitUndoState()

    // Undo
    controller.undo()

    expect(state.lines[0]!.text).toBe('Line A')
    expect(state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(state.lines[1]!.branchIds).toEqual(['noteB'])
  })

  it('redo restores branchIds', () => {
    const state = new EditorState()
    const undoManager = new UndoManager()
    const controller = new EditorController(state, undoManager)

    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
    ])
    undoManager.setBaseline(state.lines, state.focusedLineIndex)
    undoManager.beginEditingLine(state.lines, state.focusedLineIndex, 'l0')

    // Make a change
    state.lines[0]!.updateFull('Modified A', 10)
    controller.commitUndoState()

    // Undo then redo
    controller.undo()
    controller.redo()

    expect(state.lines[0]!.text).toBe('Modified A')
    expect(state.lines[0]!.branchIds).toEqual(['noteA'])
  })
})

// ==================== Delete selection preserves branchIds ====================

describe('deleteSelection preserves branchIds', () => {
  it('preserves branchIds on surviving lines after deletion', () => {
    const controller = controllerWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
    )

    // Select "Line B\n" and delete
    const startOffset = 'Line A\n'.length
    const endOffset = 'Line A\nLine B\n'.length
    controller.state.setSelection(startOffset, endOffset)
    controller.deleteSelectionWithUndo()

    expect(controller.state.lines.length).toBe(2)
    expect(controller.state.lines[0]!.text).toBe('Line A')
    expect(controller.state.lines[1]!.text).toBe('Line C')
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['noteC'])
  })

  it('preserves branchIds on lines untouched by a multi-line replacement', () => {
    // Historical regression: replaceSelection roundtripped through updateFromText,
    // which reconciled by content match. Duplicate-content siblings (e.g. "• ")
    // would silently lose branchIds on lines the user didn't even touch.
    const controller = controllerWithNoteLines(
      { text: '• alpha', branchIds: ['a'] },
      { text: '• beta', branchIds: ['b'] },
      { text: '• ', branchIds: ['spacer1'] },
      { text: '• gamma', branchIds: ['g'] },
      { text: '• ', branchIds: ['spacer2'] },
    )
    // Replace "alpha" (chars 2..7 of line 0) with "alphabet"
    const start = '• '.length
    const end = '• alpha'.length
    controller.state.setSelection(start, end)
    controller.state.replaceSelectionInternal('alphabet')

    expect(controller.state.lines.map((l) => l.text)).toEqual([
      '• alphabet',
      '• beta',
      '• ',
      '• gamma',
      '• ',
    ])
    // Every non-edited line must keep its noteId exactly — no drift onto
    // a duplicate-content sibling via content-match reconciliation.
    expect(controller.state.lines[0]!.branchIds).toEqual(['a'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['b'])
    expect(controller.state.lines[2]!.branchIds).toEqual(['spacer1'])
    expect(controller.state.lines[3]!.branchIds).toEqual(['g'])
    expect(controller.state.lines[4]!.branchIds).toEqual(['spacer2'])
  })

  it('preserves branchIds when a multi-line selection collapses into one line', () => {
    // Cut across lines, preserving lineA's branchIds (it contributed a prefix).
    const controller = controllerWithNoteLines(
      { text: 'Line A', branchIds: ['noteA'] },
      { text: 'Line B', branchIds: ['noteB'] },
      { text: 'Line C', branchIds: ['noteC'] },
    )
    // Select "e A\nLine B" (mid-lineA to end-of-lineB)
    const startOffset = 'Lin'.length
    const endOffset = 'Line A\nLine B'.length
    controller.state.setSelection(startOffset, endOffset)
    controller.deleteSelectionWithUndo()

    expect(controller.state.lines.map((l) => l.text)).toEqual(['Lin', 'Line C'])
    expect(controller.state.lines[0]!.branchIds).toEqual(['noteA'])
    expect(controller.state.lines[1]!.branchIds).toEqual(['noteC'])
  })
})

// ==================== matchLinesToIds (NoteRepository) ====================

describe('matchLinesToIds integration', () => {
  it('matches reordered lines by content', () => {
    const existing: NoteLine[] = [
      { content: 'Parent', branchId: 'parent1' },
      { content: '\tChild A', branchId: 'childA' },
      { content: '\tChild B', branchId: 'childB' },
    ]
    const newContent = ['Parent', '\tChild B', '\tChild A']

    const result = matchLinesToIds('parent1', existing, newContent)

    expect(result[0]!.branchId).toBe('parent1')
    expect(result[1]!.branchId).toBe('childB')
    expect(result[2]!.branchId).toBe('childA')
  })

  it('assigns a fresh sentinel to genuinely new lines', () => {
    const existing: NoteLine[] = [
      { content: 'Parent', branchId: 'parent1' },
    ]
    const newContent = ['Parent', '\tNew child']

    const result = matchLinesToIds('parent1', existing, newContent)

    expect(result[0]!.branchId).toBe('parent1')
    expect(result[1]!.branchId).toMatch(/^@/)
  })

  it('uses positional fallback for modified lines', () => {
    const existing: NoteLine[] = [
      { content: 'Parent', branchId: 'parent1' },
      { content: '\tOriginal child', branchId: 'child1' },
    ]
    const newContent = ['Parent', '\tModified child']

    const result = matchLinesToIds('parent1', existing, newContent)

    expect(result[0]!.branchId).toBe('parent1')
    expect(result[1]!.branchId).toBe('child1') // positional fallback
  })

  it('ensures first line always gets parentId', () => {
    const existing: NoteLine[] = [
      { content: 'Old parent', branchId: 'parent1' },
      { content: 'New parent', branchId: 'child1' },
    ]
    // Content of line 0 changed to match what was line 1
    const newContent = ['New parent', 'Old parent']

    const result = matchLinesToIds('parent1', existing, newContent)

    // Even though "New parent" exact-matches child1, line 0 must be parent1
    expect(result[0]!.branchId).toBe('parent1')
  })
})

// ==================== Full-line paste preserves branchIds ====================

describe('full-line paste preserves branchIds', () => {
  it('inherits branchIds from deleted lines via content match', () => {
    const lines = [
      new LineState('Line A', undefined, ['noteA']),
      new LineState('Line B', undefined, ['noteB']),
      new LineState('Line C', undefined, ['noteC']),
    ]

    // Select all of lines A and B (full-line selection)
    const selection = { start: 0, end: 'Line A\nLine B\n'.length }
    // Paste back the same content (simulates cut + paste)
    const parsed = parseInternalLines('Line A\nLine B')
    const result = executePaste(lines, 0, selection, parsed)

    expect(result.lines[0]!.branchIds).toEqual(['noteA'])
    expect(result.lines[1]!.branchIds).toEqual(['noteB'])
    expect(result.lines[2]!.branchIds).toEqual(['noteC'])
  })

  it('inherits branchIds from deleted lines via positional fallback', () => {
    const lines = [
      new LineState('Original A', undefined, ['noteA']),
      new LineState('Original B', undefined, ['noteB']),
      new LineState('Line C', undefined, ['noteC']),
    ]

    // Select all of first two lines
    const selection = { start: 0, end: 'Original A\nOriginal B\n'.length }
    // Paste different content (simulates paste of new text over selection)
    const parsed = parseInternalLines('Modified A\nModified B')
    const result = executePaste(lines, 0, selection, parsed)

    // Positional fallback: modified lines inherit from same positions
    expect(result.lines[0]!.branchIds).toEqual(['noteA'])
    expect(result.lines[1]!.branchIds).toEqual(['noteB'])
    expect(result.lines[2]!.branchIds).toEqual(['noteC'])
  })

  it('gives empty branchIds to extra pasted lines beyond deleted range', () => {
    const lines = [
      new LineState('Line A', undefined, ['noteA']),
      new LineState('Line B', undefined, ['noteB']),
    ]

    // Select line A only
    const selection = { start: 0, end: 'Line A\n'.length }
    // Paste two lines where one was selected
    const parsed = parseInternalLines('New 1\nNew 2')
    const result = executePaste(lines, 0, selection, parsed)

    // First pasted line gets noteA (positional), second is new (sentinel).
    expect(result.lines[0]!.branchIds).toEqual(['noteA'])
    expect(hasNoRealNoteId(result.lines[1]!.branchIds)).toBe(true)
    expect(result.lines[2]!.branchIds).toEqual(['noteB'])
  })

  it('cut then full-line paste replaces with same branchIds', () => {
    // Simulates: select lines B,C → cut → select lines D → paste B,C over D
    // The pasted B,C should inherit from deleted D via content matching,
    // but since content differs, positional fallback gives D's noteId to first pasted line

    const lines = [
      new LineState('Line A', undefined, ['noteA']),
      new LineState('Line D', undefined, ['noteD']),
    ]

    // Full-line select Line D, paste Line B and Line C over it
    const selection = { start: 'Line A\n'.length, end: 'Line A\nLine D'.length }
    const parsed = parseInternalLines('Line B\nLine C')
    const result = executePaste(lines, 1, selection, parsed)

    expect(result.lines[0]!.text).toBe('Line A')
    expect(result.lines[0]!.branchIds).toEqual(['noteA'])
    // Line B gets noteD via positional fallback (it replaced Line D's position)
    expect(result.lines[1]!.text).toBe('Line B')
    expect(result.lines[1]!.branchIds).toEqual(['noteD'])
    // Line C is extra — no deleted line to match; paste stamps a sentinel.
    expect(result.lines[2]!.text).toBe('Line C')
    expect(hasNoRealNoteId(result.lines[2]!.branchIds)).toBe(true)
  })

  it('recovers branchIds from cut lines when pasting to a different location', () => {
    // Simulates: cut Line B (with noteB) → paste after Line C
    // The pasted line should recover noteB from the cutLines parameter
    const lines = [
      new LineState('Line A', undefined, ['noteA']),
      new LineState('Line C', undefined, ['noteC']),
      new LineState('', undefined, []),
    ]

    // Cursor on the empty line at end, no selection
    const parsed = parseInternalLines('Line B')
    const cutLines = [new LineState('Line B', undefined, ['noteB'])]
    const result = executePaste(lines, 2, SELECTION_NONE, parsed, cutLines)

    expect(result.lines[0]!.branchIds).toEqual(['noteA'])
    expect(result.lines[1]!.branchIds).toEqual(['noteC'])
    // The pasted Line B should recover its noteId from cutLines
    const pastedLine = result.lines.find(l => l.text.includes('Line B'))
    expect(pastedLine).toBeDefined()
    expect(pastedLine!.branchIds).toEqual(['noteB'])
  })

  it('recovers branchIds from cut lines with indent changes', () => {
    // Cut an indented line, paste at different indent → content matches after prefix strip
    const lines = [
      new LineState('Line A', undefined, ['noteA']),
      new LineState('', undefined, []),
    ]

    const parsed = parseInternalLines('\t- Item 1')
    const cutLines = [new LineState('\t\t- Item 1', undefined, ['noteItem'])]
    const result = executePaste(lines, 1, SELECTION_NONE, parsed, cutLines)

    // Content "Item 1" matches after prefix strip, so noteId is recovered
    const pastedLine = result.lines.find(l => l.text.includes('Item 1'))
    expect(pastedLine).toBeDefined()
    expect(pastedLine!.branchIds).toEqual(['noteItem'])
  })
})

// ==================== Full lifecycle: load → edit → save ====================

describe('full lifecycle: branchIds through load → edit → save', () => {
  it('preserves identity through split and merge cycle', () => {
    // Simulate load
    const state = new EditorState()
    const controller = new EditorController(state)
    state.initFromNoteLines([
      { text: 'Hello World', branchIds: ['note1'] },
      { text: 'Other line', branchIds: ['note2'] },
      { text: '', branchIds: [] },
    ])

    // Split line 0 at position 5: "Hello" (5) vs " World" (6)
    state.focusedLineIndex = 0
    state.lines[0]!.updateFull('Hello World', 5)
    controller.splitLine(controller.state.lines[0]!.effectiveId)

    // Longer fragment (" World") keeps the noteId; shorter side gets a sentinel.
    expect(hasNoRealNoteId(state.lines[0]!.branchIds)).toBe(true)
    expect(state.lines[1]!.branchIds).toEqual(['note1'])

    // Merge them back
    state.focusedLineIndex = 1
    state.lines[1]!.updateFull(state.lines[1]!.text, 0)
    controller.mergeToPreviousLine(1)

    // After merge, branchIds should include note1
    expect(state.lines[0]!.text).toBe('Hello World')
    expect(state.lines[0]!.branchIds).toEqual(['note1'])
  })

  it('preserves identity through move and save', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Task 1', branchIds: ['note1'] },
      { text: 'Task 2', branchIds: ['note2'] },
      { text: 'Task 3', branchIds: ['note3'] },
    ])

    // Move task 3 to top
    state.moveLinesInternal(2, 2, 0)

    // Simulate save: extract branchIds for matchLinesToIds
    const editorTexts = state.lines.map((l) => l.text)
    expect(editorTexts).toEqual(['Task 3', 'Task 1', 'Task 2'])

    const lineBranchIds = state.lines.map((l) => l.branchIds)
    expect(lineBranchIds).toEqual([['note3'], ['note1'], ['note2']])
  })
})
