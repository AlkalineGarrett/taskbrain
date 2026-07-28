import { describe, it, expect, beforeEach, vi } from 'vitest'
import type { Firestore, Query } from 'firebase/firestore'

/**
 * Pins the fresh-load timing contract: when the persistent cache holds data,
 * ensureLoaded() must resolve off the cache hydrate — NOT wait for the network
 * pull. This is what lets view-directive execution (which awaits the full note
 * list via ensureLoaded) run at hydrate time instead of lagging the core
 * content by a round-trip. When the cache is empty, ensureLoaded() waits for
 * the network pull as before.
 */

const { getDocsFromCacheSpy, getDocsSpy, getCountFromServerSpy } = vi.hoisted(() => ({
  getDocsFromCacheSpy: vi.fn(),
  getDocsSpy: vi.fn(),
  getCountFromServerSpy: vi.fn(),
}))

vi.mock('firebase/firestore', () => ({
  getDocsFromCache: getDocsFromCacheSpy,
  getDocs: getDocsSpy,
  getCountFromServer: getCountFromServerSpy,
  orderBy: vi.fn(() => ({})),
  query: vi.fn(() => ({}) as Query),
  where: vi.fn(() => ({})),
  Timestamp: class {
    constructor(public seconds: number, public nanoseconds: number) {}
  },
}))

// SignalListener touches real Firestore; stub it out.
vi.mock('@/data/SignalListener', () => ({
  SignalListener: {
    attach: vi.fn(),
    subscribe: vi.fn(() => () => {}),
    clear: vi.fn(),
  },
}))

vi.mock('@/data/FirestoreUsage', () => ({
  firestoreUsage: { recordRead: vi.fn(), recordWrite: vi.fn() },
}))

// Watermark unset so the attach pull is a full pull; keeps the test focused on
// the hydrate-vs-pull ordering rather than delta-query construction.
vi.mock('@/data/LastSyncStorage', () => ({
  LastSyncStorage: {
    read: vi.fn(() => ({ seconds: 0, nanoseconds: 0 })),
    write: vi.fn(),
    clear: vi.fn(),
  },
}))

import { DeltaPullEngine, type DeltaPullSink } from '@/data/DeltaPullEngine'

interface Rec {
  id: string
}

function snap(ids: string[]) {
  return {
    empty: ids.length === 0,
    size: ids.length,
    docs: ids.map((id) => ({ id, data: () => ({ id }) })),
  }
}

/** A never-resolving promise so we can prove ensureLoaded resolved WITHOUT it. */
function pending<T>(): Promise<T> {
  return new Promise<T>(() => {})
}

function makeEngine(sinkOverrides: Partial<DeltaPullSink<Rec>> = {}) {
  const items: Rec[] = []
  const sink: DeltaPullSink<Rec> = {
    applyFullPull: (recs) => { items.length = 0; items.push(...recs) },
    applyDelta: (recs) => { items.push(...recs) },
    localCount: () => items.length,
    raiseSyncWarning: vi.fn(),
    clearSyncWarning: vi.fn(),
    ...sinkOverrides,
  }
  const engine = new DeltaPullEngine<Rec>(
    'NOTES',
    'Test',
    () => ({}) as Query,
    (d) => ({ id: (d as { id: string }).id }),
    () => null,
    sink,
  )
  return { engine, sink, items }
}

describe('DeltaPullEngine load timing', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    getCountFromServerSpy.mockResolvedValue({ data: () => ({ count: 0 }) })
  })

  it('resolves ensureLoaded from the cache hydrate without waiting for the network pull', async () => {
    getDocsFromCacheSpy.mockResolvedValue(snap(['a', 'b']))
    // Network pull never resolves — if ensureLoaded waited on it, this test
    // would hang. It must resolve off the hydrate instead.
    getDocsSpy.mockReturnValue(pending())

    const { engine } = makeEngine()
    engine.start({} as Firestore, 'uid')

    await engine.ensureLoaded()
    expect(engine.isLoaded()).toBe(true)
    expect(getDocsFromCacheSpy).toHaveBeenCalledTimes(1)
  })

  it('does not mark loaded off an empty cache — waits for the network pull', async () => {
    getDocsFromCacheSpy.mockResolvedValue(snap([])) // empty cache
    getDocsSpy.mockResolvedValue(snap(['a', 'b', 'c'])) // pull returns data

    const { engine } = makeEngine()
    engine.start({} as Firestore, 'uid')

    await engine.ensureLoaded()
    expect(engine.isLoaded()).toBe(true)
    expect(getDocsSpy).toHaveBeenCalled() // the pull is what completed the load
  })

  it('hydrateOnlyFromCache populates and resolves ensureLoaded with no network pull', async () => {
    getDocsFromCacheSpy.mockResolvedValue(snap(['a', 'b']))
    getDocsSpy.mockReturnValue(pending()) // pull would hang if it ran

    const { engine, items } = makeEngine()
    await engine.hydrateOnlyFromCache({} as Firestore, 'uid')

    expect(engine.isLoaded()).toBe(true)
    expect(items.length).toBe(2)
    expect(getDocsSpy).not.toHaveBeenCalled() // no token needed, no network
  })

  it('start after hydrateOnlyFromCache does the network pull without re-reading the cache', async () => {
    getDocsFromCacheSpy.mockResolvedValue(snap(['a', 'b']))
    getDocsSpy.mockResolvedValue(snap([])) // delta pull, nothing new

    const { engine } = makeEngine()
    await engine.hydrateOnlyFromCache({} as Firestore, 'uid')
    expect(getDocsFromCacheSpy).toHaveBeenCalledTimes(1)

    engine.start({} as Firestore, 'uid')
    // ensureLoaded already resolved from the early hydrate, so flush the async
    // start chain (hydrate-skip → pull) before asserting the pull fired.
    await new Promise((r) => setTimeout(r, 0))

    // Cache not re-read (localCount guard); the network pull still runs.
    expect(getDocsFromCacheSpy).toHaveBeenCalledTimes(1)
    expect(getDocsSpy).toHaveBeenCalled()
  })
})
