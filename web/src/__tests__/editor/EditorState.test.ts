import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { LineState } from '../../editor/LineState'
import { BULLET, CHECKBOX_UNCHECKED } from '../../editor/LinePrefixes'

function stateWithText(text: string, focusedLine = 0): EditorState {
  const state = new EditorState()
  state.updateFromText(text)
  state.focusedLineIndex = Math.min(focusedLine, state.lines.length - 1)
  return state
}

function stateWithLines(...texts: string[]): EditorState {
  const state = new EditorState()
  state.lines = texts.map((t) => new LineState(t))
  state.focusedLineIndex = 0
  return state
}

describe('EditorState text property', () => {
  it('joins lines with newlines', () => {
    const state = stateWithLines('abc', 'def', 'ghi')
    expect(state.text).toBe('abc\ndef\nghi')
  })

  it('single line', () => {
    const state = stateWithLines('hello')
    expect(state.text).toBe('hello')
  })

  it('empty state', () => {
    const state = new EditorState()
    expect(state.text).toBe('')
  })
})

describe('EditorState updateFromText', () => {
  it('creates lines from text', () => {
    const state = new EditorState()
    state.updateFromText('abc\ndef\nghi')
    expect(state.lines.length).toBe(3)
    expect(state.lines[0]!.text).toBe('abc')
    expect(state.lines[1]!.text).toBe('def')
    expect(state.lines[2]!.text).toBe('ghi')
  })

  it('handles empty lines', () => {
    const state = new EditorState()
    state.updateFromText('abc\n\nghi')
    expect(state.lines.length).toBe(3)
    expect(state.lines[1]!.text).toBe('')
  })

  it('focus resolves to a valid line after updateFromText (id-based focus)', () => {
    // Focus is now stored by line identity (`focusedLineId`), so an out-of-range
    // index can't be stashed and clamped later — the setter resolves it to a real
    // line immediately. After a full-text replace whose new lines don't carry the
    // old focused id, focus lands on a valid line (0), never out of range.
    const state = new EditorState()
    state.focusedLineIndex = 10 // resolves to the only line (0)
    state.updateFromText('abc\ndef')
    expect(state.focusedLineIndex).toBeGreaterThanOrEqual(0)
    expect(state.focusedLineIndex).toBeLessThan(state.lines.length)
  })
})

describe('EditorState deleteSelection', () => {
  it('removes selected text', () => {
    const state = stateWithText('hello world')
    state.setSelection(5, 11) // " world"
    const pos = state.deleteSelectionInternal()
    expect(pos).toBe(5)
    expect(state.text).toBe('hello')
  })

  it('middle selection', () => {
    const state = stateWithText('abcdef')
    state.setSelection(2, 4) // "cd"
    state.deleteSelectionInternal()
    expect(state.text).toBe('abef')
  })

  it('multi-line selection', () => {
    const state = stateWithText('abc\ndef\nghi')
    // "abc\ndef\nghi" offsets: a=0,b=1,c=2,\n=3,d=4,e=5,f=6,\n=7,g=8,h=9,i=10
    state.setSelection(2, 9) // "c\ndef\nh"
    state.deleteSelectionInternal()
    expect(state.text).toBe('abhi')
  })

  it('no selection returns -1', () => {
    const state = stateWithText('hello')
    const pos = state.deleteSelectionInternal()
    expect(pos).toBe(-1)
  })

  it('clears selection after delete', () => {
    const state = stateWithText('hello world')
    state.setSelection(0, 5)
    state.deleteSelectionInternal()
    expect(state.hasSelection).toBe(false)
  })

  it('removes empty lines created by deletion', () => {
    const state = stateWithText('abc\ndef\nghi')
    // Select "def" on line 1, leaving an empty line
    state.setSelection(4, 7) // "def"
    state.deleteSelectionInternal()
    // The empty line at position of deletion should be removed
    expect(state.lines.some((l, i) => l.text === '' && i < state.lines.length - 1)).toBe(false)
  })

  it('keeps last line even if empty', () => {
    const state = stateWithText('abc')
    state.setSelection(0, 3)
    state.deleteSelectionInternal()
    expect(state.lines.length).toBeGreaterThanOrEqual(1)
  })

  it('preserves pre-existing empty lines not at cursor', () => {
    const state = stateWithText('abc\n\ndef')
    // Select text only in first line
    state.setSelection(0, 2) // "ab"
    state.deleteSelectionInternal()
    // The pre-existing empty line should still be there
    expect(state.text).toContain('\n')
  })

  it('preserves empty spacer line when deleting whole lines before it', () => {
    // Simulates cutting a hidden checked block that sits right before an empty spacer
    const state = stateWithText('title\n☑ done1\n☑ done2\n\nactive')
    // Select the two checked lines (whole-line gutter selection)
    const start = state.getLineStartOffset(1)
    const end = state.getLineStartOffset(2) + state.lines[2]!.text.length
    state.setSelection(start, end)
    state.deleteSelectionInternal()
    expect(state.lines.map((l) => l.text)).toEqual(['title', '', 'active'])
  })
})

describe('EditorState replaceSelection', () => {
  it('replaces selected text', () => {
    const state = stateWithText('hello world')
    state.setSelection(6, 11) // "world"
    const pos = state.replaceSelectionInternal('earth')
    expect(state.text).toBe('hello earth')
    expect(pos).toBe(11) // cursor after "earth"
  })

  it('empty replacement deletes selection', () => {
    const state = stateWithText('hello world')
    state.setSelection(5, 11)
    state.replaceSelectionInternal('')
    expect(state.text).toBe('hello')
  })

  it('multi-line replacement', () => {
    const state = stateWithText('abc\ndef\nghi')
    // offsets: a=0,b=1,c=2,\n=3,d=4,e=5,f=6,\n=7,g=8,h=9,i=10
    state.setSelection(2, 9) // "c\ndef\nh"
    state.replaceSelectionInternal('X')
    expect(state.text).toBe('abXhi')
  })

  it('clears selection after replace', () => {
    const state = stateWithText('hello')
    state.setSelection(0, 5)
    state.replaceSelectionInternal('bye')
    expect(state.hasSelection).toBe(false)
  })

  it('inserts at cursor when no selection', () => {
    const state = stateWithText('hello')
    state.focusedLineIndex = 0
    state.lines[0]!.updateFull('hello', 5)
    const pos = state.replaceSelectionInternal(' world')
    expect(state.text).toBe('hello world')
    expect(pos).toBe(11)
  })
})

describe('EditorState selectAll/clearSelection', () => {
  it('selectAll selects entire text', () => {
    const state = stateWithText('abc\ndef')
    state.selectAll()
    expect(state.hasSelection).toBe(true)
    expect(state.getSelectedText()).toBe('abc\ndef')
  })

  it('clearSelection removes selection', () => {
    const state = stateWithText('abc')
    state.setSelection(0, 3)
    state.clearSelection()
    expect(state.hasSelection).toBe(false)
  })
})

describe('EditorState indent/unindent/toggle on current line', () => {
  it('indentInternal indents focused line', () => {
    // 'hello' indents under its previous sibling 'sibling' (decision #1: a first
    // child has nothing to nest under, so indent is a no-op there).
    const state = stateWithText('root\nsibling\nhello')
    state.focusedLineIndex = 2
    state.indentInternal()
    expect(state.lines[2]!.text).toBe('\thello')
  })

  it('unindentInternal unindents focused line', () => {
    const state = stateWithText('\thello')
    state.focusedLineIndex = 0
    state.unindentInternal()
    expect(state.lines[0]!.text).toBe('hello')
  })

  it('toggleBulletInternal toggles bullet on focused line', () => {
    const state = stateWithText('hello')
    state.focusedLineIndex = 0
    state.toggleBulletInternal()
    expect(state.lines[0]!.text).toBe(`${BULLET}hello`)
  })

  it('toggleCheckboxInternal toggles checkbox on focused line', () => {
    const state = stateWithText('hello')
    state.focusedLineIndex = 0
    state.toggleCheckboxInternal()
    expect(state.lines[0]!.text).toBe(`${CHECKBOX_UNCHECKED}hello`)
  })
})

describe('EditorState toggleBullet/toggleCheckbox with selection', () => {
  it('toggleBulletInternal applies to all selected lines', () => {
    const state = stateWithText('abc\ndef\nghi')
    state.setSelection(0, 11) // select all
    state.toggleBulletInternal()
    expect(state.lines[0]!.text).toBe(`${BULLET}abc`)
    expect(state.lines[1]!.text).toBe(`${BULLET}def`)
    expect(state.lines[2]!.text).toBe(`${BULLET}ghi`)
  })

  it('toggleCheckboxInternal applies to all selected lines', () => {
    const state = stateWithText('abc\ndef\nghi')
    state.setSelection(0, 11)
    state.toggleCheckboxInternal()
    expect(state.lines[0]!.text).toBe(`${CHECKBOX_UNCHECKED}abc`)
    expect(state.lines[1]!.text).toBe(`${CHECKBOX_UNCHECKED}def`)
    expect(state.lines[2]!.text).toBe(`${CHECKBOX_UNCHECKED}ghi`)
  })

  it('toggleBulletInternal preserves selection across multiple lines', () => {
    const state = stateWithText('abc\ndef')
    state.setSelection(0, 7)
    state.toggleBulletInternal()
    expect(state.hasSelection).toBe(true)
    // Both lines should have bullets; selection should cover them
    expect(state.lines[0]!.text).toBe(`${BULLET}abc`)
    expect(state.lines[1]!.text).toBe(`${BULLET}def`)
  })
})

describe('EditorState handleSpaceWithSelection', () => {
  it('returns false when no selection', () => {
    const state = stateWithText('hello')
    expect(state.handleSpaceWithSelectionInternal()).toBe(false)
  })

  it('indents selected lines on space', () => {
    // Select the body under 'sibling' (not the root) so the block can indent.
    const state = stateWithText('root\nsibling\nabc\ndef')
    state.setSelection(state.getLineStartOffset(2), state.text.length)
    const result = state.handleSpaceWithSelectionInternal()
    expect(result).toBe(true)
    expect(state.lines[2]!.text).toBe('\tabc')
    expect(state.lines[3]!.text).toBe('\tdef')
  })
})

describe('EditorState getSelectedText', () => {
  it('returns empty when no selection', () => {
    const state = stateWithText('hello')
    expect(state.getSelectedText()).toBe('')
  })

  it('returns selected text', () => {
    const state = stateWithText('hello world')
    state.setSelection(0, 5)
    expect(state.getSelectedText()).toBe('hello')
  })
})

describe('EditorState indent/unindent with hidden lines', () => {
  it('indentInternal skips hidden lines in selection', () => {
    // 'a'/'b' sit under 'sib' so they can indent; the hidden '☑ done' is skipped.
    const state = stateWithLines('root', 'sib', 'a', '☑ done', 'b')
    state.setSelection(state.getLineStartOffset(2), state.text.length)
    state.indentInternal(new Set([3]))
    expect(state.lines[2]!.text).toBe('\ta')
    expect(state.lines[3]!.text).toBe('☑ done')
    expect(state.lines[4]!.text).toBe('\tb')
  })

  it('unindentInternal skips hidden lines in selection', () => {
    const state = stateWithLines('\ta', '☑ done', '\tb')
    state.setSelection(0, state.text.length)
    state.unindentInternal(new Set([1]))
    expect(state.lines[0]!.text).toBe('a')
    expect(state.lines[1]!.text).toBe('☑ done')
    expect(state.lines[2]!.text).toBe('b')
  })
})

describe('initFromNoteLines with preserveCursor', () => {
  it('resets to line 0 when preserveCursor is false', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
    ])
    state.focusedLineIndex = 1

    state.initFromNoteLines([
      { text: 'Line A updated', branchIds: ['a'] },
      { text: 'Line B updated', branchIds: ['b'] },
    ], false)

    expect(state.focusedLineIndex).toBe(0)
  })

  it('restores cursor to same noteId line', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
      { text: 'Line C', branchIds: ['c'] },
    ])
    state.focusedLineIndex = 1
    state.lines[1]!.cursorPosition = 3

    state.initFromNoteLines([
      { text: 'Line A updated', branchIds: ['a'] },
      { text: 'Line B updated', branchIds: ['b'] },
      { text: 'Line C updated', branchIds: ['c'] },
    ], true)

    expect(state.focusedLineIndex).toBe(1)
    expect(state.lines[1]!.cursorPosition).toBe(3)
  })

  it('clamps cursor when line becomes shorter', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Short', branchIds: ['a'] },
      { text: 'A longer line here', branchIds: ['b'] },
    ])
    state.focusedLineIndex = 1
    state.lines[1]!.cursorPosition = 15

    state.initFromNoteLines([
      { text: 'Short', branchIds: ['a'] },
      { text: 'Tiny', branchIds: ['b'] },
    ], true)

    expect(state.focusedLineIndex).toBe(1)
    expect(state.lines[1]!.cursorPosition).toBe(4) // clamped to "Tiny".length
  })

  it('falls back to closest line when noteId disappears', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
      { text: 'Line C', branchIds: ['c'] },
    ])
    state.focusedLineIndex = 2

    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
    ], true)

    expect(state.focusedLineIndex).toBe(1) // clamped from 2 to last index
  })

  it('follows noteId when line moves position', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
      { text: 'Line C', branchIds: ['c'] },
    ])
    state.focusedLineIndex = 0

    state.initFromNoteLines([
      { text: 'New line', branchIds: ['new'] },
      { text: 'Line A', branchIds: ['a'] },
      { text: 'Line B', branchIds: ['b'] },
      { text: 'Line C', branchIds: ['c'] },
    ], true)

    expect(state.focusedLineIndex).toBe(1) // followed noteId 'a' to index 1
  })

  it('resets to 0 when previous line had no noteId', () => {
    const state = new EditorState()
    state.initFromNoteLines([
      { text: 'Line A', branchIds: [] },
      { text: 'Line B', branchIds: [] },
    ])
    state.focusedLineIndex = 1

    state.initFromNoteLines([
      { text: 'Updated A', branchIds: ['a'] },
      { text: 'Updated B', branchIds: ['b'] },
    ], true)

    expect(state.focusedLineIndex).toBe(0)
  })
})
