import { describe, it, expect } from 'vitest'
import { isCheckedLine, isCancelledLine, isClosedLine } from '../../data/checkbox'
import { CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED } from '../../editor/LinePrefixes'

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

  it('isClosedLine matches both terminal states, not open ones', () => {
    expect(isClosedLine(`${CHECKBOX_CHECKED}a`)).toBe(true)
    expect(isClosedLine(`${CHECKBOX_CANCELLED}a`)).toBe(true)
    expect(isClosedLine(`${CHECKBOX_UNCHECKED}a`)).toBe(false)
    expect(isClosedLine('plain')).toBe(false)
  })

  it('tolerates leading depth tabs', () => {
    expect(isCancelledLine(`\t\t${CHECKBOX_CANCELLED}deep`)).toBe(true)
    expect(isClosedLine(`\t${CHECKBOX_CHECKED}x`)).toBe(true)
  })
})
