import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { LineState } from '../../editor/LineState'
import {
  assertParentBranchIdsConsistent,
  setStructuralParentOracle,
} from '../../editor/deriveParentBranchIds'

/**
 * Phase 6 dual-write oracle — proves the consistency check has teeth before it
 * guards the site-by-site structural conversion. Positive: a freshly-loaded
 * (seeded) note is consistent. Negative: a construction site that leaves
 * `parentBranchId` at its default is caught, both directly and via
 * `notifyChange` when the oracle is enabled.
 *
 * Cross-platform mirror: StructuralParentOracleTest.kt.
 */
describe('structural parent oracle', () => {
  afterEach(() => setStructuralParentOracle(false))

  it('passes on a freshly-seeded note (init derives parentBranchId from tabs)', () => {
    const c = controllerWith(
      { text: 'Root', branchIds: ['root'] },
      { text: 'A', branchIds: ['a'] },
      { text: '\tA1', branchIds: ['a1'] },
    )
    expect(() => assertParentBranchIdsConsistent(c.state.lines)).not.toThrow()
  })

  it('catches a line added without its structural parent set', () => {
    const c = controllerWith({ text: 'Root', branchIds: ['root'] })
    // Unconverted-mutation stand-in: a flush line whose parent should be 'root'
    // but is left at the null default.
    c.state.lines.push(new LineState('B', undefined, ['b']))
    expect(() => assertParentBranchIdsConsistent(c.state.lines)).toThrow(
      /structural-parent-oracle/,
    )
  })

  it('fires from notifyChange only when enabled', () => {
    const c = controllerWith({ text: 'Root', branchIds: ['root'] })
    c.state.lines.push(new LineState('B', undefined, ['b'])) // drift present

    // Off by default: the production path is untouched.
    expect(() => c.state.notifyChange()).not.toThrow()

    // On: the drift is surfaced loudly.
    setStructuralParentOracle(true)
    expect(() => c.state.notifyChange()).toThrow(/structural-parent-oracle/)
  })
})
