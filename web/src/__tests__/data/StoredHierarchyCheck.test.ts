import { describe, it, expect } from 'vitest'
import { compareStoredHierarchyToTabs } from '../../data/StoredHierarchyCheck'

/**
 * Phase 6: does the hierarchy stored in Firestore agree with the hierarchy the
 * tab layout implies? This is the ONLY independent check available for the six
 * sites where `parentBranchId` is derived from tabs (where the oracle compares
 * the tab derivation against itself and can never fail).
 *
 * The empty-line case below is the load-bearing one: tab derivation deliberately
 * refuses to make an empty line a parent, so if the stored tree parents a child
 * directly onto an empty branch, the two representations disagree *by design* —
 * and flipping readers onto the pointer would move that child in Firestore.
 */
const line = (text: string, id: string) => ({ text, branchIds: [id] })

/** Stored tree as a plain map: branchId -> parentId. */
const storedFrom = (m: Record<string, string | null>) =>
  (id: string) => (id in m ? m[id]! : undefined)

describe('compareStoredHierarchyToTabs', () => {
  it('agrees for a well-formed nested note', () => {
    const lines = [line('Root', 'root'), line('A', 'a'), line('\tA1', 'a1'), line('B', 'b')]
    const stored = storedFrom({ root: null, a: 'root', a1: 'a', b: 'root' })
    expect(compareStoredHierarchyToTabs(lines, stored)).toEqual([])
  })

  it('reports a child the stored tree hangs somewhere the tabs do not', () => {
    // Stored says a1 belongs to B; the tabs render it under A.
    const lines = [line('Root', 'root'), line('A', 'a'), line('\tA1', 'a1'), line('B', 'b')]
    const stored = storedFrom({ root: null, a: 'root', a1: 'b', b: 'root' })
    expect(compareStoredHierarchyToTabs(lines, stored)).toEqual([
      { index: 2, branchId: 'a1', storedParentId: 'b', tabParentId: 'a' },
    ])
  })

  it('EMPTY-LINE PARENT: stored tree parents onto an empty branch, tabs cannot', () => {
    // Root / A / "" (empty, indented) / \t\tchild
    // Tab derivation: empty lines never push the stack, so `child` attaches to A.
    // A stored tree that hangs `child` off the empty branch therefore disagrees.
    const lines = [
      line('Root', 'root'),
      line('A', 'a'),
      line('\t', 'empty'),
      line('\t\tchild', 'child'),
    ]
    const stored = storedFrom({ root: null, a: 'root', empty: 'a', child: 'empty' })
    const mismatches = compareStoredHierarchyToTabs(lines, stored)
    expect(mismatches).toEqual([
      { index: 3, branchId: 'child', storedParentId: 'empty', tabParentId: 'a' },
    ])
  })

  it('skips branches that are not loaded rather than reporting them', () => {
    const lines = [line('Root', 'root'), line('A', 'a')]
    expect(compareStoredHierarchyToTabs(lines, () => undefined)).toEqual([])
  })

  it('does not compare line 0 (the note root has no in-note parent)', () => {
    const lines = [line('Root', 'root'), line('A', 'a')]
    const stored = storedFrom({ root: 'some-outside-parent', a: 'root' })
    expect(compareStoredHierarchyToTabs(lines, stored)).toEqual([])
  })
})
