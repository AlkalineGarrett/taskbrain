import { describe, it, expect, afterEach } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { setStructuralParentOracle } from '../../editor/deriveParentBranchIds'

/**
 * Regression: an `indent → unindent` round-trip on the device note "scratch
 * testing" left `parentBranchId` disagreeing with the tab layout (oracle
 * POINTER drift, 2026-08-02). Two gap sources: (1) indent counted an EMPTY line
 * as a valid previous sibling, and (2) indent/unindent seeded depth from the
 * pointer chain (`tabDepthsFromStructure`) while mutating the text — when a gap
 * made the two diverge, the reassigned pointers no longer matched the text.
 *
 * This exhaustively drives every indent/unindent sequence up to length 4 over a
 * structure with an empty line and a subtree, with the throwing oracle on, and
 * asserts none drift. A structural regression here throws with the exact
 * sequence.
 */
describe('indent/unindent never drift parentBranchId from tabs', () => {
  afterEach(() => setStructuralParentOracle(false))

  const build = () =>
    controllerWith(
      { text: '🧪scratch testing', branchIds: ['root'] },
      { text: '', branchIds: ['e'] },
      { text: '• Here is a line', branchIds: ['h'] },
      { text: '\t• Shallower', branchIds: ['s'] },
      { text: '\t• Deeper line', branchIds: ['d'] },
    )

  const OPS = ['indent', 'unindent'] as const
  const TARGETS = [1, 2, 3, 4] // empty, Here, Shallower, Deeper

  function* seqs(depth: number): Generator<Array<[number, string]>> {
    if (depth === 0) {
      yield []
      return
    }
    for (const rest of seqs(depth - 1)) {
      for (const t of TARGETS) for (const op of OPS) yield [[t, op], ...rest]
    }
  }

  it('holds across every sequence up to length 4', () => {
    const failures: string[] = []
    for (let len = 1; len <= 4; len++) {
      for (const seq of seqs(len)) {
        const c = build()
        setStructuralParentOracle(true)
        try {
          for (const [target, op] of seq) {
            c.state.focusedLineIndex = target
            c.state.clearSelection()
            if (op === 'indent') c.state.indentInternal()
            else c.state.unindentInternal()
          }
        } catch (e) {
          const desc = seq.map(([t, o]) => `${o}(${t})`).join(' → ')
          failures.push(`${desc} :: ${(e as Error).message}`)
        } finally {
          setStructuralParentOracle(false)
        }
      }
    }
    expect(failures.slice(0, 5)).toEqual([])
  })
})
