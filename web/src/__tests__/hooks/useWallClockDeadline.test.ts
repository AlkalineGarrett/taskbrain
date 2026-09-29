import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useWallClockDeadline } from '@/hooks/useWallClockDeadline'
import { nextCompletedOccurrenceAt, advanceCompletedOccurrence, stampResolvedAt } from '@/dsl/recurrenceBookkeeping'

describe('live recurring-task deadlines', () => {
  const start = Date.UTC(2026, 0, 1)
  const completed = '☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")} {.resolved_at: parse_datetime("2026-01-01 00:00:00")}'
  beforeEach(() => { vi.useFakeTimers(); vi.setSystemTime(start) })
  afterEach(() => vi.useRealTimers())

  it('rolls a completed task at one minute without navigation and only once', () => {
    let text = completed
    const transition = vi.fn(() => { text = advanceCompletedOccurrence(text, Date.now(), 'UTC')!.newLineText })
    const { rerender } = renderHook(() => useWallClockDeadline(nextCompletedOccurrenceAt(text, 'UTC'), 'note', transition))
    act(() => vi.advanceTimersByTime(59_999))
    expect(text).toBe(completed)
    act(() => vi.advanceTimersByTime(1))
    expect(text.startsWith('☐ Ping')).toBe(true)
    expect(text).not.toContain('.resolved_at')
    expect(text).toContain('2026-01-01 00:01:00')
    rerender()
    act(() => vi.advanceTimersByTime(120_000))
    expect(transition).toHaveBeenCalledTimes(1)
    expect(vi.getTimerCount()).toBe(0)
  })

  it('rearms when a schedule is edited and cancels when leaving the note', () => {
    const transition = vi.fn()
    const { rerender, unmount } = renderHook(({ at }) => useWallClockDeadline(at, 'note', transition), { initialProps: { at: start + 60_000 } })
    rerender({ at: start + 120_000 })
    act(() => vi.advanceTimersByTime(60_000))
    expect(transition).not.toHaveBeenCalled()
    unmount()
    act(() => vi.advanceTimersByTime(120_000))
    expect(transition).not.toHaveBeenCalled()
    expect(vi.getTimerCount()).toBe(0)
  })

  it('catches up once on resume after wall time passes while timers are suspended', () => {
    const transition = vi.fn()
    renderHook(() => useWallClockDeadline(start + 60_000, 'note', transition))
    vi.setSystemTime(start + 180_000)
    act(() => document.dispatchEvent(new Event('visibilitychange')))
    act(() => window.dispatchEvent(new Event('focus')))
    expect(transition).toHaveBeenCalledTimes(1)
  })

  it('never arms unchecked tasks', () => {
    for (const glyph of ['☐']) {
      expect(nextCompletedOccurrenceAt(completed.replace('☑', glyph), 'UTC')).toBeNull()
    }
  })

  // A recurring line with a due but no resolved_at yet: stampResolvedAt decides which glyphs
  // qualify to resolve (and thus can later advance). ☑ and a recurring ⊘ do; a standalone ▣
  // does NOT (it advances only when its parent advances); an unstamped ☐ has no next occurrence.
  const unstamped = '☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")}'
  it('stampResolvedAt qualifies checked and recurring-cancelled, excludes implied', () => {
    expect(stampResolvedAt(unstamped, start, 'UTC')).not.toBeNull()
    expect(stampResolvedAt(unstamped.replace('☑', '⊘'), start, 'UTC')).not.toBeNull()
    expect(stampResolvedAt(unstamped.replace('☑', '▣'), start, 'UTC')).toBeNull()
    expect(nextCompletedOccurrenceAt(unstamped.replace('☑', '☐'), 'UTC')).toBeNull()
  })
})
