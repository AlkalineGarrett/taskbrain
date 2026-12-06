import { beforeEach, describe, expect, it, vi } from 'vitest'

const sdk = vi.hoisted(() => ({
  getDocs: vi.fn(), getDocsFromCache: vi.fn(), runTransaction: vi.fn(), onSnapshot: vi.fn(),
}))
vi.mock('firebase/firestore', () => sdk)
const usage = vi.hoisted(() => ({ recordRead: vi.fn(), recordWrite: vi.fn() }))
vi.mock('@/data/FirestoreUsage', () => ({ firestoreUsage: usage }))

import { getDocsRecorded, onSnapshotRecorded, runTransactionRecorded } from '@/data/firestoreIo'

beforeEach(() => vi.clearAllMocks())

describe('firestoreIo billing rules', () => {
  it('a server query bills at least one read; a cache read bills what it returned', async () => {
    sdk.getDocs.mockResolvedValue({ size: 0 })
    sdk.getDocsFromCache.mockResolvedValue({ size: 0 })
    await getDocsRecorded('q', {} as never)
    await getDocsRecorded('h', {} as never, { source: 'cache' })
    expect(usage.recordRead.mock.calls).toEqual([['q', 'GET_DOCS', 1], ['h', 'HYDRATE_CACHED', 0]])
  })

  it('a transaction records its reads, and a write only if it wrote', async () => {
    const tx = { get: vi.fn().mockResolvedValue({}), set: vi.fn() }
    sdk.runTransaction.mockImplementation(async (_db: unknown, fn: (t: unknown) => unknown) => fn(tx))
    await runTransactionRecorded('readOnly', {} as never, async (t) => { await t.get({} as never) })
    await runTransactionRecorded('writes', {} as never, async (t) => { t.set({} as never, { a: 1 }) })
    expect(tx.set).toHaveBeenCalledWith({}, { a: 1 })
    expect(usage.recordRead.mock.calls).toEqual([['readOnly', 'DOC_GET', 1]])
    expect(usage.recordWrite.mock.calls).toEqual([['writes', 'TRANSACTION', 1]])
  })

  it('classifies listener snapshots: initial load (all docs), local echo, then cached/fresh changes', () => {
    onSnapshotRecorded('l', { type: 'query' } as never, {}, () => {})
    const next = sdk.onSnapshot.mock.calls[0]![1] as (s: unknown) => void
    const snap = (pending: boolean, cache: boolean, docs: number, changes: number) => ({
      metadata: { hasPendingWrites: pending, fromCache: cache },
      docs: Array(docs), docChanges: () => Array(changes),
    })
    next(snap(false, true, 3, 3))
    next(snap(true, false, 3, 1))
    next(snap(false, true, 3, 2))
    next(snap(false, false, 3, 1))
    expect(usage.recordRead.mock.calls).toEqual([
      ['l', 'LISTENER_INITIAL_CACHED', 3], ['l', 'LISTENER_LOCAL_ECHO', 1],
      ['l', 'LISTENER_UPDATE_CACHED', 2], ['l', 'LISTENER_UPDATE_FRESH', 1],
    ])
  })
})
