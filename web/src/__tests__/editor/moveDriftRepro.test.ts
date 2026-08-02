import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { setStructuralParentOracle } from '../../editor/deriveParentBranchIds'

// Regression: moving a child up past a blank line (device note "scratch
// testing", 2026-08-02) drifted parentBranchId from the tab layout. Move seeded
// depth from the pointer chain then permuted it; across a gap that diverges from
// the text. Now it re-derives from the destination text. Exhaustive over move
// sequences with the throwing oracle on.
describe('move drift search', () => {
  afterEach(() => setStructuralParentOracle(false))

  const build = () =>
    controllerWith(
      { text: '🧪scratch testing', branchIds: ['root'] },
      { text: '', branchIds: ['e'] },
      { text: '• Here is a line', branchIds: ['h'] },
      { text: '\t• Shallower', branchIds: ['s'] },
      { text: '\t• Deeper line', branchIds: ['d'] },
    )

  // Each step: move line at index `i` up (dir -1) or down (dir +1).
  const STEPS: Array<[number, number]> = []
  for (let i = 1; i <= 4; i++) for (const dir of [-1, 1]) STEPS.push([i, dir])

  function* seqs(depth: number): Generator<Array<[number, number]>> {
    if (depth === 0) { yield []; return }
    for (const rest of seqs(depth - 1)) for (const s of STEPS) yield [s, ...rest]
  }

  it('search', () => {
    const failures: string[] = []
    for (let len = 1; len <= 3; len++) {
      for (const seq of seqs(len)) {
        const c = build()
        setStructuralParentOracle(true)
        try {
          for (const [i, dir] of seq) {
            const target = dir < 0 ? i - 1 : i + 1
            if (target < 1 || target >= c.state.lines.length) continue
            c.state.moveLinesInternal(i, i, target)
          }
        } catch (e) {
          const desc = seq.map(([i, d]) => `${d < 0 ? 'up' : 'dn'}(${i})`).join(' → ')
          failures.push(`${desc} :: ${(e as Error).message}`)
        } finally {
          setStructuralParentOracle(false)
        }
      }
    }
    expect(failures.slice(0, 5)).toEqual([])
  })
})
