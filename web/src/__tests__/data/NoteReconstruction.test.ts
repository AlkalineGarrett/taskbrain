import { describe, it, expect } from 'vitest'
import type { NoteBranch } from '../../data/NoteBranch'
import {
  rebuildAllNotes,
  rebuildAffectedNotes,
  reconstructNote,
  reconstructNoteLines,
  indexChildrenByParent,
} from '../../data/NoteReconstruction'
import { branch, note } from "../factories"

function toMap(notes: NoteBranch[]): Map<string, NoteBranch> {
  const map = new Map<string, NoteBranch>()
  for (const n of notes) map.set(n.id, n)
  return map
}

// Re-export the production helper with a shorter name for test readability.
const childrenByParent = indexChildrenByParent

describe('rebuildAllNotes', () => {
  it('single root with no children projects branch into Note', () => {
    const root = branch({ id: 'r1', selfLine: 'Hello' })
    const result = rebuildAllNotes(toMap([root]))
    expect(result.notes).toHaveLength(1)
    expect(result.notes[0]!.id).toBe('r1')
    expect(result.notes[0]!.text).toBe('Hello')
    expect(result.notesNeedingFix.size).toBe(0)
  })

  it('root with descendants reconstructs content from tree', () => {
    const root = branch({ id: 'r1', selfLine: 'Title', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'Line one', parentId: 'r1', rootId: 'r1' })
    const c2 = branch({ id: 'c2', selfLine: 'Line two', parentId: 'r1', rootId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.text).toBe('Title\nLine one\nLine two')
    expect(result.notesNeedingFix.size).toBe(0)
  })

  it('orphan refs in children dropped and mark needsFix', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1', 'c2', 'c3'] })
    const c2 = branch({ id: 'c2', selfLine: 'Only child', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c2]))
    expect(result.notes[0]!.text).toBe('Root\nOnly child')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('stray child linked via parentId appended at end and marks needsFix', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Known', parentId: 'r1' })
    const c2 = branch({ id: 'c2', selfLine: 'Stray', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.text).toBe('Root\nKnown\nStray')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  // Defensive strip-on-read guard (Phase 6 risk #7 / Open Decision H1):
  // depth comes from the tree; a legacy/buggy tab-prefixed selfLine must not
  // render double-tabbed. Saves already strip tabs, so this only matters for
  // corrupt/legacy data — but it's a cheap permanent guard.
  // Render-depth convention: root's direct children render flush (depth 0);
  // tabs begin at grandchildren. So a legacy tab on a direct child is stripped
  // to flush, and the double-tab risk shows at grandchild depth.
  it('strips a legacy tab from a direct child selfLine (renders flush)', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: '\tLegacy', parentId: 'r1', rootId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1]))
    // Without the guard this would be '\tLegacy' (a spurious indent).
    expect(result.notes[0]!.text).toBe('Root\nLegacy')
  })

  it('strips a legacy tab from a grandchild selfLine (no double-tab)', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Mid', parentId: 'r1', rootId: 'r1', children: ['g1'] })
    // g1 renders at depth 1 (prefix '\t'); its selfLine erroneously carries a tab.
    const g1 = branch({ id: 'g1', selfLine: '\tDeep', parentId: 'c1', rootId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1, g1]))
    // Exactly one tab (the structural depth), not two.
    expect(result.notes[0]!.text).toBe('Root\nMid\n\tDeep')
  })

  it('strips a legacy tab from a stray child too', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: [] })
    // Stray: linked via parentId but absent from children; renders flush (depth 0).
    const stray = branch({ id: 's1', selfLine: '\tStray', parentId: 'r1', rootId: 'r1' })
    const result = rebuildAllNotes(toMap([root, stray]))
    expect(result.notes[0]!.text).toBe('Root\nStray')
  })

  it('all declared refs orphaned but strays present reconstructs from strays', () => {
    const root = branch({ id: 'r1', selfLine: 'Alarms', children: ['orphan1', 'orphan2'] })
    const real1 = branch({ id: 'real1', selfLine: 'Real 1', parentId: 'r1' })
    const real2 = branch({ id: 'real2', selfLine: 'Real 2', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, real1, real2]))
    expect(result.notes[0]!.text).toBe('Alarms\nReal 1\nReal 2')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('deleted child dropped and marks needsFix', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'Live', parentId: 'r1' })
    const c2 = branch({ id: 'c2', selfLine: 'Deleted', parentId: 'r1', state: 'deleted' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.text).toBe('Root\nLive')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('cut-delete child dropped and marks needsFix', () => {
    // cut-delete docs are parked awaiting paste; they must be filtered out of
    // reconstructed trees the same way soft-deleted docs are. The doc is still
    // in Firestore and may be reclaimed by a later paste, but until then the
    // parent should render as if the line is gone.
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'Live', parentId: 'r1' })
    const cutChild = branch({ id: 'c2', selfLine: 'Parked for paste', parentId: 'r1', state: 'cut-delete' })
    const result = rebuildAllNotes(toMap([root, c1, cutChild]))
    expect(result.notes[0]!.text).toBe('Root\nLive')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('child with mismatched parentId dropped from ref list', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Not mine', parentId: 'someone-else' })
    const result = rebuildAllNotes(toMap([root, c1]))
    expect(result.notes[0]!.text).toBe('Root')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('nested strays render at correct depth', () => {
    const root = branch({ id: 'r1', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Known', parentId: 'r1' })
    const grandchild = branch({ id: 'gc1', selfLine: 'Stray gc', parentId: 'c1' })
    const result = rebuildAllNotes(toMap([root, c1, grandchild]))
    expect(result.notes[0]!.text).toBe('Root\nKnown\n\tStray gc')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('multiple roots are each reconstructed independently', () => {
    const root1 = branch({ id: 'r1', selfLine: 'First' })
    const root2 = branch({ id: 'r2', selfLine: 'Second', children: ['c1'] })
    const child = branch({ id: 'c1', selfLine: 'Child', parentId: 'r2' })
    const result = rebuildAllNotes(toMap([root1, root2, child]))
    expect(result.notes.find(n => n.id === 'r1')!.text).toBe('First')
    expect(result.notes.find(n => n.id === 'r2')!.text).toBe('Second\nChild')
  })

  it('orphaned child (rootId points to non-existent root) is excluded from top-level', () => {
    const orphan = branch({ id: 'o1', selfLine: 'Orphan', parentId: 'missing', rootId: 'missing' })
    const result = rebuildAllNotes(toMap([orphan]))
    expect(result.notes).toHaveLength(0)
  })

  it('deleted root still returned as top-level', () => {
    const root = branch({ id: 'r1', selfLine: 'Deleted root', state: 'deleted' })
    const result = rebuildAllNotes(toMap([root]))
    expect(result.notes).toHaveLength(1)
  })
})

describe('rebuildAffectedNotes', () => {
  it('single root changed', () => {
    const existing = [note({ id: 'a', text: 'Old' }), note({ id: 'b', text: 'Beta' })]
    const branches = toMap([branch({ id: 'a', selfLine: 'New' }), branch({ id: 'b', selfLine: 'Beta' })])
    const result = rebuildAffectedNotes(existing, new Set(['a']), branches)
    expect(result.notes.find(n => n.id === 'a')!.text).toBe('New')
  })

  it('root deleted (removed from branches)', () => {
    const existing = [note({ id: 'a' }), note({ id: 'b' })]
    const branches = toMap([branch({ id: 'b' })])
    const result = rebuildAffectedNotes(existing, new Set(['a']), branches)
    expect(result.notes).toHaveLength(1)
    expect(result.notes[0]!.id).toBe('b')
  })

  it('new root added', () => {
    const existing = [note({ id: 'a' })]
    const branches = toMap([branch({ id: 'a' }), branch({ id: 'b', selfLine: 'new' })])
    const result = rebuildAffectedNotes(existing, new Set(['b']), branches)
    expect(result.notes).toHaveLength(2)
  })

  it('unchanged roots preserved by reference', () => {
    const noteA = note({ id: 'a' })
    const noteB = note({ id: 'b' })
    const existing = [noteA, noteB]
    const branches = toMap([branch({ id: 'a', selfLine: 'changed' }), branch({ id: 'b' })])
    const result = rebuildAffectedNotes(existing, new Set(['a']), branches)
    expect(result.notes[1]).toBe(noteB)
  })

  it('returns same reference when no changes', () => {
    const noteA = note({ id: 'a' })
    const existing = [noteA]
    const branches = toMap([branch({ id: 'a' })])
    const result = rebuildAffectedNotes(existing, new Set(['x']), branches)
    expect(result.notes).toBe(existing)
  })

  it('fix applied marks notesNeedingFix', () => {
    const existing = [note({ id: 'r', text: 'Old' })]
    const branches = toMap([branch({ id: 'r', selfLine: 'New', children: ['orphan'] })])
    const result = rebuildAffectedNotes(existing, new Set(['r']), branches)
    expect([...result.notesNeedingFix]).toEqual(['r'])
  })
})

describe('reconstructNote', () => {
  it('no children or refs projects branch into Note with single line', () => {
    const n = branch({ id: 'a', selfLine: 'Plain' })
    const raw = toMap([n])
    const [result, fixed] = reconstructNote(n, raw, childrenByParent(raw))
    expect(result.id).toBe('a')
    expect(result.text).toBe('Plain')
    expect(result.lines).toEqual([{ content: 'Plain', branchId: 'a', parentBranchId: null }])
    expect(fixed).toBe(false)
  })

  it('declared children in order', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'A', parentId: 'r' })
    const c2 = branch({ id: 'c2', selfLine: 'B', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [result, fixed] = reconstructNote(root, raw, childrenByParent(raw))
    expect(result.text).toBe('Root\nA\nB')
    expect(fixed).toBe(false)
  })

  it('legacy "" in children is dropped as an orphan (post-migration)', () => {
    // Pre-migration, "" was a spacer sentinel. Post-migration, all empty
    // lines are real docs — an "" entry is data corruption that the orphan-
    // drop path catches and flags via `fixed = true`.
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', '', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'A', parentId: 'r' })
    const c2 = branch({ id: 'c2', selfLine: 'B', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [result, fixed] = reconstructNote(root, raw, childrenByParent(raw))
    expect(result.text).toBe('Root\nA\nB')
    expect(fixed).toBe(true)
  })

  it('orphan ref dropped sets fixed true', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['missing'] })
    const raw = toMap([root])
    const [, fixed] = reconstructNote(root, raw, childrenByParent(raw))
    expect(fixed).toBe(true)
  })

  it('stray child appended sets fixed true', () => {
    const root = branch({ id: 'r', selfLine: 'Root' })
    const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'r' })
    const raw = toMap([root, stray])
    const [result, fixed] = reconstructNote(root, raw, childrenByParent(raw))
    expect(result.text).toBe('Root\nStray')
    expect(fixed).toBe(true)
  })

  it('preserves non-content fields', () => {
    const root = branch({
      id: 'r',
      selfLine: 'Root',
      children: ['c1'],
      tags: ['important'],
      state: 'active',
      path: 'my-note',
    })
    const c1 = branch({ id: 'c1', selfLine: 'Child', parentId: 'r' })
    const raw = toMap([root, c1])
    const [result] = reconstructNote(root, raw, childrenByParent(raw))
    expect(result.tags).toEqual(['important'])
    expect(result.state).toBe('active')
    expect(result.path).toBe('my-note')
  })
})

describe('reconstructNoteLines', () => {
  it('returns per-line NoteLines with branchIds', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'First', parentId: 'r' })
    const c2 = branch({ id: 'c2', selfLine: 'Second', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines).toEqual([
      { content: 'Root', branchId: 'r', parentBranchId: null },
      { content: 'First', branchId: 'c1', parentBranchId: 'r' },
      { content: 'Second', branchId: 'c2', parentBranchId: 'r' },
    ])
    expect(fixed).toBe(false)
  })

  it('drops declared child whose doc is missing from branches (partial-sync window)', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'new_child', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'First', parentId: 'r' })
    const c2 = branch({ id: 'c2', selfLine: 'Second', parentId: 'r' })
    // new_child absent from raw map
    const raw = toMap([root, c1, c2])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'First', 'Second'])
    expect(fixed).toBe(true)
  })

  it('appends stray (parentId but not in children) at end', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Known', parentId: 'r' })
    const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Known', 'Stray'])
    expect(lines.map(l => l.branchId)).toEqual(['r', 'c1', 's'])
    expect(fixed).toBe(true)
  })

  it('matches reconstructNote output line-by-line (drift guard)', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'missing_c', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'First', children: ['gc1'], parentId: 'r' })
    const c2 = branch({ id: 'c2', selfLine: 'Second', parentId: 'r' })
    const gc1 = branch({ id: 'gc1', selfLine: 'GC', parentId: 'c1' })
    const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, c2, gc1, stray])
    const cbp = childrenByParent(raw)

    const [lines, linesFixed] = reconstructNoteLines(root, raw, cbp)
    const [reconstructed, contentFixed] = reconstructNote(root, raw, cbp)

    expect(lines.map(l => l.content).join('\n')).toBe(reconstructed.text)
    expect(linesFixed).toBe(contentFixed)
  })

  it('duplicate children ref placed once and flagged', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'Once', parentId: 'r' })
    const raw = toMap([root, c1])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Once'])
    expect(fixed).toBe(true)
  })

  it('cycle via children does not loop', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1'] })
    const c1 = branch({ id: 'c1', selfLine: 'First', children: ['r'], parentId: 'r' })
    const raw = toMap([root, c1])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'First'])
    expect(fixed).toBe(true)
  })

  it('orphan ref and stray child in same walk both applied', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['c1', 'missing'] })
    const c1 = branch({ id: 'c1', selfLine: 'Declared', parentId: 'r' })
    const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Declared', 'Stray'])
    expect(fixed).toBe(true)
  })

  it('deeply nested stray renders at correct depth', () => {
    const root = branch({ id: 'r', selfLine: 'Root', children: ['a'] })
    const a = branch({ id: 'a', selfLine: 'A', children: ['b'], parentId: 'r' })
    const b = branch({ id: 'b', selfLine: 'B', children: ['c'], parentId: 'a' })
    const c = branch({ id: 'c', selfLine: 'C', parentId: 'b' })
    const stray = branch({ id: 's', selfLine: 'Stray', parentId: 'c' })
    const raw = toMap([root, a, b, c, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'A', '\tB', '\t\tC', '\t\t\tStray'])
    expect(fixed).toBe(true)
  })
})
