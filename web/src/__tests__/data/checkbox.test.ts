import { describe, it, expect } from 'vitest'
import { isCheckedLine, isCancelledLine, isImpliedLine, isClosedLine } from '../../data/checkbox'
import { CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED, CHECKBOX_IMPLIED } from '../../editor/LinePrefixes'

describe('checkbox line predicates', () => {
  it('isCheckedLine only matches checked', () => {
    expect(isCheckedLine(`${CHECKBOX_CHECKED}a`)).toBe(true)
    expect(isCheckedLine(`${CHECKBOX_UNCHECKED}a`)).toBe(false)
    expect(isCheckedLine(`${CHECKBOX_CANCELLED}a`)).toBe(false)
    expect(isCheckedLine('plain')).toBe(false)
  })

  it('isCancelledLine only matches cancelled', () => {
    expect(isCancelledLine(`${CHECKBOX_CANCELLED}a`)).toBe(true)
    expect(isCancelledLine(`${CHECKBOX_CHECKED}a`)).toBe(false)
    expect(isCancelledLine(`${CHECKBOX_UNCHECKED}a`)).toBe(false)
    expect(isCancelledLine('plain')).toBe(false)
  })

  it('isImpliedLine only matches implied-complete, distinct from cancelled/checked', () => {
    expect(isImpliedLine(`${CHECKBOX_IMPLIED}a`)).toBe(true)
    expect(isImpliedLine(`${CHECKBOX_CANCELLED}a`)).toBe(false)
    expect(isImpliedLine(`${CHECKBOX_CHECKED}a`)).toBe(false)
    expect(isImpliedLine(`${CHECKBOX_UNCHECKED}a`)).toBe(false)
    // implied is NOT cancelled — the cancelled-specific strikethrough must not apply to it
    expect(isCancelledLine(`${CHECKBOX_IMPLIED}a`)).toBe(false)
  })

  it('isClosedLine matches all three terminal states, not open ones', () => {
    expect(isClosedLine(`${CHECKBOX_CHECKED}a`)).toBe(true)
    expect(isClosedLine(`${CHECKBOX_CANCELLED}a`)).toBe(true)
    expect(isClosedLine(`${CHECKBOX_IMPLIED}a`)).toBe(true)
    expect(isClosedLine(`${CHECKBOX_UNCHECKED}a`)).toBe(false)
    expect(isClosedLine('plain')).toBe(false)
  })

  it('tolerates leading depth tabs', () => {
    expect(isCancelledLine(`\t\t${CHECKBOX_CANCELLED}deep`)).toBe(true)
    expect(isImpliedLine(`\t\t${CHECKBOX_IMPLIED}deep`)).toBe(true)
    expect(isClosedLine(`\t${CHECKBOX_CHECKED}x`)).toBe(true)
  })
})
