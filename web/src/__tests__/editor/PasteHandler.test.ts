import { describe, it, expect } from 'vitest'
import { LineState } from '../../editor/LineState'
import { SELECTION_NONE, type EditorSelection } from '../../editor/EditorSelection'
import { executePaste, isFullLineSelection } from '../../editor/PasteHandler'
import { type ParsedLine, parseClipboardContent } from '../../editor/ClipboardParser'

function lines(...texts: string[]): LineState[] {
  return texts.map(t => new LineState(t))
}

function lineTexts(ls: LineState[]): string[] {
  return ls.map(l => l.text)
}

function sel(start: number, end: number): EditorSelection {
  return { start, end }
}

function parsed(indent: number, bullet: string, content: string): ParsedLine {
  return { indent, bullet, content }
}

// Helper: place cursor at a position in a specific line
function withCursor(ls: LineState[], lineIndex: number, cursor: number): LineState[] {
  ls[lineIndex]!.updateFull(ls[lineIndex]!.text, cursor)
  return ls
}

describe('isFullLineSelection', () => {
  it('detects full single line selection', () => {
    const ls = lines('hello', 'world')
    // "hello" is offsets 0-5, "world" is offsets 6-11
    expect(isFullLineSelection(ls, sel(0, 5))).toBe(true)
  })

  it('detects full multi-line selection', () => {
    const ls = lines('hello', 'world')
    expect(isFullLineSelection(ls, sel(0, 11))).toBe(true)
  })

  it('rejects partial selection', () => {
    const ls = lines('hello', 'world')
    expect(isFullLineSelection(ls, sel(1, 5))).toBe(false) // doesn't start at line beginning
    expect(isFullLineSelection(ls, sel(0, 3))).toBe(false) // doesn't end at line end
  })

  it('detects selection ending at start of next line', () => {
    const ls = lines('hello', 'world')
    // offset 6 = start of "world" line, which means "hello\n" is selected
    expect(isFullLineSelection(ls, sel(0, 6))).toBe(true)
  })
})

describe('Rule 5: single-line plain text paste', () => {
  it('inserts at cursor', () => {
    const ls = withCursor(lines('hello'), 0, 5)
    const result = executePaste(ls, 0, SELECTION_NONE, [parsed(0, '', ' world')])
    expect(lineTexts(result.lines)).toEqual(['hello world'])
  })

  it('replaces selection', () => {
    const ls = lines('hello world')
    const result = executePaste(ls, 0, sel(6, 11), [parsed(0, '', 'earth')])
    expect(lineTexts(result.lines)).toEqual(['hello earth'])
  })
})

describe('Rule 3: full-line replacement', () => {
  it('replaces selected lines with pasted lines', () => {
    // "• hello" (0-7), "• world" (8-15)
    const ls = lines('• hello', '• world')
    const result = executePaste(ls, 0, sel(0, 15), [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two'])
  })

  it('preserves lines before and after selection', () => {
    const ls = lines('before', '• hello', '• world', 'after')
    // "• hello" starts at offset 7, "• world" ends at offset 22
    const result = executePaste(ls, 1, sel(7, 22), [
      parsed(0, '☐ ', 'replaced'),
    ])
    expect(lineTexts(result.lines)).toEqual(['before', '☐ replaced', 'after'])
  })

  it('does not adopt destination prefix for unprefixed paste', () => {
    const ls = lines('• hello', '• world')
    const result = executePaste(ls, 0, sel(0, 15), [
      parsed(0, '', 'plain one'),
      parsed(0, '', 'plain two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['plain one', 'plain two'])
  })
})

describe('Rule 2: mid-line split for multi-line paste', () => {
  it('splits at cursor and inserts pasted lines between halves', () => {
    const ls = withCursor(lines('• hello'), 0, 4) // cursor after "he" in content: "• he|llo"
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['• he', '☐ one', '☐ two', '• llo'])
  })

  it('drops empty leading half when cursor is at start of content', () => {
    const ls = withCursor(lines('• hello'), 0, 2) // cursor at "• |hello" (prefix length = 2)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two', '• hello'])
  })

  it('drops empty trailing half when cursor is at end of content', () => {
    const ls = withCursor(lines('• hello'), 0, 7) // cursor at "• hello|" (end)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['• hello', '☐ one', '☐ two'])
  })

  it('handles partial single-line selection with split', () => {
    const ls = lines('• hello')
    // Select "ll" in "• hello": prefix is "• " (2 chars), content "hello"
    // global offsets: "• hello" -> "ll" is at positions 4-6
    const result = executePaste(ls, 0, sel(4, 6), [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    expect(lineTexts(result.lines)).toEqual(['• he', '☐ one', '☐ two', '• o'])
  })
})

describe('Rule 1: prefix merging', () => {
  it('source prefix wins when source has prefix', () => {
    const ls = withCursor(lines('• hello'), 0, 7)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    // Source ☐ wins over destination •
    expect(lineTexts(result.lines)).toEqual(['• hello', '☐ one', '☐ two'])
  })

  it('adopts destination prefix when source has no prefix', () => {
    const ls = withCursor(lines('☐ hello'), 0, 7)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '', 'one'),
      parsed(0, '', 'two'),
    ])
    // Source has no prefix -> adopts ☐ from destination
    expect(lineTexts(result.lines)).toEqual(['☐ hello', '☐ one', '☐ two'])
  })

  it('per-line prefix adoption: mixed source prefixes', () => {
    const ls = withCursor(lines('☐ hello'), 0, 7)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '• ', 'bullet'),    // has prefix -> keeps •
      parsed(0, '', 'plain'),        // no prefix -> adopts ☐
      parsed(0, '☑ ', 'checked'),   // has prefix -> keeps ☑
    ])
    expect(lineTexts(result.lines)).toEqual([
      '☐ hello', '• bullet', '☐ plain', '☑ checked',
    ])
  })
})

describe('Checkbox duplication (glyph in plain-text paste)', () => {
  // End-to-end (parse + execute): pasting plain text whose first line carries a
  // checkbox glyph onto a checkbox line must merge (source prefix wins), never
  // insert the glyph into content as a second, non-functional checkbox.
  it('pasting spaced checkbox plaintext onto a checkbox line does not duplicate the glyph', () => {
    const ls = withCursor(lines('☐ task'), 0, 6) // cursor at end of "☐ task"
    const result = executePaste(ls, 0, SELECTION_NONE, parseClipboardContent('   ☐ hello', null))
    expect(lineTexts(result.lines)).toEqual(['☐ task', '☐ hello'])
  })

  it('pasting spaceless checkbox plaintext onto an empty checkbox line does not duplicate the glyph', () => {
    const ls = withCursor(lines('☐ '), 0, 2) // empty checkbox line, cursor at end
    const result = executePaste(ls, 0, SELECTION_NONE, parseClipboardContent('☐hello', null))
    expect(lineTexts(result.lines)).toEqual(['☐ hello'])
  })
})

describe('Rule 4: relative indent shifting', () => {
  it('shifts indentation to match destination', () => {
    // Post-flip the editor text is tab-free; the destination's depth is structural.
    // "• hello" sits at structural depth 1 (child of a top-level line), so the
    // relative indent shift must anchor on depth 1, not the (zero) tab count.
    const root = new LineState('Root', undefined, ['root'])
    const top = new LineState('• top', undefined, ['top'])
    top.parentBranchId = 'root'
    const dest = new LineState('• hello', 7, ['h'])
    dest.parentBranchId = 'top'
    const ls = [root, top, dest]
    const result = executePaste(ls, 2, SELECTION_NONE, [
      parsed(2, '☐ ', 'parent'),   // indent 2
      parsed(3, '☐ ', 'child'),    // indent 3
      parsed(2, '☐ ', 'sibling'),  // indent 2
    ])
    // dest depth = 1, delta = 1 - 2 = -1, so 2->1, 3->2, 2->1
    expect(lineTexts(result.lines)).toEqual([
      'Root',
      '• top',
      '• hello',
      '\t☐ parent',
      '\t\t☐ child',
      '\t☐ sibling',
    ])
  })

  it('clamps indent to zero', () => {
    const ls = withCursor(lines('• hello'), 0, 7) // indent level 0
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(1, '☐ ', 'one'),   // indent 1
      parsed(0, '☐ ', 'two'),   // indent 0 -> would become -1, clamped to 0
    ])
    // delta = 0 - 1 = -1, so 1->0, 0->0(clamped)
    expect(lineTexts(result.lines)).toEqual(['• hello', '☐ one', '☐ two'])
  })
})

describe('combined scenarios from spec', () => {
  it('multi-line paste onto prefix-only line (source has prefix)', () => {
    const ls = withCursor(lines('• '), 0, 2) // prefix-only, cursor after "• "
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    // Prefix-only line is replaced (no content to preserve)
    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two'])
  })

  it('multi-line paste onto prefix-only line (source has no prefix)', () => {
    const ls = withCursor(lines('• '), 0, 2)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '', 'one'),
      parsed(0, '', 'two'),
    ])
    // Adopt destination bullet; prefix-only line is replaced
    expect(lineTexts(result.lines)).toEqual(['• one', '• two'])
  })

  it('external plain text paste onto checkbox line', () => {
    const ls = withCursor(lines('☐ '), 0, 2)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '', 'one'),
      parsed(0, '', 'two'),
      parsed(0, '', 'three'),
    ])
    // Prefix-only checkbox line is replaced
    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two', '☐ three'])
  })

  it('partial multi-line selection replacement', () => {
    // "• hello" (0-7) \n "• world" (8-15)
    // Select "llo\n• wor" = offsets 4-13
    const ls = lines('• hello', '• world')
    const result = executePaste(ls, 0, sel(4, 13), [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    // Leading: "• he", trailing: "• ld"
    expect(lineTexts(result.lines)).toEqual(['• he', '☐ one', '☐ two', '• ld'])
  })

  it('paste onto empty line replaces it', () => {
    const ls = withCursor(lines(''), 0, 0)
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])
    // Empty line is replaced, not scooted down
    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two'])
  })
})

describe('noteId preservation across paste', () => {
  it('mid-line paste preserves destLine noteId on leading half', () => {
    const ls = withCursor(
      [new LineState('• hello', undefined, ['note_1'])],
      0, 4, // cursor after "he"
    )
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])

    expect(lineTexts(result.lines)).toEqual(['• he', '☐ one', '☐ two', '• llo'])
    expect(result.lines[0]!.branchIds).toEqual(['note_1'])
    expect(result.lines[1]!.branchIds[0]).toMatch(/^[A-Za-z0-9]{20}$/)
    expect(result.lines[2]!.branchIds[0]).toMatch(/^[A-Za-z0-9]{20}$/)
    expect(result.lines[3]!.branchIds[0]).toMatch(/^[A-Za-z0-9]{20}$/)
  })

  it('paste at start of content keeps destLine noteId on trailing half', () => {
    const ls = withCursor(
      [new LineState('• hello', undefined, ['note_1'])],
      0, 2, // cursor just after "• " prefix
    )
    const result = executePaste(ls, 0, SELECTION_NONE, [
      parsed(0, '☐ ', 'one'),
      parsed(0, '☐ ', 'two'),
    ])

    expect(lineTexts(result.lines)).toEqual(['☐ one', '☐ two', '• hello'])
    expect(result.lines[2]!.branchIds).toEqual(['note_1'])
  })

  it('single-line paste with selection preserves startLine branchIds', () => {
    const ls = [
      new LineState('alpha', undefined, ['note_1']),
      new LineState('beta', undefined, ['note_2']),
    ]
    // Select "pha\nbe" (covers end of line 0 + start of line 1).
    // line 0 = "alpha" (0..5); newline at 5; line 1 = "beta" (6..10)
    const result = executePaste(ls, 0, sel(2, 8), [parsed(0, '', 'MID')])
    expect(lineTexts(result.lines)).toEqual(['alMIDta'])
    expect(result.lines[0]!.branchIds).toEqual(['note_1'])
  })

  it('line-terminated paste before an existing bullet line keeps its noteId', () => {
    const ls = withCursor(
      [
        new LineState('Packing ', undefined, ['root']),
        new LineState('• Tagines', undefined, ['child_1']),
        new LineState('• ', undefined, ['child_2']), // pre-existing empty bullet
      ],
      2, 2,
    )
    const result = executePaste(ls, 2, SELECTION_NONE, [
      parsed(0, '• ', '4 drawers'),
      parsed(0, '• ', 'Swig drinkers'),
      parsed(0, '', ''), // trailing newline → isLineTerminated
    ])

    expect(lineTexts(result.lines)).toEqual([
      'Packing ',
      '• Tagines',
      '• 4 drawers',
      '• Swig drinkers',
      '• ',
    ])
    // The surviving "• " line keeps its real noteId — no null-id at save time.
    expect(result.lines[4]!.branchIds).toEqual(['child_2'])
  })
})

describe('full-line cut-paste at position 0 (end-to-end with parser)', () => {
  it('prefixed line with trailing newline inserts before destination', () => {
    const clipboardText = '☐ cut task\n'
    const parsedLines = parseClipboardContent(clipboardText, null)

    const ls = withCursor(
      [new LineState('title'), new LineState('• existing', undefined, ['noteB'])],
      1, 0,
    )
    const cutLines = [new LineState('☐ cut task', undefined, ['noteA'])]
    const result = executePaste(ls, 1, SELECTION_NONE, parsedLines, cutLines)

    expect(lineTexts(result.lines)).toEqual(['title', '☐ cut task', '• existing'])
    expect(result.lines[1]!.branchIds).toEqual(['noteA'])
    expect(result.lines[2]!.branchIds).toEqual(['noteB'])
  })

  it('plain text with trailing newline inserts as line, not inline', () => {
    // "snacks\n" is a complete line — should NOT merge inline
    const clipboardText = 'snacks\n'
    const parsedLines = parseClipboardContent(clipboardText, null)

    const ls = withCursor(
      [new LineState('title'), new LineState('• existing', undefined, ['noteB'])],
      1, 0,
    )
    const result = executePaste(ls, 1, SELECTION_NONE, parsedLines)

    // Structured paste adopts destination bullet for unprefixed content (Rule 1)
    expect(lineTexts(result.lines)).toEqual(['title', '• snacks', '• existing'])
    expect(result.lines[2]!.branchIds).toEqual(['noteB'])
  })

  it('plain text without trailing newline merges inline', () => {
    // "snacks" is content, not a complete line — merges at cursor
    const clipboardText = 'snacks'
    const parsedLines = parseClipboardContent(clipboardText, null)

    const ls = withCursor(
      [new LineState('title'), new LineState('• existing')],
      1, 2, // cursor after "• "
    )
    const result = executePaste(ls, 1, SELECTION_NONE, parsedLines)

    expect(lineTexts(result.lines)).toEqual(['title', '• snacksexisting'])
  })

  it('multi-line with trailing newline produces correct line count', () => {
    const clipboardText = '☐ line A\n☐ line B\n'
    const parsedLines = parseClipboardContent(clipboardText, null)

    const ls = withCursor([new LineState('title'), new LineState('')], 1, 0)
    const result = executePaste(ls, 1, SELECTION_NONE, parsedLines)

    // 2 pasted lines, not 3
    expect(result.lines.filter(l => l.text.includes('line')).length).toBe(2)
  })

  it('line-terminated paste onto empty line preserves the empty line', () => {
    const clipboardText = 'snacks\n'
    const parsedLines = parseClipboardContent(clipboardText, null)

    const ls = withCursor([new LineState('title'), new LineState('')], 1, 0)
    const result = executePaste(ls, 1, SELECTION_NONE, parsedLines)

    // Empty line should be pushed down, not replaced
    expect(lineTexts(result.lines)).toEqual(['title', 'snacks', ''])
  })
})
