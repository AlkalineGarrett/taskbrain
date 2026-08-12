import { describe, it, expect } from 'vitest'
import { structuralSignature, signaturesEqual, type NoteLine } from '@/data/Note'

// Mirror of Android ViewModelPureLogicTest's structuralSignature cases. Guards the
// live-sync comparison contract: reconstruction re-prefixes depth as leading tabs
// while the editor is tab-free, so the signature normalizes tabs and keys on
// (tab-free text, parentBranchId) — a note's own save echo compares equal while a
// real text OR structural change does not. See docs/note-types.md Anti-pattern 5.

const nl = (content: string, branchId: string, extra: Partial<NoteLine> = {}): NoteLine => ({
  content,
  branchId,
  ...extra,
})

describe('structuralSignature', () => {
  it('strips leading depth tabs but keeps parent', () => {
    const lines = [nl('Parent', 'b0'), nl('\tChild', 'b1', { parentBranchId: 'b0' })]
    expect(structuralSignature(lines)).toEqual([
      ['Parent', null],
      ['Child', 'b0'],
    ])
  })

  it('matches reconstruction (parentBranchId) and save-payload (parentIndex) forms', () => {
    // This is the fix for the edit→save churn: the save echo (parentIndex form)
    // must compare equal to the editor/reconstruction (parentBranchId form).
    const reconstruction = [
      nl('Root', 'b0', { parentBranchId: null }),
      nl('\tChild', 'b1', { parentBranchId: 'b0' }),
      nl('\t\tGrand', 'b2', { parentBranchId: 'b1' }),
    ]
    const saveForm = [
      nl('Root', 'b0', { parentIndex: 0 }),
      nl('Child', 'b1', { parentIndex: 0 }),
      nl('Grand', 'b2', { parentIndex: 1 }),
    ]
    expect(signaturesEqual(structuralSignature(reconstruction), structuralSignature(saveForm))).toBe(true)
  })

  it('differs on a same-depth reparent (parent-compare beats depth-compare)', () => {
    // "X" is one level deep in both, under a different parent — a depth-only
    // compare would call these equal; parent-compare must not.
    const underA = [nl('A', 'a'), nl('B', 'b'), nl('\tX', 'x', { parentBranchId: 'a' })]
    const underB = [nl('A', 'a'), nl('B', 'b'), nl('\tX', 'x', { parentBranchId: 'b' })]
    expect(signaturesEqual(structuralSignature(underA), structuralSignature(underB))).toBe(false)
  })

  it('differs on a text change', () => {
    expect(signaturesEqual(structuralSignature([nl('A', 'a')]), structuralSignature([nl('A!', 'a')]))).toBe(false)
  })

  it('signaturesEqual is false on differing length', () => {
    expect(signaturesEqual(structuralSignature([nl('A', 'a')]), structuralSignature([]))).toBe(false)
  })
})
