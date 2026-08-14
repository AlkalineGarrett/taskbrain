import { describe, it, expect, vi } from 'vitest'
import { EditorController } from '@/editor/EditorController'
import { controllerWithTabs } from './idStabilityHelpers'

const mockClipboard = { writeText: vi.fn().mockResolvedValue(undefined) }
Object.defineProperty(navigator, 'clipboard', { value: mockClipboard, configurable: true })

describe('repro: cut a whole line whose next line is indented', () => {
  it('clipboard text should NOT carry the next line’s tabs', () => {
    const c = controllerWithTabs(
      { text: 'Title', branchIds: ['root'] },
      { text: 'parent', branchIds: ['p'] },
      { text: '\tchild', branchIds: ['c'] },
    )
    c.state.focusedLineIndex = 1
    c.state.selectLineRange(1, 1)
    const clip = c.cutSelection()
    // Expected: just the cut line + terminator, no stray "\t" line.
    expect(clip).toBe('parent\n')
  })

  it('pasting that cut line elsewhere adds no extra empty line', () => {
    const src = controllerWithTabs(
      { text: 'Title', branchIds: ['root'] },
      { text: 'parent', branchIds: ['p'] },
      { text: '\tchild', branchIds: ['c'] },
    )
    src.state.focusedLineIndex = 1
    src.state.selectLineRange(1, 1)
    const clip = src.cutSelection()!

    const dest = new EditorController(controllerWithTabs(
      { text: 'DestTitle', branchIds: ['droot'] },
      { text: 'here', branchIds: ['h'] },
    ).state)
    dest.state.focusedLineIndex = 1
    dest.state.lines[1]!.updateFull('here', 'here'.length)
    dest.paste(clip)

    // Line-terminated paste inserts the complete line before the cursor line —
    // exactly one new line, and critically NO trailing blank line.
    expect(dest.state.lines.map((l) => l.text)).toEqual(['DestTitle', 'parent', 'here'])
  })
})
