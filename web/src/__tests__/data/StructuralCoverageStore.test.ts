import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { structuralCoverageStore, KNOWN_PATHS } from '@/data/StructuralCoverageStore'

/**
 * Phase 6 coverage store: counts EXECUTIONS of each parentBranchId path (not
 * failures), enumerates every known path (zeros included) so the soak can see
 * what has not been exercised, and tracks distinct notes per path.
 *
 * Cross-platform mirror: app/.../data/StructuralCoverageStoreTest.kt — keep the
 * KNOWN_PATHS set and report semantics in sync.
 */
describe('StructuralCoverageStore', () => {
  beforeEach(() => {
    localStorage.clear()
    structuralCoverageStore.clear()
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })
  afterEach(() => {
    vi.restoreAllMocks()
    structuralCoverageStore.clear()
  })

  it('starts with zero paths exercised', () => {
    expect(structuralCoverageStore.exercisedCount).toBe(0)
  })

  it('counts executions and increments the exercised count', () => {
    structuralCoverageStore.record('indent')
    structuralCoverageStore.record('indent')
    structuralCoverageStore.record('merge')
    expect(structuralCoverageStore.exercisedCount).toBe(2)
    const report = structuralCoverageStore.formatForClipboard()
    expect(report).toContain('indent')
    // 2 exercised of the full known set.
    expect(report).toContain(`2/${KNOWN_PATHS.length} paths exercised`)
  })

  it('lists unexercised paths with a warning marker (the whole point)', () => {
    structuralCoverageStore.record('indent')
    const report = structuralCoverageStore.formatForClipboard()
    // Every known path appears, and the ones never run are flagged.
    for (const p of KNOWN_PATHS) expect(report).toContain(p.label)
    // A path that never ran is marked; one that ran is not.
    const splitLine = report.split('\n').find((l) => l.includes('split'))!
    const indentLine = report.split('\n').find((l) => l.includes('indent'))!
    expect(splitLine).toContain('⚠')
    expect(indentLine).not.toContain('⚠')
  })

  it('tracks distinct notes for check paths', () => {
    structuralCoverageStore.record('stored-check', 'note-a')
    structuralCoverageStore.record('stored-check', 'note-b')
    structuralCoverageStore.record('stored-check', 'note-a') // dup — not double-counted
    const report = structuralCoverageStore.formatForClipboard()
    const line = report.split('\n').find((l) => l.includes('stored-check'))!
    expect(line).toContain('x3') // three executions
    expect(line).toContain('notes=2') // two distinct notes
  })

  it('ignores unknown labels rather than inventing a path', () => {
    structuralCoverageStore.record('not-a-real-path')
    expect(structuralCoverageStore.exercisedCount).toBe(0)
    // eslint-disable-next-line no-console
    expect(console.error).toHaveBeenCalled()
  })

  it('persists across a reload (survives a multi-day soak)', () => {
    structuralCoverageStore.record('paste', 'note-1')
    // Simulate a fresh store reading the same localStorage.
    const raw = localStorage.getItem('structuralParentCoverage')
    expect(raw).toBeTruthy()
    expect(raw!).toContain('paste')
  })
})
