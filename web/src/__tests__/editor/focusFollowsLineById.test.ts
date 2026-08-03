import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'

/**
 * Stage 1 of the index→line-ID refactor: focus is stored as `focusedLineId`
 * (a stable `effectiveId`), so it follows its line across a reorder instead of
 * staying pinned to an array position.
 */
describe('focus follows its line by id across a move', () => {
  it('keeps focus on the moved line, not the line now at the old index', () => {
    const c = controllerWith(
      { text: 'root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
    )
    // Focus B (index 2) and capture its identity.
    c.state.focusedLineIndex = 2
    const focusedId = c.state.currentLine!.effectiveId
    expect(focusedId).toBe('b')

    // Move B up one (B and A swap): B is now at index 1.
    c.state.moveLinesInternal(2, 2, 1)

    expect(c.state.currentLine!.effectiveId).toBe('b') // focus followed the line
    expect(c.state.focusedLineIndex).toBe(1) // ...to its new position
    expect(c.state.focusedLineId).toBe('b')
  })

  it('focusedLineIndex shim round-trips through focusedLineId', () => {
    const c = controllerWith(
      { text: 'root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    c.state.focusedLineIndex = 2
    expect(c.state.focusedLineId).toBe('b')
    c.state.focusedLineId = 'a'
    expect(c.state.focusedLineIndex).toBe(1)
    // Absent id resolves to 0 (never out of range).
    c.state.focusedLineId = 'nope'
    expect(c.state.focusedLineIndex).toBe(0)
  })

  it('clamps an out-of-range focusedLineIndex to the last line, not line 0', () => {
    const c = controllerWith(
      { text: 'root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    // Overshoot the end (e.g. focus set past a just-shrunk line list).
    c.state.focusedLineIndex = 99
    expect(c.state.focusedLineIndex).toBe(2) // clamped to last, not 0
    expect(c.state.currentLine!.effectiveId).toBe('b')
    // Negative also clamps to 0.
    c.state.focusedLineIndex = -5
    expect(c.state.focusedLineIndex).toBe(0)
  })
})
