import {
  Bytes, DocumentReference, GeoPoint, Timestamp, VectorValue,
  collection, collectionGroup, doc, documentId, getDocFromServer, getDocsFromServer,
  limit, orderBy, query, startAfter, where,
  type DocumentData, type Firestore, type QueryDocumentSnapshot,
} from 'firebase/firestore'
import { firestoreUsage } from './FirestoreUsage'

const utf8 = new TextEncoder()
const stringBytes = (value: string) => utf8.encode(value).length + 1
const nameBytes = (path: string) => 16 + path.split('/').reduce((n, part) => n + stringBytes(part), 0)
const mapBytes = (data: Record<string, unknown>): number => 32 + Object.entries(data)
  .reduce((n, [key, value]) => n + stringBytes(key) + valueBytes(value), 0)

function valueBytes(value: unknown): number {
  if (value === null || typeof value === 'boolean') return 1
  if (typeof value === 'number' || value instanceof Timestamp || value instanceof Date) return 8
  if (typeof value === 'string') return stringBytes(value)
  if (value instanceof Bytes) return value.toUint8Array().length
  if (value instanceof GeoPoint) return 16
  if (value instanceof DocumentReference) return nameBytes(value.path)
  if (value instanceof VectorValue) return value.toArray().length * 8
  if (Array.isArray(value)) return value.reduce((n, v) => n + valueBytes(v), 0)
  if (value && Object.getPrototypeOf(value) === Object.prototype) return mapBytes(value as Record<string, unknown>)
  throw new Error(`Unsupported Firestore value: ${String(value)}`)
}

/** Firestore's documented document sizing, excluding indexes/backups. */
export function firestoreDocumentBytes(path: string, data: Record<string, unknown>): number {
  return nameBytes(path) + mapBytes(data)
}

export interface StoredDocument { path: string; data: Record<string, unknown> }
export interface AccountStats { documentCount: number; documentBytes: number; measuredAt: number }
export interface InventoryReader {
  get(path: string): Promise<StoredDocument | null>
  scan(path: string, owner?: string, group?: boolean): AsyncIterable<StoredDocument>
}

// Keep in sync with the Android registry and docs/firestore-account-stats.md.
export const USER_COLLECTIONS = [
  'alarms', 'recurringAlarms', 'schedules', 'scheduleExecutions',
  'openTabs', 'searchHistory', 'noteStats', 'displaySettings',
] as const

export async function measureAccount(reader: InventoryReader, uid: string, onProgress: (message: string) => void = () => {}): Promise<AccountStats> {
  if (!uid) throw new Error('Sign in to calculate account storage.')
  const seen = new Set<string>()
  let documentBytes = 0
  const add = (record: StoredDocument) => {
    if (seen.has(record.path)) return
    documentBytes += firestoreDocumentBytes(record.path, record.data)
    seen.add(record.path)
  }
  const userPath = `users/${uid}`
  onProgress('Reading account data…')
  const user = await reader.get(userPath)
  if (user) add(user)
  const devices = new Set(['default']) // Contexts exist even when their device parent document does not.
  for (const name of USER_COLLECTIONS) {
    for await (const record of reader.scan(`${userPath}/${name}`)) {
      add(record)
      if (name === 'displaySettings') devices.add(record.path.split('/').at(-1)!)
    }
  }
  for (const device of devices) {
    for await (const record of reader.scan(`${userPath}/displaySettings/${device}/contexts`)) add(record)
  }
  // Validate group permissions/indexes before the expensive per-branch sweep.
  for (const group of ['occurrences', 'directiveResults']) {
    onProgress(`Reading ${group}…`)
    for await (const record of reader.scan(group, uid, true)) add(record)
  }
  const notes: string[] = []
  onProgress('Reading notes…')
  for await (const note of reader.scan('notes', uid)) {
    add(note)
    notes.push(note.path)
    if (notes.length % 500 === 0) onProgress(`Reading notes: ${notes.length.toLocaleString()} branches…`)
  }
  // A bounded worker pool preserves unstamped caches without serial network latency.
  let next = 0, completed = 0, failed = false
  const report = () => onProgress(`Checking directive caches: ${completed.toLocaleString()} / ${notes.length.toLocaleString()} branches`)
  report()
  const results = await Promise.allSettled(Array.from({ length: Math.min(16, notes.length) }, async () => {
    try {
      while (!failed && next < notes.length) {
        const path = notes[next++]!
        for await (const result of reader.scan(`${path}/directiveResults`)) {
          if (result.data.userId == null || result.data.userId === uid) add(result)
        }
        completed++
        report()
      }
    } catch (error) {
      failed = true
      throw error
    }
  }))
  for (const result of results) if (result.status === 'rejected') throw result.reason
  return { documentCount: seen.size, documentBytes, measuredAt: Date.now() }
}

export function firestoreInventoryReader(db: Firestore, checkAccount: () => void, signal?: AbortSignal): InventoryReader {
  return {
    async get(path) {
      signal?.throwIfAborted()
      checkAccount()
      const snapshot = await inventoryOperation(`Document get: ${path}`, () => waitForInventoryRequest(getDocFromServer(doc(db, path)).then(result => {
        firestoreUsage.recordRead('accountStats.document', 'DOC_GET')
        return result
      }), signal))
      checkAccount()
      if (snapshot.metadata.hasPendingWrites) throw new Error('Save synchronization is still pending. Try again after it finishes.')
      return snapshot.exists() ? { path, data: snapshot.data() } : null
    },
    async *scan(path, owner, group = false) {
      let cursor: QueryDocumentSnapshot<DocumentData> | undefined
      const source = group ? collectionGroup(db, path) : collection(db, path)
      while (true) {
        signal?.throwIfAborted()
        checkAccount()
        const details = [
          `${group ? 'Collection group' : 'Collection'}: ${path}`,
          `Filter: ${owner ? `userId == ${JSON.stringify(owner)}` : '(none)'}`,
          'Order: document ID ascending; limit: 500',
          `Start after: ${cursor?.ref.path ?? '(first page)'}`,
        ].join('\n')
        const page = await inventoryOperation(details, () => waitForInventoryRequest(getDocsFromServer(query(source,
          ...(owner ? [where('userId', '==', owner)] : []),
          orderBy(documentId()), ...(cursor ? [startAfter(cursor)] : []), limit(500))).then(result => {
          firestoreUsage.recordRead('accountStats.scan', 'GET_DOCS', Math.max(1, result.size))
          return result
        }), signal))
        checkAccount()
        if (page.metadata.hasPendingWrites) throw new Error('Save synchronization is still pending. Try again after it finishes.')
        for (const snapshot of page.docs) yield { path: snapshot.ref.path, data: snapshot.data() }
        if (page.size < 500) return
        cursor = page.docs.at(-1)
      }
    },
  }
}

export function formatDocumentBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes.toLocaleString()} B`
  const units = ['KiB', 'MiB', 'GiB', 'TiB']
  let value = bytes / 1024, unit = 0
  while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++ }
  return `${value.toLocaleString(undefined, { maximumFractionDigits: 2 })} ${units[unit]} (${bytes.toLocaleString()} bytes)`
}

/** Stop waiting on a stalled SDK request; cancellation prevents subsequent pages. */
export function waitForInventoryRequest<T>(request: Promise<T>, signal?: AbortSignal): Promise<T> {
  return new Promise((resolve, reject) => {
    const abort = () => finish(() => reject(new Error('Account storage calculation canceled.')))
    const timer = setTimeout(() => finish(() => reject(new Error('Firestore did not respond within 30 seconds. Check your connection and try again.'))), 30_000)
    const finish = (complete: () => void) => {
      clearTimeout(timer)
      signal?.removeEventListener('abort', abort)
      complete()
    }
    request.then(value => finish(() => resolve(value)), error => finish(() => reject(error)))
    if (signal?.aborted) abort()
    else signal?.addEventListener('abort', abort, { once: true })
  })
}

async function inventoryOperation<T>(details: string, request: () => Promise<T>): Promise<T> {
  try {
    return await request()
  } catch (cause) {
    const code = cause && typeof cause === 'object' && 'code' in cause ? String(cause.code) : '(none)'
    const original = cause instanceof Error ? `${cause.name}: ${cause.message}` : String(cause)
    throw new Error(`${details}\nFirestore code: ${code}\n${original}`, { cause })
  }
}
