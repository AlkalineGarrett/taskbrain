import {
  addDoc as sdkAddDoc,
  deleteDoc as sdkDeleteDoc,
  getCountFromServer as sdkGetCountFromServer,
  getDoc as sdkGetDoc,
  getDocFromServer as sdkGetDocFromServer,
  getDocs as sdkGetDocs,
  getDocsFromCache as sdkGetDocsFromCache,
  getDocsFromServer as sdkGetDocsFromServer,
  onSnapshot as sdkOnSnapshot,
  runTransaction as sdkRunTransaction,
  setDoc as sdkSetDoc,
  updateDoc as sdkUpdateDoc,
  type CollectionReference,
  type DocumentData,
  type DocumentReference,
  type DocumentSnapshot,
  type Firestore,
  type FirestoreError,
  type Query,
  type QuerySnapshot,
  type SetOptions,
  type Transaction,
  type UpdateData,
  type WriteBatch,
  type WithFieldValue,
  type PartialWithFieldValue,
} from 'firebase/firestore'
import { firestoreUsage, type ReadType } from './FirestoreUsage'

/**
 * The ONLY module that performs Firestore I/O. Each function records the operation in the usage
 * report (docs/firestore-efficiency.md) as part of doing it (writes once they succeed), so a read or write can't be added
 * without being counted. `label` is the report's operation name. A guard test
 * (`firestoreIoGuard.test.ts`) fails if any other module imports an SDK I/O function or commits
 * a batch itself. Mirrors Android `FirestoreIo`.
 */

type Source = 'default' | 'server' | 'cache'

/** A query. Bills at least one read even when empty (Firestore's minimum); cache reads are free. */
export async function getDocsRecorded<T = DocumentData>(
  label: string, q: Query<T>, opts: { source?: Source; type?: ReadType } = {},
): Promise<QuerySnapshot<T>> {
  const source = opts.source ?? 'default'
  const snap = await (source === 'server' ? sdkGetDocsFromServer(q) : source === 'cache' ? sdkGetDocsFromCache(q) : sdkGetDocs(q))
  const type = opts.type ?? (source === 'cache' ? 'HYDRATE_CACHED' : 'GET_DOCS')
  firestoreUsage.recordRead(label, type, source === 'cache' ? snap.size : Math.max(1, snap.size))
  return snap
}

export async function getDocRecorded<T = DocumentData>(
  label: string, ref: DocumentReference<T>, opts: { source?: 'default' | 'server' } = {},
): Promise<DocumentSnapshot<T>> {
  const snap = await (opts.source === 'server' ? sdkGetDocFromServer(ref) : sdkGetDoc(ref))
  firestoreUsage.recordRead(label, 'DOC_GET', 1)
  return snap
}

/** count() aggregation: about one billed read. */
export async function getCountRecorded(label: string, q: Query) {
  const snap = await sdkGetCountFromServer(q)
  firestoreUsage.recordRead(label, 'COUNT_AGGREGATION', 1)
  return snap
}

export async function setDocRecorded<T = DocumentData>(
  label: string, ref: DocumentReference<T>, data: WithFieldValue<T> | PartialWithFieldValue<T>, options?: SetOptions,
): Promise<void> {
  await (options ? sdkSetDoc(ref, data as PartialWithFieldValue<T>, options) : sdkSetDoc(ref, data as WithFieldValue<T>))
  firestoreUsage.recordWrite(label, 'SET', 1)
}

export async function updateDocRecorded(label: string, ref: DocumentReference, data: UpdateData<DocumentData>): Promise<void> {
  await sdkUpdateDoc(ref, data)
  firestoreUsage.recordWrite(label, 'UPDATE', 1)
}

export async function deleteDocRecorded(label: string, ref: DocumentReference): Promise<void> {
  await sdkDeleteDoc(ref)
  firestoreUsage.recordWrite(label, 'DELETE', 1)
}

export async function addDocRecorded<T = DocumentData>(
  label: string, col: CollectionReference<T>, data: WithFieldValue<T>,
): Promise<DocumentReference<T>> {
  const ref = await sdkAddDoc(col, data)
  firestoreUsage.recordWrite(label, 'SET', 1)
  return ref
}

/** Commit a batch of [opCount] operations. */
export async function commitBatchRecorded(label: string, batch: WriteBatch, opCount: number): Promise<void> {
  await batch.commit()
  firestoreUsage.recordWrite(label, 'BATCH_COMMIT', opCount)
}

/**
 * A transaction: each `get` inside it is recorded as a read, and a commit that wrote anything as
 * one transaction write (a read-only transaction writes nothing).
 */
export async function runTransactionRecorded<R>(label: string, db: Firestore, fn: (tx: Transaction) => Promise<R>): Promise<R> {
  let wrote = false
  const result = await sdkRunTransaction(db, (tx) => {
    wrote = false // the SDK may retry fn
    type Delegate = (...args: unknown[]) => unknown
    const write = (method: 'set' | 'update' | 'delete') => (...args: unknown[]) => {
      wrote = true
      ;(tx[method] as unknown as Delegate).apply(tx, args)
      return recorded
    }
    const recorded = {
      get: async (ref: DocumentReference) => {
        const snap = await tx.get(ref)
        firestoreUsage.recordRead(label, 'DOC_GET', 1)
        return snap
      },
      set: write('set'),
      update: write('update'),
      delete: write('delete'),
    } as unknown as Transaction
    return fn(recorded)
  })
  if (wrote) firestoreUsage.recordWrite(label, 'TRANSACTION', 1)
  return result
}

/**
 * How a listener snapshot is billed: the first one is the initial load; a snapshot carrying our
 * own pending writes is a local echo; otherwise cached vs fresh by its metadata. Initial loads
 * count every doc; later snapshots count the changed docs.
 */
function classify(snapshot: QuerySnapshot | DocumentSnapshot, initial: boolean): { type: ReadType; docs: number } {
  const { hasPendingWrites, fromCache } = snapshot.metadata
  const type: ReadType = hasPendingWrites && !initial ? 'LISTENER_LOCAL_ECHO'
    : fromCache ? (initial ? 'LISTENER_INITIAL_CACHED' : 'LISTENER_UPDATE_CACHED')
    : (initial ? 'LISTENER_INITIAL_FRESH' : 'LISTENER_UPDATE_FRESH')
  const docs = 'docs' in snapshot ? (initial ? snapshot.docs.length : snapshot.docChanges().length) : 1
  return { type, docs }
}

export function onSnapshotRecorded<T = DocumentData>(
  label: string, target: Query<T>, options: { includeMetadataChanges?: boolean },
  onNext: (snapshot: QuerySnapshot<T>) => void, onError?: (error: FirestoreError) => void,
): () => void
export function onSnapshotRecorded<T = DocumentData>(
  label: string, target: DocumentReference<T>, options: { includeMetadataChanges?: boolean },
  onNext: (snapshot: DocumentSnapshot<T>) => void, onError?: (error: FirestoreError) => void,
): () => void
export function onSnapshotRecorded(
  label: string, target: Query | DocumentReference, options: { includeMetadataChanges?: boolean },
  onNext: (snapshot: never) => void, onError?: (error: FirestoreError) => void,
): () => void {
  let initial = true
  const next = (snapshot: QuerySnapshot | DocumentSnapshot) => {
    const { type, docs } = classify(snapshot, initial)
    initial = false
    firestoreUsage.recordRead(label, type, docs)
    ;(onNext as (s: QuerySnapshot | DocumentSnapshot) => void)(snapshot)
  }
  const onNextAny = next as (s: QuerySnapshot) => void
  const unsubscribe = options.includeMetadataChanges
    ? sdkOnSnapshot(target as Query, options, onNextAny, onError)
    : sdkOnSnapshot(target as Query, onNextAny, onError)
  const token = {}
  live.set(token, label)
  return () => { live.delete(token); unsubscribe() }
}

/**
 * Every listener attached through firestoreIo, until it is unsubscribed. Lets sign-out (and
 * tests) check that nothing is still listening under the previous account's credentials.
 * Mirrors Android `LiveListeners`.
 */
const live = new Map<object, string>()
export function liveListenerLabels(): string[] {
  return [...live.values()].sort()
}
if (typeof window !== 'undefined') {
  ;(window as unknown as { liveListenerLabels: typeof liveListenerLabels }).liveListenerLabels = liveListenerLabels
}
