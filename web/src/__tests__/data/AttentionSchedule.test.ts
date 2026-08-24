import { describe, it, expect } from 'vitest'
import { AttentionLevel } from '../../data/AttentionLevel'
import { escalatedLevel, levelAt, type Stage } from '../../data/AttentionSchedule'

const anchor = 1000
// top_n triggers 200ms before due (at 800), alarm at due (1000).
const stages: Stage[] = [
  { level: AttentionLevel.DeviceTopN, offsetMs: -200 },
  { level: AttentionLevel.DeviceAlarm, offsetMs: 0 },
]

describe('escalatedLevel', () => {
  it('is Normal before any stage fires', () => {
    expect(escalatedLevel(700, anchor, stages)).toBe(AttentionLevel.Normal)
  })

  it('rises as trigger times pass', () => {
    expect(escalatedLevel(850, anchor, stages)).toBe(AttentionLevel.DeviceTopN)
    expect(escalatedLevel(1000, anchor, stages)).toBe(AttentionLevel.DeviceAlarm)
    expect(escalatedLevel(5000, anchor, stages)).toBe(AttentionLevel.DeviceAlarm)
  })

  it('takes the highest reached stage regardless of order', () => {
    expect(escalatedLevel(1000, anchor, [...stages].reverse())).toBe(AttentionLevel.DeviceAlarm)
  })

  it('is Normal for a task with no stages (due, no reminder)', () => {
    expect(escalatedLevel(9999, anchor, [])).toBe(AttentionLevel.Normal)
  })

  it('never lowers below Normal (rising-only)', () => {
    const dimmed: Stage[] = [{ level: AttentionLevel.Dimmed, offsetMs: -500 }]
    expect(escalatedLevel(1000, anchor, dimmed)).toBe(AttentionLevel.Normal)
  })
})

describe('levelAt', () => {
  it('gate forces Hidden before start_after', () => {
    expect(levelAt(850, anchor, stages, 900, false)).toBe(AttentionLevel.Hidden)
    expect(levelAt(950, anchor, stages, 900, false)).toBe(AttentionLevel.DeviceTopN)
  })

  it('with no gate is pure escalate', () => {
    expect(levelAt(1000, anchor, stages, null, false)).toBe(AttentionLevel.DeviceAlarm)
  })

  it('caps a resolved occurrence below the device band', () => {
    expect(levelAt(1000, anchor, stages, null, true)).toBe(AttentionLevel.Normal)
  })

  it('resolution clamp does not raise a render-tier level', () => {
    expect(levelAt(700, anchor, stages, null, true)).toBe(AttentionLevel.Normal)
  })
})
