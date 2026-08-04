import { describe, it, expect, afterEach } from 'vitest'
import {
  structuralWriteWhitelist,
  setStructuralWriteWhitelistEnabled,
} from '../../data/StructuralWriteWhitelist'

const HARDCODED = 'z37Ie8C9jVAnikk2KY99'

describe('StructuralWriteWhitelist hardcoded canaries', () => {
  afterEach(() => {
    structuralWriteWhitelist.clear()
    setStructuralWriteWhitelistEnabled(false)
  })

  it('gates everything on enabled (false in prod-like state)', () => {
    setStructuralWriteWhitelistEnabled(false)
    expect(structuralWriteWhitelist.has(HARDCODED)).toBe(false)
  })

  it('treats a hardcoded id as a canary when enabled', () => {
    setStructuralWriteWhitelistEnabled(true)
    expect(structuralWriteWhitelist.has(HARDCODED)).toBe(true)
  })

  it('hardcoded canaries survive clear() and appear in list()', () => {
    setStructuralWriteWhitelistEnabled(true)
    structuralWriteWhitelist.clear()
    expect(structuralWriteWhitelist.has(HARDCODED)).toBe(true)
    expect(structuralWriteWhitelist.list()).toContain(HARDCODED)
    expect(structuralWriteWhitelist.list()).toHaveLength(5)
  })

  it('UI-added ids union with the hardcoded set and are removable', () => {
    setStructuralWriteWhitelistEnabled(true)
    structuralWriteWhitelist.add('extra-note')
    expect(structuralWriteWhitelist.has('extra-note')).toBe(true)
    expect(structuralWriteWhitelist.list()).toContain('extra-note')
    structuralWriteWhitelist.remove('extra-note')
    expect(structuralWriteWhitelist.has('extra-note')).toBe(false)
    // Removing a UI id never drops a hardcoded one.
    expect(structuralWriteWhitelist.has(HARDCODED)).toBe(true)
  })
})
