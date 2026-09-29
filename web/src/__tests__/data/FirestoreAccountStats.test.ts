import { describe, expect, it } from 'vitest'
import { Bytes, GeoPoint, Timestamp, vector } from 'firebase/firestore'
import { firestoreDocumentBytes, formatDocumentBytes, measureAccount, type InventoryReader, type StoredDocument } from '@/data/FirestoreAccountStats'

describe('Firestore document size', () => {
  it('matches the published Firestore example (147 bytes)', () => {
    expect(firestoreDocumentBytes('users/jeff/tasks/my_task_id', {
      type: 'Personal', done: false, priority: 1, description: 'Learn Cloud Firestore',
    })).toBe(147)
  })
  it('counts UTF-8, nested map overhead and arrays without inventing array indexes', () => {
    // name=26, document overhead=32, é field=3, map=32+2+5, list=5+1+1+8.
    expect(firestoreDocumentBytes('notes/猫', { é: { x: '😀' }, list: [null, true, 2] })).toBe(115)
  })
  it('supports Firestore typed values without JSON serialization', () => {
    // name=20, document overhead=32; each one-letter field name adds 2.
    expect(firestoreDocumentBytes('a/b', {
      t: Timestamp.fromMillis(0), g: new GeoPoint(1, 2), b: Bytes.fromUint8Array(new Uint8Array(3)),
      v: vector([1, 2]),
    })).toBe(103)
  })
  it('fails instead of silently undercounting unsupported values', () => {
    expect(() => firestoreDocumentBytes('a/b', { x: undefined })).toThrow('Unsupported')
  })
  it('formats binary units while retaining the exact byte count', () => {
    expect(formatDocumentBytes(0)).toBe('0 B')
    expect(formatDocumentBytes(1024)).toBe('1 KiB (1,024 bytes)')
  })
})

function fixture() {
  const records: StoredDocument[] = [
    { path: 'users/me/noteStats/n', data: {} },
    { path: 'users/me/displaySettings/default/contexts/n', data: {} },
    { path: 'users/me/displaySettings/tablet', data: {} },
    { path: 'users/me/displaySettings/tablet/contexts/n', data: {} },
    { path: 'notes/n', data: { userId: 'me', state: 'deleted' } },
    { path: 'notes/n/directiveResults/a', data: { userId: 'me' } },
    { path: 'notes/n/directiveResults/unstamped', data: {} },
    { path: 'notes/n/directiveResults/foreign', data: { userId: 'other' } },
    { path: 'notes/gone/directiveResults/a', data: { userId: 'me' } },
    { path: 'lineHistory/gone/occurrences/1', data: { userId: 'me' } },
    { path: 'notes/other', data: { userId: 'other' } },
    { path: 'users/other/noteStats/n', data: {} },
    { path: 'lineHistory/other/occurrences/1', data: { userId: 'other' } },
  ]
  const scans: string[] = []
  const reader: InventoryReader = {
    async get() { return null },
    async *scan(path, owner, group) {
      scans.push(path)
      for (const record of records) {
        const parent = record.path.split('/').slice(0, -1).join('/')
        if ((group ? parent.split('/').at(-1) === path : parent === path) &&
          (owner === undefined || record.data.userId === owner)) yield record
      }
    },
  }
  return { reader, scans }
}

it('includes nested, soft-deleted and orphaned owned records exactly once; excludes other accounts and absent parents', async () => {
  const { reader, scans } = fixture()
  const result = await measureAccount(reader, 'me')
  expect(result.documentCount).toBe(9)
  expect(result.documentBytes).toBeGreaterThan(0)
  expect(scans).toContain('users/me/displaySettings/default/contexts')
  expect(scans).toContain('users/me/displaySettings/tablet/contexts')
  expect(scans.filter(x => x === 'users/me/displaySettings/default/contexts')).toHaveLength(1)
})

it('includes the account document when it exists', async () => {
  const { reader } = fixture()
  reader.get = async path => ({ path, data: {} })
  expect((await measureAccount(reader, 'me')).documentCount).toBe(10)
})

it('never returns a partial total when a collection fails', async () => {
  const { reader } = fixture()
  const scan = reader.scan
  reader.scan = async function* (path, owner, group) {
    if (group) throw new Error('permission-denied')
    yield* scan(path, owner, group)
  }
  await expect(measureAccount(reader, 'me')).rejects.toThrow('permission-denied')
})

it('rejects a missing account before reading', async () => {
  const { reader, scans } = fixture()
  await expect(measureAccount(reader, '')).rejects.toThrow('Sign in')
  expect(scans).toEqual([])
})

it('overlaps branch-cache requests with bounded concurrency instead of one round trip per line', async () => {
  let active = 0, peak = 0
  const reader: InventoryReader = {
    async get() { return null },
    async *scan(path) {
      if (path === 'notes') {
        for (let i = 0; i < 40; i++) yield { path: `notes/${i}`, data: { userId: 'me' } }
      } else if (path.endsWith('/directiveResults')) {
        peak = Math.max(peak, ++active)
        await new Promise(resolve => setTimeout(resolve, 1))
        active--
      }
    },
  }
  expect((await measureAccount(reader, 'me')).documentCount).toBe(40)
  expect(peak).toBeGreaterThan(1)
  expect(peak).toBeLessThanOrEqual(16)
})

it('checks required group access before starting the expensive per-branch scan', async () => {
  const { reader, scans } = fixture()
  const scan = reader.scan
  reader.scan = async function* (path, owner, group) {
    if (group) throw new Error('missing index')
    yield* scan(path, owner, group)
  }
  await expect(measureAccount(reader, 'me')).rejects.toThrow('missing index')
  expect(scans.some(path => path.startsWith('notes/') && path.endsWith('/directiveResults'))).toBe(false)
})
