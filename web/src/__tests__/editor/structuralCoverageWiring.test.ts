import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { EditorState } from '../../editor/EditorState'
import { setStructuralParentOracleLogging } from '../../editor/deriveParentBranchIds'
import { structuralCoverageStore } from '../../data/StructuralCoverageStore'

/**
 * Phase 6 coverage WIRING: proves the label threaded through each choke
 * (`reassignParentsFromDepths` / `reassignParentsFromTabs`) and the two checks
 * actually reaches the store when a real editor op runs with logging enabled.
 * The store's own semantics are covered by StructuralCoverageStore.test.ts.
 */
describe('structural coverage wiring', () => {
  beforeEach(() => {
    localStorage.clear()
    structuralCoverageStore.clear()
    vi.spyOn(console, 'error').mockImplementation(() => {})
    setStructuralParentOracleLogging(true)
  })
  afterEach(() => {
    vi.restoreAllMocks()
    structuralCoverageStore.clear()
    setStructuralParentOracleLogging(false)
  })

  function counts(): Record<string, number> {
    // Parse the report's "label xN" lines into a map for assertions.
    const out: Record<string, number> = {}
    for (const line of structuralCoverageStore.formatForClipboard().split('\n')) {
      const m = line.match(/^..(\S+)\s+x(\d+)/)
      if (m) out[m[1]!] = Number(m[2])
    }
    return out
  }

  it('records load-seed and stored-check on init', () => {
    const state = new EditorState()
    state.initFromNoteLines([{ text: 'Root', branchIds: ['root'] }])
    const c = counts()
    expect(c['load-seed']).toBeGreaterThanOrEqual(1)
    expect(c['stored-check']).toBeGreaterThanOrEqual(1)
  })

  it('records indent + pointer-check when a line is indented', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    structuralCoverageStore.clear() // drop the construction-time load-seed
    c.state.focusedLineIndex = 2
    c.state.clearSelection()
    c.state.indentInternal()
    const m = counts()
    expect(m['indent']).toBe(1)
    expect(m['pointer-check']).toBeGreaterThanOrEqual(1)
    expect(m['move'] ?? 0).toBe(0) // labels don't bleed across ops
  })

  it('records unindent', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: '\tA', branchIds: ['a'] },
    )
    structuralCoverageStore.clear()
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.unindentInternal()
    expect(counts()['unindent']).toBe(1)
  })

  it('records move (not recycle) for a direct line move', () => {
    const c = controllerWith(
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
    )
    structuralCoverageStore.clear()
    c.state.moveLinesInternal(0, 0, 2)
    const m = counts()
    expect(m['move']).toBe(1)
    expect(m['recycle'] ?? 0).toBe(0)
  })

  it('records nothing when logging is disabled', () => {
    setStructuralParentOracleLogging(false)
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
    )
    c.state.focusedLineIndex = 1
    c.state.clearSelection()
    c.state.indentInternal()
    expect(structuralCoverageStore.exercisedCount).toBe(0)
  })
})
