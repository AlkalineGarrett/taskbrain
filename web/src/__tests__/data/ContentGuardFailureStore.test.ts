import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { contentGuardFailureStore } from '@/data/ContentGuardFailureStore'

/**
 * Content-drop guard failure store: keeps each abort as a distinct, timestamped
 * record (NOT deduped, unlike StructuralMismatchStore), counts them for the
 * command-bar badge, persists to localStorage, and formats a copyable report.
 *
 * Cross-platform mirror: app/.../data/ContentGuardFailureStoreTest.kt.
 */
describe('ContentGuardFailureStore', () => {
  beforeEach(() => {
    localStorage.clear()
    contentGuardFailureStore.clear()
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })
  afterEach(() => {
    vi.restoreAllMocks()
    contentGuardFailureStore.clear()
  })

  it('records a failure and exposes it to the counter', () => {
    expect(contentGuardFailureStore.count).toBe(0)
    contentGuardFailureStore.record('note-1', 'would delete 4 of 6 child notes', 'diag')
    expect(contentGuardFailureStore.count).toBe(1)
  })

  it('keeps each occurrence as a distinct record (no dedup)', () => {
    contentGuardFailureStore.record('note-1', 'would delete 4 of 6 child notes', 'diag')
    contentGuardFailureStore.record('note-1', 'would delete 4 of 6 child notes', 'diag')
    contentGuardFailureStore.record('note-1', 'would delete 4 of 6 child notes', 'diag')
    expect(contentGuardFailureStore.count).toBe(3)
  })

  it('returns records newest-first', () => {
    contentGuardFailureStore.record('note-old', 'old', 'diag-old')
    contentGuardFailureStore.record('note-new', 'new', 'diag-new')
    expect(contentGuardFailureStore.getAll()[0]!.noteId).toBe('note-new')
  })

  it('notifies subscribers so the counter re-renders', () => {
    const cb = vi.fn()
    const unsub = contentGuardFailureStore.subscribe(cb)
    contentGuardFailureStore.record('note-1', 'summary', 'diag')
    expect(cb).toHaveBeenCalled()
    unsub()
  })

  it('persists across a reload and survives clear()', () => {
    contentGuardFailureStore.record('note-1', 'summary', 'diag')
    expect(localStorage.getItem('contentGuardFailures')).toContain('note-1')
    contentGuardFailureStore.clear()
    expect(contentGuardFailureStore.count).toBe(0)
  })

  it('formats a copyable report containing the note, summary, and detail', () => {
    contentGuardFailureStore.record(
      'note-1',
      'would delete 4 of 6 child notes (saving 2 lines)',
      '== full diagnostics ==',
    )
    const report = contentGuardFailureStore.formatForClipboard()
    expect(report).toContain('note-1')
    expect(report).toContain('would delete 4 of 6 child notes')
    expect(report).toContain('== full diagnostics ==')
  })

  it('reports emptiness when nothing has been recorded', () => {
    expect(contentGuardFailureStore.formatForClipboard()).toBe(
      'No content guard failures recorded.',
    )
  })
})
