import { describe, it, expect } from 'vitest'
import {
  newSentinelBranchId,
  isSentinelBranchId,
  originOfSentinel,
  BRANCH_ID_SENTINEL_PREFIX,
} from '../../data/BranchIdSentinel'

describe('BranchIdSentinel', () => {
  it('newSentinelBranchId produces sentinel with correct prefix and origin code', () => {
    const id = newSentinelBranchId('paste')
    expect(id.startsWith(BRANCH_ID_SENTINEL_PREFIX)).toBe(true)
    expect(id).toMatch(/^@paste_[a-f0-9]+$/i)
  })

  it('isSentinelBranchId recognizes sentinels and rejects real ids', () => {
    expect(isSentinelBranchId('@paste_abc123')).toBe(true)
    expect(isSentinelBranchId(newSentinelBranchId('split'))).toBe(true)
    expect(isSentinelBranchId('aE5eVp2p2uiusUXqVa8T')).toBe(false)
    expect(isSentinelBranchId(null)).toBe(false)
    expect(isSentinelBranchId(undefined)).toBe(false)
    expect(isSentinelBranchId('')).toBe(false)
  })

  it('originOfSentinel extracts origin code', () => {
    expect(originOfSentinel(newSentinelBranchId('paste'))).toBe('paste')
    expect(originOfSentinel(newSentinelBranchId('split'))).toBe('split')
    expect(originOfSentinel('@agent_xyz')).toBe('agent')
    expect(originOfSentinel('aE5eVp2p2uiusUXqVa8T')).toBeNull()
    expect(originOfSentinel(null)).toBeNull()
  })

  it('newSentinelBranchId generates distinct ids across calls', () => {
    const ids = Array.from({ length: 20 }, () => newSentinelBranchId('paste'))
    expect(new Set(ids).size).toBe(ids.length)
  })

  const origins: Array<'typed' | 'paste' | 'split' | 'agent' | 'directive' | 'surgical'> = [
    'typed', 'paste', 'split', 'agent', 'directive', 'surgical',
  ]
  it.each(origins)('origin %s round-trips through originOfSentinel', (origin) => {
    const id = newSentinelBranchId(origin)
    expect(originOfSentinel(id)).toBe(origin)
  })
})
