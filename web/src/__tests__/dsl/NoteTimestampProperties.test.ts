import { describe, expect, it } from 'vitest'
import { getProperty } from '@/dsl/runtime/NotePropertyHandler'
import { noteVal } from '@/dsl/runtime/DslValue'
import type { Note } from '@/data/Note'
import type { Environment } from '@/dsl/runtime/Environment'

/**
 * `.created` / `.modified` are local wall-clock datetimes, like `now` / `datetime()` and like
 * Android (NotePropertyHandler.kt uses ZoneId.systemDefault()). They were UTC on web, so
 * comparisons against datetime() were off by the UTC offset.
 */
describe('note timestamp properties', () => {
  const instant = new Date(2026, 0, 2, 3, 4, 5) // local time
  const ts = { toDate: () => instant }
  const note = { id: 'n', text: 'n', createdAt: ts, updatedAt: ts } as unknown as Note
  const local = '2026-01-02T03:04:05'
  it.each(['created', 'modified'])('.%s is the local wall-clock time', (property) => {
    const value = getProperty(noteVal(note), property, {} as Environment) as { value: string }
    expect(value.value).toBe(local)
  })
})
