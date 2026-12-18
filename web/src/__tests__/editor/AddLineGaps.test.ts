import { describe, it, expect } from 'vitest'
import { addLineGaps } from '../../editor/AddLineGaps'

const gaps = (lineCount: number, hosts: number[], depths: number[]) =>
  [...addLineGaps(lineCount, new Set(hosts), depths)].sort(([a], [b]) => a - b)

describe('addLineGaps', () => {
  it('a note without views gets its top and bottom', () => {
    expect(gaps(3, [], [0, 0, 0])).toEqual([[0, 0], [3, 0]])
  })

  it('a view line gets both sides; one button where a side meets the top or bottom', () => {
    expect(gaps(4, [0, 2], [0, 0, 1, 0])).toEqual([[0, 0], [1, 0], [2, 1], [3, 1], [4, 0]])
    expect(gaps(2, [1], [0, 0])).toEqual([[0, 0], [1, 0], [2, 0]])
  })

  it('after a view line with children, the new line is its first child', () => {
    expect(gaps(4, [1], [0, 0, 1, 0])).toEqual([[0, 0], [1, 0], [2, 1], [4, 0]])
  })

  it('between two view lines there is one button, a sibling of the lower one', () => {
    expect(gaps(4, [1, 2], [0, 1, 0, 0])).toEqual([[0, 0], [1, 1], [2, 0], [3, 0], [4, 0]])
  })
})
