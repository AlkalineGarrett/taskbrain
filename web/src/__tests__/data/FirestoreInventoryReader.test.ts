import { beforeEach, expect, it, vi } from 'vitest'
import type { Firestore } from 'firebase/firestore'
import { firestoreInventoryReader, waitForInventoryRequest } from '@/data/FirestoreAccountStats'
import { firestoreUsage } from '@/data/FirestoreUsage'
const io = vi.hoisted(() => ({ getDocs: vi.fn(), getDoc: vi.fn(), after: vi.fn((cursor: unknown) => ({ cursor })) }))
vi.mock('firebase/firestore', async importOriginal => ({
  ...await importOriginal<typeof import('firebase/firestore')>(),
  collection: (_db: unknown, path: string) => ({ path }),
  collectionGroup: (_db: unknown, path: string) => ({ group: path }),
  doc: (_db: unknown, path: string) => ({ path }),
  query: (source: unknown, ...constraints: unknown[]) => ({ source, constraints }),
  getDocsFromServer: io.getDocs, getDocFromServer: io.getDoc, startAfter: io.after,
}))
const db = {} as Firestore
const snapshot = (id: number) => ({ ref: { path: `notes/${id}` }, data: () => ({ userId: 'me' }) })
beforeEach(() => { io.getDocs.mockReset(); io.getDoc.mockReset(); io.after.mockClear(); vi.restoreAllMocks() })

it('reads all pages using the last snapshot as cursor and records reads', async () => {
  const first = Array.from({ length: 500 }, (_, i) => snapshot(i))
  io.getDocs.mockResolvedValueOnce({ size: 500, docs: first, metadata: {} })
    .mockResolvedValueOnce({ size: 1, docs: [snapshot(500)], metadata: {} })
  const reads = vi.spyOn(firestoreUsage, 'recordRead').mockImplementation(() => {})
  const check = vi.fn()
  const rows = []
  for await (const row of firestoreInventoryReader(db, check).scan('notes', 'me')) rows.push(row)
  expect(rows).toHaveLength(501)
  expect(io.after).toHaveBeenCalledWith(first[499])
  expect(reads).toHaveBeenCalledWith('accountStats.scan', 'GET_DOCS', 500)
  expect(reads).toHaveBeenCalledWith('accountStats.scan', 'GET_DOCS', 1)
  expect(check).toHaveBeenCalledTimes(4)
})

it('records the minimum read for an empty collection', async () => {
  io.getDocs.mockResolvedValue({ size: 0, docs: [], metadata: {} })
  const reads = vi.spyOn(firestoreUsage, 'recordRead').mockImplementation(() => {})
  for await (const _row of firestoreInventoryReader(db, () => {}).scan('occurrences', 'me', true)) throw new Error('Unexpected result')
  expect(reads).toHaveBeenCalledWith('accountStats.scan', 'GET_DOCS', 1)
  expect(io.getDocs.mock.calls[0]![0].source).toEqual({ group: 'occurrences' })
})

it('rejects local pending writes instead of reporting them as stored', async () => {
  io.getDocs.mockResolvedValue({ size: 1, docs: [snapshot(0)], metadata: { hasPendingWrites: true } })
  const iterator = firestoreInventoryReader(db, () => {}).scan('notes', 'me')[Symbol.asyncIterator]()
  await expect(iterator.next()).rejects.toThrow('pending')
})

it('stops before exposing a page when account identity changes during the request', async () => {
  io.getDocs.mockResolvedValue({ size: 1, docs: [snapshot(0)], metadata: {} })
  let checks = 0
  const iterator = firestoreInventoryReader(db, () => { if (++checks === 2) throw new Error('account changed') })
    .scan('notes', 'me')[Symbol.asyncIterator]()
  await expect(iterator.next()).rejects.toThrow('account changed')
})

it('times out a stalled Firestore request instead of leaving Calculate stuck', async () => {
  vi.useFakeTimers()
  try {
    const request = waitForInventoryRequest(new Promise(() => {}))
    const failure = expect(request).rejects.toThrow('30 seconds')
    await vi.advanceTimersByTimeAsync(30_000)
    await failure
  } finally { vi.useRealTimers() }
})

it('aborts an in-flight wait promptly', async () => {
  const cancellation = new AbortController()
  const request = waitForInventoryRequest(new Promise(() => {}), cancellation.signal)
  cancellation.abort()
  await expect(request).rejects.toThrow('canceled')
})

it('records a read that completes after cancellation without requesting another page', async () => {
  let resolve!: (value: unknown) => void
  io.getDocs.mockReturnValue(new Promise(done => { resolve = done }))
  const reads = vi.spyOn(firestoreUsage, 'recordRead').mockImplementation(() => {})
  const cancellation = new AbortController()
  const iterator = firestoreInventoryReader(db, () => {}, cancellation.signal).scan('notes', 'me')[Symbol.asyncIterator]()
  const next = iterator.next()
  cancellation.abort()
  await expect(next).rejects.toThrow('canceled')
  resolve({ size: 500, docs: [], metadata: {} })
  await Promise.resolve()
  expect(reads).toHaveBeenCalledWith('accountStats.scan', 'GET_DOCS', 500)
  expect(io.getDocs).toHaveBeenCalledTimes(1)
})

it('surfaces the original Firebase error and the failing collection-group query', async () => {
  const cause = Object.assign(new Error('Missing or insufficient permissions.'), { name: 'FirebaseError', code: 'permission-denied' })
  io.getDocs.mockRejectedValue(cause)
  const iterator = firestoreInventoryReader(db, () => {}).scan('occurrences', 'me', true)[Symbol.asyncIterator]()
  await expect(iterator.next()).rejects.toMatchObject({
    cause,
    message: expect.stringMatching(/Collection group: occurrences[\s\S]*userId == \"me\"[\s\S]*Firestore code: permission-denied[\s\S]*FirebaseError: Missing or insufficient permissions/),
  })
})

it('identifies a failing single document get', async () => {
  io.getDoc.mockRejectedValue(Object.assign(new Error('Denied'), { code: 'permission-denied' }))
  await expect(firestoreInventoryReader(db, () => {}).get('users/me')).rejects.toThrow('Document get: users/me')
})
