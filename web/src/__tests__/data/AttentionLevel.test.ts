import { describe, it, expect } from 'vitest'
import {
  AttentionLevel,
  isDeviceTier,
  isRenderTier,
  serializeAttentionLevel,
  attentionLevelFromSerialized,
} from '../../data/AttentionLevel'

const ALL: AttentionLevel[] = [
  AttentionLevel.Hidden,
  AttentionLevel.Dimmed,
  AttentionLevel.Normal,
  AttentionLevel.DeviceTopN,
  AttentionLevel.DeviceBleed,
  AttentionLevel.DeviceAlarm,
]

describe('AttentionLevel', () => {
  it('levels are ordered least-to-most demanding', () => {
    const shuffled = [...ALL].reverse()
    expect([...shuffled].sort((a, b) => a - b)).toEqual(ALL)
    expect(AttentionLevel.Hidden < AttentionLevel.Normal).toBe(true)
    expect(AttentionLevel.DeviceAlarm > AttentionLevel.DeviceTopN).toBe(true)
  })

  it('the render-vs-device boundary is Normal', () => {
    for (const level of [AttentionLevel.Hidden, AttentionLevel.Dimmed, AttentionLevel.Normal]) {
      expect(isRenderTier(level)).toBe(true)
      expect(isDeviceTier(level)).toBe(false)
    }
    for (const level of [AttentionLevel.DeviceTopN, AttentionLevel.DeviceBleed, AttentionLevel.DeviceAlarm]) {
      expect(isDeviceTier(level)).toBe(true)
      expect(isRenderTier(level)).toBe(false)
    }
  })

  it('serialized form round-trips for every level', () => {
    for (const level of ALL) {
      expect(attentionLevelFromSerialized(serializeAttentionLevel(level))).toBe(level)
    }
  })

  it('serialized strings are the canonical snake-case names', () => {
    expect(serializeAttentionLevel(AttentionLevel.DeviceTopN)).toBe('device_top_n')
    expect(serializeAttentionLevel(AttentionLevel.DeviceAlarm)).toBe('device_alarm')
    expect(serializeAttentionLevel(AttentionLevel.Normal)).toBe('normal')
  })

  it('attentionLevelFromSerialized is undefined for an unknown string', () => {
    expect(attentionLevelFromSerialized('urgent')).toBeUndefined()
    expect(attentionLevelFromSerialized('')).toBeUndefined()
    expect(attentionLevelFromSerialized('Normal')).toBeUndefined()
  })
})
