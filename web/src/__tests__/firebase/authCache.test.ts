import { describe, it, expect, beforeEach } from 'vitest'
import { getCachedUid, setCachedUid } from '@/firebase/authCache'

describe('authCache', () => {
  beforeEach(() => localStorage.clear())

  it('returns null when no uid is cached', () => {
    expect(getCachedUid()).toBeNull()
  })

  it('round-trips a uid', () => {
    setCachedUid('user-123')
    expect(getCachedUid()).toBe('user-123')
  })

  it('clears the cached uid on sign-out (null)', () => {
    setCachedUid('user-123')
    setCachedUid(null)
    expect(getCachedUid()).toBeNull()
  })
})
