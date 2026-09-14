import { describe, it, expect, vi, beforeEach } from 'vitest'

// Capture the collection path + doc id in the returned handles so we can assert on them.
vi.mock('firebase/firestore', () => ({
  collection: vi.fn((_db, ...path: string[]) => ({ __path: path })),
  doc: vi.fn((col: unknown, id: string) => ({ __col: col, __id: id })),
  getDocs: vi.fn(),
  setDoc: vi.fn().mockResolvedValue(undefined),
  query: vi.fn((col: unknown, ...constraints: unknown[]) => ({ __col: col, __constraints: constraints })),
  orderBy: vi.fn((f: unknown) => ({ __orderBy: f })),
  limit: vi.fn((n: number) => ({ __limit: n })),
  startAfter: vi.fn((v: unknown) => ({ __startAfter: v })),
  documentId: vi.fn(() => '__name__'),
}))

import { LineHistoryRepository, occurrenceId, type LineHistoryEntry } from '../../data/LineHistoryRepository'
import { setDoc, getDocs, collection, startAfter, orderBy, limit } from 'firebase/firestore'

const USER_ID = 'u1'

function makeRepo(): LineHistoryRepository {
  const repo = new LineHistoryRepository()
  repo.attach({} as never, { currentUser: { uid: USER_ID } } as never)
  return repo
}

describe('occurrenceId', () => {
  it('is deterministic, zero-padded, and anchor-sortable', () => {
    expect(occurrenceId(1000)).toBe(occurrenceId(1000)) // deterministic → idempotent dedup
    expect(occurrenceId(1000)).toHaveLength(16) // zero-padded fixed width
    expect(occurrenceId(2) < occurrenceId(10)).toBe(true) // sorts by anchor, not by string length
    expect(occurrenceId(0)).toBe('0000000000000000')
  })

  it('rejects a negative anchor', () => {
    expect(() => occurrenceId(-1)).toThrow()
  })
})

describe('LineHistoryRepository.append', () => {
  beforeEach(() => vi.clearAllMocks())

  it('writes under top-level lineHistory/{branchId}/occurrences/{occurrenceId} with a userId, omitting null fields', async () => {
    await makeRepo().append({ branchId: 'b1', anchorMs: 1_700_000_000_000, glyph: '☐', due: '2026-04-15T17:00:00', resolvedAt: null })

    expect(collection).toHaveBeenCalledWith(expect.anything(), 'lineHistory', 'b1', 'occurrences')
    const [ref, data] = vi.mocked(setDoc).mock.calls[0]!
    expect((ref as unknown as { __id: string }).__id).toBe(occurrenceId(1_700_000_000_000))
    // userId is stamped for the ownership rule; the null resolvedAt is omitted.
    expect(data).toEqual({ userId: USER_ID, branchId: 'b1', anchorMs: 1_700_000_000_000, glyph: '☐', due: '2026-04-15T17:00:00' })
    expect((data as Record<string, unknown>).resolvedAt).toBeUndefined()
  })

  it('re-appending the same (branch, anchor) targets the same doc id → idempotent (set overwrites)', async () => {
    const repo = makeRepo()
    const entry: LineHistoryEntry = { branchId: 'b1', anchorMs: 5000, glyph: '☑', due: null, resolvedAt: null }
    await repo.append(entry)
    await repo.append(entry)
    const id1 = (vi.mocked(setDoc).mock.calls[0]![0] as unknown as { __id: string }).__id
    const id2 = (vi.mocked(setDoc).mock.calls[1]![0] as unknown as { __id: string }).__id
    expect(id1).toBe(id2)
  })
})

describe('LineHistoryRepository.readPage', () => {
  beforeEach(() => vi.clearAllMocks())

  it('maps a page of entries, defaulting missing optional fields to null', async () => {
    vi.mocked(getDocs).mockResolvedValue({
      size: 2,
      docs: [
        { data: () => ({ branchId: 'b1', anchorMs: 1000, glyph: '☑', due: 'D1', resolvedAt: 'R1' }) },
        { data: () => ({ branchId: 'b1', anchorMs: 2000, glyph: '☐', due: 'D2' }) },
      ],
    } as never)

    const page = await makeRepo().readPage('b1', 50)
    expect(page).toEqual([
      { branchId: 'b1', anchorMs: 1000, glyph: '☑', due: 'D1', resolvedAt: 'R1' },
      { branchId: 'b1', anchorMs: 2000, glyph: '☐', due: 'D2', resolvedAt: null },
    ])
  })

  it('adds a startAfter(anchor) cursor only when paging past the first page', async () => {
    vi.mocked(getDocs).mockResolvedValue({ size: 0, docs: [] } as never)
    const repo = makeRepo()

    await repo.readPage('b1', 50)
    expect(startAfter).not.toHaveBeenCalled()

    await repo.readPage('b1', 50, 2000)
    expect(startAfter).toHaveBeenCalledWith(occurrenceId(2000))
  })
})

it('requests only the newest occurrence for the implicit view', async () => {
  vi.mocked(getDocs).mockResolvedValue({ size: 0, docs: [] } as never)
  await makeRepo().readPage('b1', 1, null, true)
  expect(orderBy).toHaveBeenLastCalledWith('__name__', 'desc')
  expect(limit).toHaveBeenLastCalledWith(1)
})
