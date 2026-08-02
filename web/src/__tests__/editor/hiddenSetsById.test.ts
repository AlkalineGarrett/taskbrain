import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'

/**
 * Stage 4 of the index→line-ID refactor: the controller's hidden /
 * recently-checked sets are stored by line identity, so they track a line
 * across a reorder. `hiddenIndices` / `recentlyCheckedIndices` remain positional
 * shims for render consumers, derived from the current line order.
 */
describe('hidden / recentlyChecked sets stored by id', () => {
  it('hiddenIndices follows its line across a move', () => {
    const c = controllerWith(
      { text: 'root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
      { text: 'C', branchIds: ['c'] },
    )
    // Mark line 'B' (index 2) hidden — via the positional shim setter.
    c.hiddenIndices = new Set([2])
    expect(c.hiddenLineIds).toEqual(new Set(['b']))

    // Move B up to index 1. The stored id set is unchanged; the positional
    // shim now reports B's NEW position.
    c.state.moveLinesInternal(2, 2, 1)
    expect(c.hiddenLineIds).toEqual(new Set(['b'])) // id stable across move
    expect(c.hiddenIndices).toEqual(new Set([1])) // position updated
  })

  it('setter/getter round-trip is order-relative', () => {
    const c = controllerWith(
      { text: 'root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: 'B', branchIds: ['b'] },
    )
    c.hiddenIndices = new Set([1, 2])
    expect(c.hiddenLineIds).toEqual(new Set(['a', 'b']))
    expect(c.hiddenIndices).toEqual(new Set([1, 2]))
  })
})
