import { describe, it, expect, vi, beforeEach } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { LineState } from '../../editor/LineState'
import { tabDepth } from '../../editor/deriveParentBranchIds'
import { getIndentLevel } from '../../editor/IndentationUtils'
import { BULLET, CHECKBOX_UNCHECKED } from '../../editor/LinePrefixes'
import { controllerWithTabs } from './idStabilityHelpers'

// Mock navigator.clipboard for cut/copy tests
const mockClipboard = { writeText: vi.fn().mockResolvedValue(undefined) }
Object.defineProperty(navigator, 'clipboard', {
  value: mockClipboard,
  writable: true,
  configurable: true,
})

function controllerWithText(text: string, focusedLine = 0): EditorController {
  const state = new EditorState()
  state.updateFromText(text)
  state.focusedLineIndex = Math.min(focusedLine, state.lines.length - 1)
  return new EditorController(state)
}

function controllerWithLines(...texts: string[]): EditorController {
  const state = new EditorState()
  state.lines = texts.map((t) => new LineState(t))
  // Post-flip, outline depth lives in parentBranchId, and structural parent
  // derivation needs head ids to point at. Seed branchIds where absent and derive
  // parents from the fixture's leading tabs. (Tabs in `text` are left as-is here;
  // callers that assert on structural depth pass tab-free fixtures.)
  state.lines.forEach((l, i) => { if (l.branchIds.length === 0) l.branchIds = [`seed${i}`] })
  state.reassignParentsFromDepths(state.lines.map((l) => tabDepth(l.text)))
  state.focusedLineIndex = 0
  return new EditorController(state)
}

describe('EditorController getSelectedText', () => {
  it('returns selected text', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(0, 5)
    expect(ctrl.state.getSelectedText()).toBe('hello')
  })

  it('returns empty when no selection', () => {
    const ctrl = controllerWithText('hello')
    expect(ctrl.state.getSelectedText()).toBe('')
  })
})

describe('EditorController copy', () => {
  beforeEach(() => mockClipboard.writeText.mockClear())

  it('copies selected text to clipboard', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(6, 11) // "world"
    ctrl.copySelection()
    expect(mockClipboard.writeText).toHaveBeenCalledWith('world')
  })

  // Fixtures mirror app/.../CopyCommonIndentTest.kt exactly (shared tab-authoring
  // helper + selectLineRange). Depth here is DISPLAY level: the note root (line 0)
  // and its direct children render flush-left, so only sub-trees below top level
  // carry a common indent worth stripping.
  it('strips the selection’s common indentation so the shallowest line is at root', () => {
    const ctrl = controllerWithTabs(
      { text: 'Title', branchIds: ['root'] },       // line 0 (root, display 0)
      { text: '\tsection', branchIds: ['s'] },       // display 0
      { text: '\t\titem', branchIds: ['i'] },        // display 1
      { text: '\t\t\tsub', branchIds: ['sub'] },     // display 2
    )
    ctrl.state.selectLineRange(2, 3)
    // item (display 1) + sub (display 2), common indent 1 stripped → item at root,
    // sub one level under it — NOT the literal "\titem\n\t\tsub" the old code produced.
    ctrl.copySelection()
    expect(mockClipboard.writeText).toHaveBeenCalledWith('item\n\tsub')
  })

  it('preserves relative nesting of a sibling-rooted block after stripping', () => {
    const ctrl = controllerWithTabs(
      { text: 'Title', branchIds: ['root'] },
      { text: '\ta', branchIds: ['a'] },             // display 0
      { text: '\t\ta1', branchIds: ['a1'] },         // display 1
      { text: '\tb', branchIds: ['b'] },             // display 0
      { text: '\t\tb1', branchIds: ['b1'] },         // display 1
    )
    ctrl.state.selectLineRange(1, 4)
    // Common indent 0 (the two siblings are already at display 0), nesting as-is.
    ctrl.copySelection()
    expect(mockClipboard.writeText).toHaveBeenCalledWith('a\n\ta1\nb\n\tb1')
  })

  it('leaves an already-flush block unchanged (common indent 0)', () => {
    const ctrl = controllerWithTabs(
      { text: 'Title', branchIds: ['root'] },
      { text: '\tx', branchIds: ['x'] },             // display 0
      { text: '\ty', branchIds: ['y'] },             // display 0
    )
    ctrl.state.selectLineRange(1, 2)
    ctrl.copySelection()
    expect(mockClipboard.writeText).toHaveBeenCalledWith('x\ny')
  })
})

describe('EditorController cut', () => {
  it('removes selected text and returns it', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(5, 11) // " world"
    const result = ctrl.cutSelection()
    expect(result).toBe(' world')
    expect(ctrl.state.text).toBe('hello')
  })

  it('places cursor at selection start', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(5, 11)
    ctrl.cutSelection()
    expect(ctrl.state.focusedLineIndex).toBe(0)
    expect(ctrl.state.lines[0]!.cursorPosition).toBe(5)
  })

  it('returns null when no selection', () => {
    const ctrl = controllerWithText('hello')
    expect(ctrl.cutSelection()).toBeNull()
  })

  it('preserves branchIds when pasting into a different controller instance', () => {
    // Simulate cut from one embedded note editor
    const source = new EditorState()
    source.lines = [
      new LineState('line A', undefined, ['noteA']),
      new LineState('line B', undefined, ['noteB']),
    ]
    source.focusedLineIndex = 0
    const sourceCtrl = new EditorController(source)
    sourceCtrl.state.setSelection(0, 11) // select both lines
    sourceCtrl.cutSelection()

    // Simulate paste into a different embedded note editor
    const dest = new EditorState()
    dest.lines = [new LineState('existing')]
    dest.focusedLineIndex = 0
    dest.lines[0]!.updateFull('existing', 8) // cursor at end
    const destCtrl = new EditorController(dest)
    destCtrl.paste('line A\nline B')

    // The pasted lines should recover branchIds from the cut
    const pastedA = destCtrl.state.lines.find(l => l.text === 'line A')
    const pastedB = destCtrl.state.lines.find(l => l.text === 'line B')
    expect(pastedA?.branchIds).toEqual(['noteA'])
    expect(pastedB?.branchIds).toEqual(['noteB'])
  })

  it('shared cut lines are consumed on paste (single use)', () => {
    const source = new EditorState()
    source.lines = [new LineState('line A', undefined, ['noteA'])]
    source.focusedLineIndex = 0
    const sourceCtrl = new EditorController(source)
    sourceCtrl.state.setSelection(0, 5)
    sourceCtrl.cutSelection()

    // First paste consumes the cut lines
    const dest1 = new EditorState()
    dest1.lines = [new LineState('')]
    dest1.focusedLineIndex = 0
    const destCtrl1 = new EditorController(dest1)
    destCtrl1.paste('line A')
    expect(destCtrl1.state.lines.find(l => l.text === 'line A')?.branchIds).toEqual(['noteA'])

    // Second paste has no cut lines to recover from
    const dest2 = new EditorState()
    dest2.lines = [new LineState('')]
    dest2.focusedLineIndex = 0
    const destCtrl2 = new EditorController(dest2)
    destCtrl2.paste('line A')
    expect(destCtrl2.state.lines.find(l => l.text === 'line A')?.branchIds).toEqual([])
  })
})

describe('EditorController gutter cut → paste at position 0', () => {
  it('gutter cut produces clipboard text with trailing newline', () => {
    // Embedded note: title + one child line + trailing empty
    const source = new EditorState()
    source.lines = [
      new LineState('Title', undefined, ['root']),
      new LineState('☐ task item', undefined, ['noteA']),
      new LineState('', undefined, []),
    ]
    source.focusedLineIndex = 1

    // Gutter select line 1: from line start to line end
    const lineStart = source.getLineStartOffset(1)
    const lineEnd = lineStart + source.lines[1]!.text.length
    const sourceCtrl = new EditorController(source)
    sourceCtrl.setSelection(lineStart, lineEnd)

    // Cut — check what clipboard text would be
    const clipText = sourceCtrl.cutSelection()
    // Full-line gutter selection gets extended to include trailing \n
    expect(clipText).toBe('☐ task item\n')
  })

  it('paste full-line cut at position 0 inserts before target without extra blank', () => {
    // Clipboard text from the cut above (includes trailing \n)
    const clipboardText = '☐ task item\n'

    // Destination embedded note
    const dest = new EditorState()
    dest.lines = [
      new LineState('Title', undefined, ['destRoot']),
      new LineState('• existing task', undefined, ['noteB']),
      new LineState('', undefined, []),
    ]
    dest.focusedLineIndex = 1
    dest.lines[1]!.updateFull(dest.lines[1]!.text, 0) // cursor at position 0

    const destCtrl = new EditorController(dest)
    destCtrl.paste(clipboardText)

    // Should be: Title, pasted line, existing task, empty
    const texts = destCtrl.state.lines.map(l => l.text)
    expect(texts).toEqual(['Title', '☐ task item', '• existing task', ''])
  })
})

describe('EditorController moveSelectionAcrossEditors', () => {
  it('preserves branchIds when moving lines into a different editor', () => {
    const source = new EditorState()
    source.lines = [
      new LineState('Title', undefined, ['srcRoot']),
      new LineState('line A', undefined, ['noteA']),
      new LineState('line B', undefined, ['noteB']),
    ]
    source.focusedLineIndex = 1
    const sourceCtrl = new EditorController(source)
    const start = source.getLineStartOffset(1)
    const end = source.getLineStartOffset(2) + source.lines[2]!.text.length
    sourceCtrl.setSelection(start, end)

    const dest = new EditorState()
    dest.lines = [
      new LineState('Other', undefined, ['destRoot']),
      new LineState('', undefined, ['destEmpty']),
    ]
    dest.focusedLineIndex = 1
    const destCtrl = new EditorController(dest)
    const dropOffset = dest.getLineStartOffset(1)

    sourceCtrl.moveSelectionAcrossEditors(destCtrl, dropOffset)

    expect(source.lines.find(l => l.text === 'line A')).toBeUndefined()
    expect(source.lines.find(l => l.text === 'line B')).toBeUndefined()
    const movedA = dest.lines.find(l => l.text === 'line A')
    const movedB = dest.lines.find(l => l.text === 'line B')
    expect(movedA?.branchIds).toEqual(['noteA'])
    expect(movedB?.branchIds).toEqual(['noteB'])
  })

  it('falls back to in-editor move when target is the same controller', () => {
    const state = new EditorState()
    state.lines = [
      new LineState('Title', undefined, ['root']),
      new LineState('line A', undefined, ['noteA']),
      new LineState('line B', undefined, ['noteB']),
    ]
    state.focusedLineIndex = 1
    const ctrl = new EditorController(state)
    const start = state.getLineStartOffset(1)
    const end = start + state.lines[1]!.text.length
    ctrl.setSelection(start, end)

    const after = state.getLineStartOffset(2) + state.lines[2]!.text.length
    ctrl.moveSelectionAcrossEditors(ctrl, after)

    const movedA = state.lines.find(l => l.text === 'line A')
    expect(movedA?.branchIds).toEqual(['noteA'])
  })

  it('no-op when source has no selection', () => {
    const source = new EditorState()
    source.lines = [new LineState('A', undefined, ['noteA'])]
    source.focusedLineIndex = 0
    const sourceCtrl = new EditorController(source)
    const dest = new EditorState()
    dest.lines = [new LineState('B', undefined, ['noteB'])]
    dest.focusedLineIndex = 0
    const destCtrl = new EditorController(dest)

    sourceCtrl.moveSelectionAcrossEditors(destCtrl, 0)
    expect(source.lines.map(l => l.text)).toEqual(['A'])
    expect(dest.lines.map(l => l.text)).toEqual(['B'])
  })
})

describe('EditorController delete', () => {
  it('removes selected text', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(5, 11)
    ctrl.deleteSelectionWithUndo()
    expect(ctrl.state.text).toBe('hello')
  })

  it('places cursor at selection start', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(5, 11)
    ctrl.deleteSelectionWithUndo()
    expect(ctrl.state.lines[0]!.cursorPosition).toBe(5)
  })

  it('does nothing when no selection', () => {
    const ctrl = controllerWithText('hello')
    ctrl.deleteSelectionWithUndo()
    expect(ctrl.state.text).toBe('hello')
  })
})

describe('EditorController selectAll', () => {
  it('selects entire text', () => {
    const ctrl = controllerWithText('hello\nworld')
    ctrl.state.selectAll()
    expect(ctrl.state.hasSelection).toBe(true)
    expect(ctrl.state.getSelectedText()).toBe('hello\nworld')
  })

  it('preserves text content', () => {
    const ctrl = controllerWithText('hello\nworld')
    const textBefore = ctrl.state.text
    ctrl.state.selectAll()
    expect(ctrl.state.text).toBe(textBefore)
  })
})

describe('EditorController paste/insertText', () => {
  it('paste inserts text at cursor', () => {
    const ctrl = controllerWithText('hello')
    ctrl.state.lines[0]!.updateFull('hello', 5)
    ctrl.paste(' world')
    expect(ctrl.state.text).toBe('hello world')
  })

  it('paste replaces selection', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(6, 11) // "world"
    ctrl.paste('earth')
    expect(ctrl.state.text).toBe('hello earth')
  })

  it('insertText inserts at cursor position', () => {
    const ctrl = controllerWithText('helo')
    ctrl.state.lines[0]!.updateFull('helo', 3)
    ctrl.insertText(0, 'l')
    expect(ctrl.state.text).toBe('hello')
  })

  it('insertText handles multi-line input', () => {
    const ctrl = controllerWithText('hello')
    ctrl.state.lines[0]!.updateFull('hello', 5)
    ctrl.insertText(0, '\nworld')
    expect(ctrl.state.lines.length).toBeGreaterThan(1)
  })
})

describe('EditorController toggle operations', () => {
  it('toggleBullet adds bullet', () => {
    const ctrl = controllerWithText('hello')
    ctrl.toggleBullet()
    expect(ctrl.state.lines[0]!.text).toBe(`${BULLET}hello`)
  })

  it('toggleCheckbox adds checkbox', () => {
    const ctrl = controllerWithText('hello')
    ctrl.toggleCheckbox()
    expect(ctrl.state.lines[0]!.text).toBe(`${CHECKBOX_UNCHECKED}hello`)
  })

  it('indent nests line under previous sibling (no text change)', () => {
    // A line indents under an existing previous sibling (Phase 6 decision #1:
    // a first child has no sibling to nest under, so indent is a no-op there).
    // Post-flip, depth lives in parentBranchId — text is unchanged.
    const ctrl = controllerWithLines('root', 'sibling', 'hello')
    ctrl.state.focusedLineIndex = 2
    ctrl.indent()
    expect(ctrl.state.lines[2]!.text).toBe('hello')
    expect(getIndentLevel(ctrl.state.lines, 2)).toBe(1)
    expect(ctrl.state.lines[2]!.parentBranchId).toBe(ctrl.state.lines[1]!.branchIds[0])
  })

  it('unindent removes nesting (no text change)', () => {
    const ctrl = controllerWithLines('root', 'sibling', 'hello')
    ctrl.state.focusedLineIndex = 2
    ctrl.indent()
    expect(getIndentLevel(ctrl.state.lines, 2)).toBe(1)
    ctrl.unindent()
    expect(ctrl.state.lines[2]!.text).toBe('hello')
    expect(getIndentLevel(ctrl.state.lines, 2)).toBe(0)
  })
})

describe('EditorController prepareForSave', () => {
  it('applies the save bundle (completed-sort) — the seam every save path calls', () => {
    // prepareForSave is the single home for save-time line transforms, applied on every
    // save path to the main AND every dirty embedded session controller. On web that is
    // currently the completed-sort.
    const ctrl = controllerWithText('Title\n☑ done\n☐ active')
    ctrl.prepareForSave()
    // Completed-sort moves ☑ done to the bottom. prepareForSave also stamps the completed
    // line with a {.resolved_at: <now>} audit record (non-deterministic), so match the glyph.
    const texts = ctrl.state.lines.map((l) => l.text)
    expect(texts[0]).toBe('Title')
    expect(texts[1]).toBe('☐ active')
    expect(texts[2]).toMatch(/^☑ done \{\.resolved_at: /)
  })
})

describe('EditorController undo/redo integration', () => {
  it('undo after toggleBullet', () => {
    const ctrl = controllerWithText('hello')
    ctrl.toggleBullet()
    expect(ctrl.state.lines[0]!.text).toBe(`${BULLET}hello`)

    const snapshot = ctrl.undo()
    expect(snapshot).not.toBeNull()
    expect(ctrl.state.lines[0]!.text).toBe('hello')
  })

  it('redo after undo', () => {
    const ctrl = controllerWithText('hello')
    ctrl.toggleBullet()
    ctrl.undo()
    const snapshot = ctrl.redo()
    expect(snapshot).not.toBeNull()
    expect(ctrl.state.lines[0]!.text).toBe(`${BULLET}hello`)
  })
})

describe('EditorController selection operations', () => {
  it('hasSelection returns correct state', () => {
    const ctrl = controllerWithText('hello')
    expect(ctrl.hasSelection()).toBe(false)
    ctrl.state.setSelection(0, 3)
    expect(ctrl.hasSelection()).toBe(true)
  })

  it('setSelection with same start and end sets cursor', () => {
    const ctrl = controllerWithText('hello')
    ctrl.setSelection(3, 3)
    expect(ctrl.state.hasSelection).toBe(false)
    expect(ctrl.state.lines[0]!.cursorPosition).toBe(3)
  })

  it('setSelection with different start and end creates selection', () => {
    const ctrl = controllerWithText('hello')
    ctrl.setSelection(1, 4)
    expect(ctrl.state.hasSelection).toBe(true)
  })

  it('clearSelection removes selection and sets cursor', () => {
    const ctrl = controllerWithText('hello world')
    ctrl.state.setSelection(3, 8)
    ctrl.clearSelection()
    expect(ctrl.state.hasSelection).toBe(false)
  })
})

describe('EditorController handleSpaceWithSelection', () => {
  it('returns false when no selection', () => {
    const ctrl = controllerWithText('hello')
    expect(ctrl.handleSpaceWithSelection()).toBe(false)
  })

  it('indents selected lines', () => {
    // Select the body lines (which sit under 'sibling'), not the root — a block
    // indents only when its top line has a previous sibling (decision #1).
    const ctrl = controllerWithLines('root', 'sibling', 'abc', 'def')
    ctrl.state.setSelection(ctrl.state.getLineStartOffset(2), ctrl.state.text.length)
    const result = ctrl.handleSpaceWithSelection()
    expect(result).toBe(true)
    expect(ctrl.state.lines[2]!.text).toBe('abc')
    expect(ctrl.state.lines[3]!.text).toBe('def')
    expect(getIndentLevel(ctrl.state.lines, 2)).toBe(1)
    expect(getIndentLevel(ctrl.state.lines, 3)).toBe(1)
  })
})

describe('EditorController move operations', () => {
  it('moveUp moves line up', () => {
    const ctrl = controllerWithLines('a', 'b', 'c')
    ctrl.state.focusedLineIndex = 1
    const result = ctrl.moveUp()
    expect(result).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual(['b', 'a', 'c'])
  })

  it('moveDown moves line down', () => {
    const ctrl = controllerWithLines('a', 'b', 'c')
    ctrl.state.focusedLineIndex = 0
    const result = ctrl.moveDown()
    expect(result).toBe(true)
    expect(ctrl.state.lines.map((l) => l.text)).toEqual(['b', 'a', 'c'])
  })

  it('moveUp at top returns false', () => {
    const ctrl = controllerWithLines('a', 'b')
    ctrl.state.focusedLineIndex = 0
    expect(ctrl.moveUp()).toBe(false)
  })

  it('moveDown at bottom returns false', () => {
    const ctrl = controllerWithLines('a', 'b')
    ctrl.state.focusedLineIndex = 1
    expect(ctrl.moveDown()).toBe(false)
  })
})

describe('EditorController getMoveState', () => {
  it('getMoveUpState disabled at first line', () => {
    const ctrl = controllerWithLines('a', 'b')
    ctrl.state.focusedLineIndex = 0
    expect(ctrl.getMoveUpState().isEnabled).toBe(false)
  })

  it('getMoveDownState disabled at last line', () => {
    const ctrl = controllerWithLines('a', 'b')
    ctrl.state.focusedLineIndex = 1
    expect(ctrl.getMoveDownState().isEnabled).toBe(false)
  })

  it('getMoveUpState enabled for middle line', () => {
    const ctrl = controllerWithLines('a', 'b', 'c')
    ctrl.state.focusedLineIndex = 1
    expect(ctrl.getMoveUpState().isEnabled).toBe(true)
  })

  it('getMoveDownState enabled for middle line', () => {
    const ctrl = controllerWithLines('a', 'b', 'c')
    ctrl.state.focusedLineIndex = 1
    expect(ctrl.getMoveDownState().isEnabled).toBe(true)
  })
})

describe('EditorController deleteBackward/deleteForward with hidden lines', () => {
  it('deleteBackward skips hidden lines when merging', () => {
    const ctrl = controllerWithLines('a', 'hidden1', 'hidden2', 'b')
    ctrl.hiddenIndices = new Set([1, 2])
    ctrl.state.focusedLineIndex = 3
    ctrl.state.lines[3]!.updateFull('b', 0)
    ctrl.deleteBackward(ctrl.state.lines[3]!.effectiveId)
    expect(ctrl.state.lines[0]!.text).toBe('ab')
  })

  it('deleteForward skips hidden lines when merging', () => {
    const ctrl = controllerWithLines('a', 'hidden1', 'hidden2', 'b')
    ctrl.hiddenIndices = new Set([1, 2])
    ctrl.state.focusedLineIndex = 0
    ctrl.state.lines[0]!.updateFull('a', 1)
    ctrl.deleteForward(ctrl.state.lines[0]!.effectiveId)
    expect(ctrl.state.lines[0]!.text).toBe('ab')
  })
})

describe('EditorController toggleCheckbox tracks recentlyCheckedIndices for all selected lines', () => {
  it('single line: tracks the toggled line', () => {
    const ctrl = controllerWithLines(`${CHECKBOX_UNCHECKED}a`, `${CHECKBOX_UNCHECKED}b`)
    ctrl.state.focusedLineIndex = 0
    ctrl.toggleCheckbox()
    expect(ctrl.recentlyCheckedIndices.has(0)).toBe(true)
    expect(ctrl.recentlyCheckedIndices.has(1)).toBe(false)
  })

  it('multi-line selection: tracks all toggled lines', () => {
    const ctrl = controllerWithLines(`${CHECKBOX_UNCHECKED}a`, `${CHECKBOX_UNCHECKED}b`, `${CHECKBOX_UNCHECKED}c`)
    ctrl.state.setSelection(0, ctrl.state.text.length)
    ctrl.toggleCheckbox()
    expect(ctrl.recentlyCheckedIndices.has(0)).toBe(true)
    expect(ctrl.recentlyCheckedIndices.has(1)).toBe(true)
    expect(ctrl.recentlyCheckedIndices.has(2)).toBe(true)
  })

  it('does not track lines that were not unchecked', () => {
    const ctrl = controllerWithLines(`${CHECKBOX_UNCHECKED}a`, 'plain', `${CHECKBOX_UNCHECKED}c`)
    ctrl.state.setSelection(0, ctrl.state.text.length)
    ctrl.toggleCheckbox()
    // Lines 0 and 2 were unchecked → now checked → tracked
    expect(ctrl.recentlyCheckedIndices.has(0)).toBe(true)
    expect(ctrl.recentlyCheckedIndices.has(2)).toBe(true)
    // Line 1 was plain → now has checkbox unchecked → not tracked as "recently checked"
    expect(ctrl.recentlyCheckedIndices.has(1)).toBe(false)
  })
})

describe('EditorController sortCompletedToBottom noteId reordering', () => {
  function controllerWithNoteIds(
    lines: { text: string; branchIds: string[] }[],
  ): EditorController {
    const state = new EditorState()
    state.lines = lines.map((l) => new LineState(l.text, undefined, l.branchIds))
    // Seed parentBranchId from the tab-prefixed fixture text (the editor is
    // tab-free at runtime, but fixtures still express depth as leading tabs).
    state.reassignParentsFromDepths(state.lines.map((l) => tabDepth(l.text)))
    state.focusedLineIndex = 0
    return new EditorController(state)
  }

  it('branchIds follow their text when sorted', () => {
    const ctrl = controllerWithNoteIds([
      { text: 'Title', branchIds: ['id-title'] },
      { text: '☑ Done', branchIds: ['id-done'] },
      { text: '☐ Active', branchIds: ['id-active'] },
    ])
    ctrl.sortCompletedToBottom()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual(['Title', '☐ Active', '☑ Done'])
    expect(ctrl.state.lines.map((l) => l.branchIds)).toEqual([['id-title'], ['id-active'], ['id-done']])
  })

  it('branchIds follow subtrees when sorted', () => {
    const ctrl = controllerWithNoteIds([
      { text: 'Title', branchIds: ['id-title'] },
      { text: '☑ Done', branchIds: ['id-done'] },
      { text: '\tChild of done', branchIds: ['id-child'] },
      { text: '☐ Active', branchIds: ['id-active'] },
    ])
    ctrl.sortCompletedToBottom()
    expect(ctrl.state.lines.map((l) => l.text)).toEqual([
      'Title', '☐ Active', '☑ Done', '\tChild of done',
    ])
    expect(ctrl.state.lines.map((l) => l.branchIds)).toEqual([
      ['id-title'], ['id-active'], ['id-done'], ['id-child'],
    ])
  })

  it('noteIdContentLengths follow their text when sorted', () => {
    const ctrl = controllerWithNoteIds([
      { text: 'Title', branchIds: ['id-title'] },
      { text: '☑ Done', branchIds: ['id-done'] },
      { text: '☐ Active', branchIds: ['id-active'] },
    ])
    ctrl.state.lines[1]!.branchIdContentLengths = [4]
    ctrl.state.lines[2]!.branchIdContentLengths = [6]
    ctrl.sortCompletedToBottom()
    expect(ctrl.state.lines[1]!.branchIdContentLengths).toEqual([6]) // Active's lengths
    expect(ctrl.state.lines[2]!.branchIdContentLengths).toEqual([4]) // Done's lengths
  })

  it('returns false and preserves branchIds when no reordering needed', () => {
    const ctrl = controllerWithNoteIds([
      { text: 'Title', branchIds: ['id-title'] },
      { text: '☐ Active', branchIds: ['id-active'] },
      { text: '☑ Done', branchIds: ['id-done'] },
    ])
    const result = ctrl.sortCompletedToBottom()
    expect(result).toBe(false)
    expect(ctrl.state.lines.map((l) => l.branchIds)).toEqual([
      ['id-title'], ['id-active'], ['id-done'],
    ])
  })
})

describe('EditorController paste undo boundary', () => {
  it('typing after paste creates separate undo entry', () => {
    const ctrl = controllerWithLines('hello')
    ctrl.state.focusedLineIndex = 0
    ctrl.state.lines[0]!.updateFull('hello', 5)

    // Paste ' world'
    ctrl.paste(' world')
    expect(ctrl.state.lines[0]!.text).toBe('hello world')

    // Simulate typing: focus a different line then come back to trigger beginEditingLine,
    // then update content which calls markContentChanged
    ctrl.focusLine(ctrl.state.lines[0]!.effectiveId)
    // After paste, editingLineIndex is null (committed). Manually begin editing to
    // simulate what happens when the input element receives focus after paste.
    ctrl.undoManager.beginEditingLine(
      ctrl.state.lines, ctrl.state.focusedLineIndex, ctrl.state.focusedLineId,
    )
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, 'hello world!', 12)
    expect(ctrl.state.lines[0]!.text).toBe('hello world!')

    // First undo should undo the typing
    ctrl.undo()
    expect(ctrl.state.lines[0]!.text).toBe('hello world')

    // Second undo should undo the paste
    ctrl.undo()
    expect(ctrl.state.lines[0]!.text).toBe('hello')
  })
})

describe('EditorController source prefix conversion', () => {
  it('"* " converts to bullet prefix', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '* ', 2)
    expect(ctrl.state.lines[0]!.text).toBe('• ')
    expect(ctrl.state.lines[0]!.prefix).toBe('• ')
    expect(ctrl.state.lines[0]!.content).toBe('')
  })

  it('"* " converts to bullet with trailing content', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '* hello', 7)
    expect(ctrl.state.lines[0]!.text).toBe('• hello')
    expect(ctrl.state.lines[0]!.content).toBe('hello')
  })

  it('"[] " converts to unchecked checkbox prefix', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[] ', 3)
    expect(ctrl.state.lines[0]!.text).toBe('☐ ')
    expect(ctrl.state.lines[0]!.prefix).toBe('☐ ')
    expect(ctrl.state.lines[0]!.content).toBe('')
    expect(ctrl.state.lines[0]!.cursorPosition).toBe(2)
  })

  it('"[x] " converts to checked checkbox prefix', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[x] ', 4)
    expect(ctrl.state.lines[0]!.text).toBe('☑ ')
    expect(ctrl.state.lines[0]!.prefix).toBe('☑ ')
    expect(ctrl.state.lines[0]!.content).toBe('')
    expect(ctrl.state.lines[0]!.cursorPosition).toBe(2)
  })

  it('does not convert "[]" without trailing space', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[]', 2)
    expect(ctrl.state.lines[0]!.text).toBe('[]')
  })

  it('does not convert "[x]" without trailing space', () => {
    const ctrl = controllerWithLines('')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[x]', 3)
    expect(ctrl.state.lines[0]!.text).toBe('[x]')
  })

  it('does not convert when line already has bullet prefix', () => {
    const ctrl = controllerWithLines(BULLET + 'text')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '* more', 6)
    expect(ctrl.state.lines[0]!.text).toBe('• * more')
  })

  it('does not convert when line already has checkbox prefix', () => {
    const ctrl = controllerWithLines(CHECKBOX_UNCHECKED + 'text')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '* more', 6)
    expect(ctrl.state.lines[0]!.text).toBe('☐ * more')
  })

  it('converts on indented line (tabs-only prefix)', () => {
    const ctrl = controllerWithLines('\t')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '* hello', 7)
    expect(ctrl.state.lines[0]!.text).toBe('\t• hello')
    expect(ctrl.state.lines[0]!.prefix).toBe('\t• ')
    expect(ctrl.state.lines[0]!.content).toBe('hello')
  })

  it('"[] " converts on indented line', () => {
    const ctrl = controllerWithLines('\t')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[] ', 3)
    expect(ctrl.state.lines[0]!.text).toBe('\t☐ ')
    expect(ctrl.state.lines[0]!.prefix).toBe('\t☐ ')
  })

  it('"[x] " converts on indented line', () => {
    const ctrl = controllerWithLines('\t')
    ctrl.updateLineContent(ctrl.state.lines[0]!.effectiveId, '[x] ', 4)
    expect(ctrl.state.lines[0]!.text).toBe('\t☑ ')
    expect(ctrl.state.lines[0]!.prefix).toBe('\t☑ ')
  })
})
