import { beforeEach, describe, expect, it, vi } from 'vitest'
import { DisplaySettingsStore, DEFAULT_DEVICE, DISPLAY_DEFAULT, resolveBand, currentDeviceId, type DisplaySettings } from '@/data/DisplaySettingsStore'
import { firestoreUsage } from '@/data/FirestoreUsage'
import type { Auth } from 'firebase/auth'
import type { Firestore } from 'firebase/firestore'
const authIO = vi.hoisted(() => ({ onAuthStateChanged: vi.fn((_auth: unknown, _callback: unknown) => vi.fn()) }))
vi.mock('firebase/auth', () => authIO)
const io = vi.hoisted(() => ({ doc: vi.fn((_db, ...path: string[]) => path.join('/')), onSnapshot: vi.fn(), setDoc: vi.fn(), runTransaction: vi.fn(), deleteField: vi.fn(() => 'DELETE') }))
vi.mock('firebase/firestore', () => io)
const auth = { currentUser: { uid: 'user' } } as Auth
const db = {} as Firestore
const snapshot = (data: DisplaySettings, local = false, cached = false) => ({ data: () => data, metadata: { hasPendingWrites: local, fromCache: cached } })
beforeEach(() => { vi.clearAllMocks(); io.onSnapshot.mockReturnValue(vi.fn()); io.setDoc.mockResolvedValue(undefined) })

describe('collapse cascade', () => {
  it('resolves nearest ancestor independently per band, then context default and expanded', () => {
    const data: DisplaySettings = { parent: { hidden: 'expanded' }, root: { hidden: 'collapsed', future: 'collapsed' }, [DISPLAY_DEFAULT]: { completed: 'collapsed' } }
    expect(resolveBand(data, {}, ['parent', 'root'], 'hidden')).toBe('expanded')
    expect(resolveBand(data, {}, ['parent', 'root'], 'future')).toBe('collapsed')
    expect(resolveBand(data, {}, ['parent', 'root'], 'completed')).toBe('collapsed')
    expect(resolveBand({}, {}, ['parent'], 'hidden')).toBe('collapsed')
    expect(resolveBand({}, {}, [], 'future')).toBe('expanded')
    expect(resolveBand({}, {}, [], 'completed')).toBe('expanded')
    expect(resolveBand({ [DISPLAY_DEFAULT]: { hidden: 'expanded' } }, {}, ['parent'], 'hidden')).toBe('expanded')
  })
  it('uses the baseline at each ancestor before a more distant device override', () => {
    expect(currentDeviceId()).toBe(DEFAULT_DEVICE)
    expect(resolveBand({ root: { hidden: 'expanded' } }, { child: { hidden: 'collapsed' } }, ['child', 'root'], 'hidden')).toBe('collapsed')
    expect(resolveBand({ child: { future: 'expanded' } }, { child: { future: 'collapsed', hidden: 'collapsed' } }, ['child'], 'future')).toBe('expanded')
  })
})

it('loads synthetic device and baseline once per context, isolates contexts and retains dormant entries', async () => {
  const store = new DisplaySettingsStore(() => 'phone')
  store.attach(db, auth)
  const stop = store.subscribe('N', () => {})
  const stopPeer = store.subscribe('N', () => {})
  const stopDirect = store.subscribe('A', () => {})
  expect(io.onSnapshot).toHaveBeenCalledTimes(4)
  expect(io.onSnapshot.mock.calls[0]![0]).toBe('users/user/displaySettings/phone/contexts/N')
  io.onSnapshot.mock.calls[1]![2](snapshot({ [DISPLAY_DEFAULT]: { hidden: 'collapsed' }, embedded: { completed: 'collapsed' } }))
  expect(store.resolve('N', ['B', 'A', 'view', 'N'], 'hidden')).toBe('collapsed')
  expect(store.resolve('A', ['embedded', 'A'], 'completed')).toBe('expanded')
  expect(store.resolve('N', ['unrelated'], 'completed')).toBe('expanded')
  expect(store.resolve('N', ['embedded', 'A', 'view', 'N'], 'completed')).toBe('collapsed')
  stop(); stopPeer(); stopDirect()
  expect(io.setDoc).not.toHaveBeenCalled()
})

it('optimistically merges leaves, accounts local echoes, and rolls back failed writes without losing peers', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth); store.subscribe('N', () => {})
  const read = vi.spyOn(firestoreUsage, 'recordRead')
  io.onSnapshot.mock.calls[0]![2](snapshot({}))
  expect(read).toHaveBeenCalledWith('displaySettings.listen', 'LISTENER_INITIAL_FRESH', 1)
  let fail!: (e: Error) => void
  io.setDoc.mockImplementationOnce(() => new Promise((_resolve, reject) => { fail = reject }))
  const first = store.set('N', 'p', 'hidden', 'expanded')
  expect(store.resolve('N', ['p'], 'hidden')).toBe('expanded')
  await store.set('N', 'p', 'future', 'collapsed')
  io.onSnapshot.mock.calls[0]![2](snapshot({}, true))
  expect(read).toHaveBeenCalledWith('displaySettings.listen', 'LISTENER_LOCAL_ECHO', 1)
  fail(new Error('offline'))
  await expect(first).rejects.toThrow('offline')
  expect(store.resolve('N', ['p'], 'hidden')).toBe('collapsed')
  expect(store.resolve('N', ['p'], 'future')).toBe('collapsed')
  expect(io.setDoc.mock.calls[1]!.slice(1)).toEqual([{ p: { future: 'collapsed' } }, { merge: true }])
  read.mockRestore()
})

it('seeds legacy false only when missing, retaining explicit settings and the legacy fallback until seeded', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth)
  expect(store.resolve('N', [], 'completed', false)).toBe('collapsed')
  const transaction = { get: vi.fn().mockResolvedValue(snapshot({})), set: vi.fn() }
  io.runTransaction.mockImplementation(async (_db, body) => body(transaction))
  await store.seed('N', false)
  expect(transaction.set).toHaveBeenCalledWith('users/user/displaySettings/default/contexts/N', { _defaults: { completed: 'collapsed' } }, { merge: true })
  transaction.set.mockClear()
  transaction.get.mockResolvedValue(snapshot({ _defaults: { completed: 'expanded' } }))
  await store.seed('N', false)
  expect(transaction.set).not.toHaveBeenCalled()
})

it('rejects stale listener and write completions after an account switch', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth); store.subscribe('N', () => {})
  const oldListener = io.onSnapshot.mock.calls[0]![2]
  let complete!: () => void
  io.setDoc.mockImplementationOnce(() => new Promise<void>(resolve => { complete = resolve }))
  const write = store.set('N', 'parent', 'hidden', 'expanded')
  store.attach(db, { currentUser: { uid: 'other-user' } } as Auth)
  complete(); await write
  oldListener(snapshot({ parent: { hidden: 'expanded' } }))
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('collapsed')
})

it('enables caret writes when auth finishes restoring after bootstrap', async () => {
  const store = new DisplaySettingsStore()
  const restoringAuth = { currentUser: null } as Auth
  store.attach(db, restoringAuth)
  store.subscribe('N', () => {})
  expect(io.onSnapshot).not.toHaveBeenCalled()
  Object.assign(restoringAuth, { currentUser: { uid: 'restored-user' } })
  const callback = authIO.onAuthStateChanged.mock.calls.at(-1)?.[1] as unknown as ((user: { uid: string }) => void) | undefined
  callback?.({ uid: 'restored-user' })
  await store.set('N', 'parent', 'hidden', 'collapsed')
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('collapsed')
  expect(io.setDoc).toHaveBeenCalledWith('users/restored-user/displaySettings/default/contexts/N', { parent: { hidden: 'collapsed' } }, { merge: true })
  expect(io.onSnapshot).toHaveBeenCalledTimes(1)
})

it('keeps settings across a lifecycle detach (tab idle) and drops them on clearAccount (sign-out)', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth)
  store.subscribe('N', () => {})
  await store.set('N', 'parent', 'hidden', 'expanded')
  store.detach()
  // The editor keeps rendering while asleep: collapse state must not revert to defaults.
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('expanded')
  store.attach(db, auth)
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('expanded')
  store.clearAccount()
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('collapsed')
})

it('observes sign-out and ignores auth callbacks after lifecycle detach', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth)
  store.subscribe('N', () => {})
  const callback = authIO.onAuthStateChanged.mock.calls.at(-1)![1] as (user: { uid: string } | null) => void
  await store.set('N', 'parent', 'hidden', 'collapsed')
  callback(null)
  expect(store.resolve('N', ['parent'], 'hidden')).toBe('collapsed')
  await expect(store.set('N', 'parent', 'hidden', 'collapsed')).rejects.toThrow('signed out')
  callback({ uid: 'another-user' })
  await store.set('N', 'parent', 'hidden', 'expanded')
  expect(io.setDoc.mock.calls.at(-1)![0]).toBe('users/another-user/displaySettings/default/contexts/N')
  store.detach()
  callback({ uid: 'old-user' })
  await expect(store.set('N', 'parent', 'hidden', 'collapsed')).rejects.toThrow('signed out')
})

it('produces migration and context-default payloads accepted by the real Firestore SDK', async () => {
  const sdk = await vi.importActual<typeof import('firebase/firestore')>('firebase/firestore')
  const { initializeApp, deleteApp } = await import('firebase/app')
  const app = initializeApp({ projectId: 'display-settings-validation' }, 'display-settings-validation')
  try {
    const realDb = sdk.getFirestore(app)
    const ref = sdk.doc(realDb, 'users/user/displaySettings/default/contexts/N')
    const store = new DisplaySettingsStore()
    store.attach(db, auth)
    const transaction = { get: vi.fn().mockResolvedValue(snapshot({})), set: vi.fn() }
    io.runTransaction.mockImplementation(async (_db, body) => body(transaction))
    await store.seed('N', false)
    const migrationPayload = transaction.set.mock.calls[0]![1]
    expect(() => sdk.writeBatch(realDb).set(ref, migrationPayload, { merge: true })).not.toThrow()
    await store.set('N', DISPLAY_DEFAULT, 'future', 'collapsed')
    const togglePayload = io.setDoc.mock.calls.at(-1)![1]
    expect(() => sdk.writeBatch(realDb).set(ref, togglePayload, { merge: true })).not.toThrow()
    // Validation is local; deliberately do not commit either batch.
  } finally { await deleteApp(app) }
})

it('records every display-settings write and seed read in the usage report', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth)
  const write = vi.spyOn(firestoreUsage, 'recordWrite')
  const read = vi.spyOn(firestoreUsage, 'recordRead')
  io.setDoc.mockResolvedValueOnce(undefined)
  await store.set('U', 'p', 'future', 'collapsed')
  expect(write).toHaveBeenCalledWith('displaySettings.set', 'SET', 1)
  const transaction = { get: vi.fn().mockResolvedValue(snapshot({})), set: vi.fn() }
  io.runTransaction.mockImplementation(async (_db, body) => body(transaction))
  await store.seed('U', false)
  expect(read).toHaveBeenCalledWith('displaySettings.seed', 'DOC_GET', 1)
  expect(write).toHaveBeenCalledWith('displaySettings.seed', 'TRANSACTION', 1)
  write.mockRestore(); read.mockRestore()
})

it('resetBand clears every parent setting for the band, then sets the context default', async () => {
  const store = new DisplaySettingsStore()
  store.attach(db, auth); store.subscribe('N', () => {})
  io.onSnapshot.mock.calls[0]![2](snapshot({
    N: { completed: 'collapsed', hidden: 'expanded' }, p: { completed: 'collapsed' }, [DISPLAY_DEFAULT]: { completed: 'expanded' },
  }))
  expect(store.resolve('N', ['N'], 'completed')).toBe('collapsed')

  await store.resetBand('N', 'completed', 'expanded')

  expect(store.resolve('N', ['N'], 'completed')).toBe('expanded')
  expect(store.resolve('N', ['p', 'N'], 'completed')).toBe('expanded')
  expect(store.resolve('N', ['N'], 'hidden')).toBe('expanded') // other bands untouched
  expect(io.setDoc).toHaveBeenNthCalledWith(1, 'users/user/displaySettings/default/contexts/N',
    { N: { completed: 'DELETE' }, p: { completed: 'DELETE' } }, { merge: true })
  expect(io.setDoc).toHaveBeenNthCalledWith(2, 'users/user/displaySettings/default/contexts/N',
    { [DISPLAY_DEFAULT]: { completed: 'expanded' } }, { merge: true })
})
