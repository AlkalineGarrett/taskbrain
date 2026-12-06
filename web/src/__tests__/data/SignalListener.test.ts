import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { DocumentSnapshot, Firestore } from 'firebase/firestore'

const mocks = vi.hoisted(() => ({ doc: vi.fn(), onSnapshot: vi.fn(), detach: vi.fn(), recordRead: vi.fn() }))
vi.mock('firebase/firestore', () => ({ doc: mocks.doc, onSnapshot: mocks.onSnapshot }))
vi.mock('@/data/FirestoreUsage', () => ({ firestoreUsage: { recordRead: mocks.recordRead } }))
import { SignalListener } from '@/data/SignalListener'

let deliver: (snapshot: DocumentSnapshot) => void
let fail: (error: Error) => void
const db = {} as Firestore
const stamp = (seconds: number, nanoseconds = 0) => ({ seconds, nanoseconds })
function emit(data: Record<string, unknown> | undefined, pending = false, cached = false) {
  deliver({ data: () => data, metadata: { hasPendingWrites: pending, fromCache: cached } } as DocumentSnapshot)
}
beforeEach(() => {
  SignalListener.clear()
  vi.resetAllMocks()
  mocks.onSnapshot.mockImplementation((_ref, next, error) => {
    deliver = next
    fail = error
    return mocks.detach
  })
  SignalListener.attach(db, 'user')
})
afterEach(() => { SignalListener.clear(); vi.restoreAllMocks() })

describe('SignalListener', () => {
  it('attaches once and can attach a different user after clearing', () => {
    SignalListener.attach(db, 'user')
    expect(mocks.onSnapshot).toHaveBeenCalledTimes(1)
    expect(mocks.doc).toHaveBeenCalledWith(db, 'users', 'user')
    SignalListener.clear()
    SignalListener.clear()
    expect(mocks.detach).toHaveBeenCalledTimes(1)
    SignalListener.attach(db, 'other')
    expect(mocks.doc).toHaveBeenLastCalledWith(db, 'users', 'other')
  })

  it('routes independent channel changes and compares timestamp values, including nanoseconds', () => {
    const notes = vi.fn(), alarms = vi.fn()
    SignalListener.subscribe('NOTES', notes)
    SignalListener.subscribe('ALARMS', alarms)
    emit({ lastNoteChange: stamp(1), lastAlarmChange: stamp(2) })
    emit({ lastNoteChange: stamp(1), lastAlarmChange: stamp(2), unrelated: true })
    expect(notes).toHaveBeenCalledTimes(1)
    expect(alarms).toHaveBeenCalledTimes(1)
    emit({ lastNoteChange: stamp(1, 1), lastAlarmChange: stamp(2) })
    expect(notes).toHaveBeenCalledTimes(2)
    expect(alarms).toHaveBeenCalledTimes(1)
    emit({ lastNoteChange: stamp(1, 1), lastAlarmChange: stamp(3) })
    expect(alarms).toHaveBeenCalledTimes(2)
  })

  it('ignores local pending writes without swallowing the server confirmation', () => {
    const notes = vi.fn()
    SignalListener.subscribe('NOTES', notes)
    emit({ lastNoteChange: stamp(0) }) // initial load
    expect(mocks.recordRead).toHaveBeenLastCalledWith('SignalListener', 'LISTENER_INITIAL_FRESH', 1)
    notes.mockClear()
    emit({ lastNoteChange: stamp(1) }, true)
    expect(notes).not.toHaveBeenCalled()
    expect(mocks.recordRead).toHaveBeenLastCalledWith('SignalListener', 'LISTENER_LOCAL_ECHO', 1)
    emit({ lastNoteChange: stamp(1) })
    expect(notes).toHaveBeenCalledTimes(1)
    expect(mocks.recordRead).toHaveBeenLastCalledWith('SignalListener', 'LISTENER_UPDATE_FRESH', 1)
  })

  it('delivers cached signals and deduplicates the identical fresh snapshot', () => {
    const notes = vi.fn()
    SignalListener.subscribe('NOTES', notes)
    emit({ lastNoteChange: stamp(5) }, false, true)
    expect(mocks.recordRead).toHaveBeenLastCalledWith('SignalListener', 'LISTENER_INITIAL_CACHED', 1)
    emit({ lastNoteChange: stamp(5) })
    expect(notes).toHaveBeenCalledTimes(1)
  })

  it('ignores initially missing fields but not the removal of an observed signal', () => {
    const notes = vi.fn()
    SignalListener.subscribe('NOTES', notes)
    emit(undefined)
    expect(notes).not.toHaveBeenCalled()
    emit({ lastNoteChange: stamp(1) })
    emit({})
    emit(undefined)
    expect(notes).toHaveBeenCalledTimes(2)
  })

  it('does not replay old signals to a new subscriber and honors unsubscribe', () => {
    emit({ lastNoteChange: stamp(1) })
    const notes = vi.fn()
    const unsubscribe = SignalListener.subscribe('NOTES', notes)
    emit({ lastNoteChange: stamp(1) })
    expect(notes).not.toHaveBeenCalled()
    emit({ lastNoteChange: stamp(2) })
    unsubscribe()
    emit({ lastNoteChange: stamp(3) })
    expect(notes).toHaveBeenCalledTimes(1)
  })

  it('clears subscriptions and deduplication state across sign-out', () => {
    const old = vi.fn(), current = vi.fn()
    SignalListener.subscribe('NOTES', old)
    emit({ lastNoteChange: stamp(1) })
    SignalListener.clear()
    SignalListener.attach(db, 'other')
    SignalListener.subscribe('NOTES', current)
    emit({ lastNoteChange: stamp(1) })
    expect(old).toHaveBeenCalledTimes(1)
    expect(current).toHaveBeenCalledTimes(1)
  })

  it('isolates throwing subscribers and applies subscription changes on the next delivery', () => {
    const error = new Error('subscriber failed')
    const logged = vi.spyOn(console, 'error').mockImplementation(() => {})
    const late = vi.fn(), healthy = vi.fn()
    SignalListener.subscribe('NOTES', () => { SignalListener.subscribe('NOTES', late); throw error })
    SignalListener.subscribe('NOTES', healthy)
    emit({ lastNoteChange: stamp(1) })
    expect(healthy).toHaveBeenCalledTimes(1)
    expect(late).not.toHaveBeenCalled()
    expect(logged).toHaveBeenCalledWith('[SignalListener] subscriber callback threw', error)
    emit({ lastNoteChange: stamp(2) })
    expect(late).toHaveBeenCalledTimes(1)
  })

  it('reports listener errors without fabricating a channel change', () => {
    const notes = vi.fn(), error = new Error('permission denied')
    const logged = vi.spyOn(console, 'error').mockImplementation(() => {})
    SignalListener.subscribe('NOTES', notes)
    fail(error)
    expect(notes).not.toHaveBeenCalled()
    expect(logged).toHaveBeenCalledWith('[SignalListener] error', error)
  })
})
