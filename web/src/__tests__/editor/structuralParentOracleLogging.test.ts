import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { LineState } from '../../editor/LineState'
import {
  findParentBranchIdViolations,
  findStructuralPointerAnomalies,
  setStructuralParentOracleLogging,
  isStructuralParentOracleLoggingEnabled,
} from '../../editor/deriveParentBranchIds'
import { structuralMismatchStore } from '../../data/StructuralMismatchStore'

/**
 * Phase 6 real-data diagnostic: the pure drift finder plus the persistent store
 * that backs the command-bar counter and the Admin detail/copy view. Never
 * throws — tabs remain authoritative, so a drift is a signal, not data loss.
 */
function seeded(text: string, head: string, parent: string | null): LineState {
  const l = new LineState(text, undefined, [head])
  l.parentBranchId = parent
  return l
}

/** Root / A / \tChild — consistent by construction. */
function consistentLines(): LineState[] {
  return [seeded('Root', 'root', null), seeded('A', 'a', 'root'), seeded('\tChild', 'c', 'a')]
}

describe('findParentBranchIdViolations', () => {
  it('returns nothing when parentBranchId matches the tab layout', () => {
    expect(findParentBranchIdViolations(consistentLines())).toEqual([])
  })

  it('reports the drifted line with expected vs actual', () => {
    const lines = consistentLines()
    lines[2]!.parentBranchId = 'root' // should be 'a' per the tab layout
    expect(findParentBranchIdViolations(lines)).toEqual([
      { index: 2, text: '\tChild', expected: 'a', actual: 'root' },
    ])
  })
})

describe('findStructuralPointerAnomalies (tab-independent)', () => {
  it('accepts a well-formed pointer set', () => {
    expect(findStructuralPointerAnomalies(consistentLines())).toEqual([])
  })

  it('flags a dangling parent id', () => {
    const lines = consistentLines()
    lines[2]!.parentBranchId = 'no-such-line'
    const a = findStructuralPointerAnomalies(lines)
    expect(a).toHaveLength(1)
    expect(a[0]!.index).toBe(2)
    expect(a[0]!.expected).toContain('resolvable')
  })

  it('flags a forward reference (the only way a cycle can form)', () => {
    const lines = consistentLines()
    lines[1]!.parentBranchId = 'c' // 'c' is line 2, i.e. AFTER line 1
    const a = findStructuralPointerAnomalies(lines)
    expect(a).toHaveLength(1)
    expect(a[0]!.index).toBe(1)
    expect(a[0]!.expected).toContain('STRICTLY preceding')
  })

  it('flags a self reference', () => {
    const lines = consistentLines()
    lines[2]!.parentBranchId = 'c' // line 2's own head
    expect(findStructuralPointerAnomalies(lines)).toHaveLength(1)
  })

  it('surfaces through findParentBranchIdViolations, so the diagnostic records it', () => {
    const lines = consistentLines()
    lines[2]!.parentBranchId = 'no-such-line'
    expect(findParentBranchIdViolations(lines)[0]!.index).toBe(2)
  })
})

describe('StructuralMismatchStore', () => {
  beforeEach(() => {
    localStorage.clear()
    structuralMismatchStore.clear()
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })
  afterEach(() => {
    vi.restoreAllMocks()
    structuralMismatchStore.clear()
    setStructuralParentOracleLogging(false)
  })

  const drift = [{ index: 2, text: '\tChild', expected: 'a', actual: 'root' }]

  it('records a distinct mismatch and exposes it to the counter', () => {
    expect(structuralMismatchStore.distinctCount).toBe(0)
    structuralMismatchStore.record('note-1', drift, 'pointer')
    expect(structuralMismatchStore.distinctCount).toBe(1)
  })

  it('dedupes the same drift on the same note into one record with an occurrence count', () => {
    structuralMismatchStore.record('note-1', drift, 'pointer')
    structuralMismatchStore.record('note-1', drift, 'pointer')
    structuralMismatchStore.record('note-1', drift, 'pointer')
    expect(structuralMismatchStore.distinctCount).toBe(1)
    expect(structuralMismatchStore.getAll()[0]!.occurrences).toBe(3)
  })

  it('treats the same drift on a different note as distinct', () => {
    structuralMismatchStore.record('note-1', drift, 'pointer')
    structuralMismatchStore.record('note-2', drift, 'pointer')
    expect(structuralMismatchStore.distinctCount).toBe(2)
  })

  it('ignores an empty violation list', () => {
    structuralMismatchStore.record('note-1', [], 'pointer')
    expect(structuralMismatchStore.distinctCount).toBe(0)
  })

  it('notifies subscribers so the counter re-renders', () => {
    const cb = vi.fn()
    const unsub = structuralMismatchStore.subscribe(cb)
    structuralMismatchStore.record('note-1', drift, 'pointer')
    expect(cb).toHaveBeenCalled()
    unsub()
  })

  it('persists across a reload and survives clear()', () => {
    structuralMismatchStore.record('note-1', drift, 'pointer')
    expect(localStorage.getItem('structuralParentMismatches')).toContain('note-1')
    structuralMismatchStore.clear()
    expect(structuralMismatchStore.distinctCount).toBe(0)
  })

  it('formats a copyable report containing the note and the drifted line', () => {
    structuralMismatchStore.record('note-1', drift, 'pointer')
    const report = structuralMismatchStore.formatForClipboard()
    expect(report).toContain('note-1')
    expect(report).toContain('tab layout implies "a"')
    expect(report).toContain('parentBranchId="root"')
  })

  it('reports emptiness when nothing has been recorded', () => {
    expect(structuralMismatchStore.formatForClipboard()).toBe(
      'No structural parent mismatches recorded.',
    )
  })

  it('logging flag toggles', () => {
    setStructuralParentOracleLogging(true)
    expect(isStructuralParentOracleLoggingEnabled()).toBe(true)
    setStructuralParentOracleLogging(false)
    expect(isStructuralParentOracleLoggingEnabled()).toBe(false)
  })
})
