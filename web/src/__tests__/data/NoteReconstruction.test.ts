import { describe, it, expect } from 'vitest'
import type { NoteBranch } from '../../data/Note'
import {
  rebuildAllNotes,
  rebuildAffectedNotes,
  reconstructNoteContent,
  reconstructNoteLines,
  indexChildrenByParent,
} from '../../data/NoteReconstruction'
import { note } from '../factories'

function toMap(notes: NoteBranch[]): Map<string, NoteBranch> {
  const map = new Map<string, NoteBranch>()
  for (const n of notes) map.set(n.id, n)
  return map
}

// Re-export the production helper with a shorter name for test readability.
const childrenByParent = indexChildrenByParent

describe('rebuildAllNotes', () => {
  it('single root with no children returns as-is', () => {
    const root = note({ id: 'r1', content: 'Hello' })
    const result = rebuildAllNotes(toMap([root]))
    expect(result.notes).toHaveLength(1)
    expect(result.notes[0]).toBe(root)
    expect(result.notesNeedingFix.size).toBe(0)
  })

  it('root with descendants reconstructs content from tree', () => {
    const root = note({ id: 'r1', content: 'Title', children: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'Line one', parentId: 'r1', rootId: 'r1' })
    const c2 = note({ id: 'c2', content: 'Line two', parentId: 'r1', rootId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.content).toBe('Title\nLine one\nLine two')
    expect(result.notesNeedingFix.size).toBe(0)
  })

  it('orphan refs in children dropped and mark needsFix', () => {
    const root = note({ id: 'r1', content: 'Root', children: ['c1', 'c2', 'c3'] })
    const c2 = note({ id: 'c2', content: 'Only child', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c2]))
    expect(result.notes[0]!.content).toBe('Root\nOnly child')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('stray child linked via parentId appended at end and marks needsFix', () => {
    const root = note({ id: 'r1', content: 'Root', children: ['c1'] })
    const c1 = note({ id: 'c1', content: 'Known', parentId: 'r1' })
    const c2 = note({ id: 'c2', content: 'Stray', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.content).toBe('Root\nKnown\nStray')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('all declared refs orphaned but strays present reconstructs from strays', () => {
    const root = note({ id: 'r1', content: 'Alarms', children: ['orphan1', 'orphan2'] })
    const real1 = note({ id: 'real1', content: 'Real 1', parentId: 'r1' })
    const real2 = note({ id: 'real2', content: 'Real 2', parentId: 'r1' })
    const result = rebuildAllNotes(toMap([root, real1, real2]))
    expect(result.notes[0]!.content).toBe('Alarms\nReal 1\nReal 2')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('deleted child dropped and marks needsFix', () => {
    const root = note({ id: 'r1', content: 'Root', children: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'Live', parentId: 'r1' })
    const c2 = note({ id: 'c2', content: 'Deleted', parentId: 'r1', state: 'deleted' })
    const result = rebuildAllNotes(toMap([root, c1, c2]))
    expect(result.notes[0]!.content).toBe('Root\nLive')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('cut-delete child dropped and marks needsFix', () => {
    // cut-delete docs are parked awaiting paste; they must be filtered out of
    // reconstructed trees the same way soft-deleted docs are. The doc is still
    // in Firestore and may be reclaimed by a later paste, but until then the
    // parent should render as if the line is gone.
    const root = note({ id: 'r1', content: 'Root', children: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'Live', parentId: 'r1' })
    const cutChild = note({ id: 'c2', content: 'Parked for paste', parentId: 'r1', state: 'cut-delete' })
    const result = rebuildAllNotes(toMap([root, c1, cutChild]))
    expect(result.notes[0]!.content).toBe('Root\nLive')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('child with mismatched parentId dropped from ref list', () => {
    const root = note({ id: 'r1', content: 'Root', children: ['c1'] })
    const c1 = note({ id: 'c1', content: 'Not mine', parentId: 'someone-else' })
    const result = rebuildAllNotes(toMap([root, c1]))
    expect(result.notes[0]!.content).toBe('Root')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('nested strays render at correct depth', () => {
    const root = note({ id: 'r1', content: 'Root', children: ['c1'] })
    const c1 = note({ id: 'c1', content: 'Known', parentId: 'r1' })
    const grandchild = note({ id: 'gc1', content: 'Stray gc', parentId: 'c1' })
    const result = rebuildAllNotes(toMap([root, c1, grandchild]))
    expect(result.notes[0]!.content).toBe('Root\nKnown\n\tStray gc')
    expect([...result.notesNeedingFix]).toEqual(['r1'])
  })

  it('multiple roots are each reconstructed independently', () => {
    const root1 = note({ id: 'r1', content: 'First' })
    const root2 = note({ id: 'r2', content: 'Second', children: ['c1'] })
    const child = note({ id: 'c1', content: 'Child', parentId: 'r2' })
    const result = rebuildAllNotes(toMap([root1, root2, child]))
    expect(result.notes.find(n => n.id === 'r1')!.content).toBe('First')
    expect(result.notes.find(n => n.id === 'r2')!.content).toBe('Second\nChild')
  })

  it('orphaned child (rootId points to non-existent root) is excluded from top-level', () => {
    const orphan = note({ id: 'o1', content: 'Orphan', parentId: 'missing', rootId: 'missing' })
    const result = rebuildAllNotes(toMap([orphan]))
    expect(result.notes).toHaveLength(0)
  })

  it('deleted root still returned as top-level', () => {
    const root = note({ id: 'r1', content: 'Deleted root', state: 'deleted' })
    const result = rebuildAllNotes(toMap([root]))
    expect(result.notes).toHaveLength(1)
  })
})

describe('rebuildAffectedNotes', () => {
  it('single root changed', () => {
    const existing = [note({ id: 'a', content: 'Old' }), note({ id: 'b', content: 'Beta' })]
    const rawNotes = toMap([note({ id: 'a', content: 'New' }), note({ id: 'b', content: 'Beta' })])
    const result = rebuildAffectedNotes(existing, new Set(['a']), rawNotes)
    expect(result.notes.find(n => n.id === 'a')!.content).toBe('New')
  })

  it('root deleted (removed from rawNotes)', () => {
    const existing = [note({ id: 'a' }), note({ id: 'b' })]
    const rawNotes = toMap([note({ id: 'b' })])
    const result = rebuildAffectedNotes(existing, new Set(['a']), rawNotes)
    expect(result.notes).toHaveLength(1)
    expect(result.notes[0]!.id).toBe('b')
  })

  it('new root added', () => {
    const existing = [note({ id: 'a' })]
    const rawNotes = toMap([note({ id: 'a' }), note({ id: 'b', content: 'new' })])
    const result = rebuildAffectedNotes(existing, new Set(['b']), rawNotes)
    expect(result.notes).toHaveLength(2)
  })

  it('unchanged roots preserved by reference', () => {
    const rootA = note({ id: 'a' })
    const rootB = note({ id: 'b' })
    const existing = [rootA, rootB]
    const rawNotes = toMap([note({ id: 'a', content: 'changed' }), rootB])
    const result = rebuildAffectedNotes(existing, new Set(['a']), rawNotes)
    expect(result.notes[1]).toBe(rootB)
  })

  it('returns same reference when no changes', () => {
    const rootA = note({ id: 'a' })
    const existing = [rootA]
    const rawNotes = toMap([note({ id: 'a' })])
    const result = rebuildAffectedNotes(existing, new Set(['x']), rawNotes)
    expect(result.notes).toBe(existing)
  })

  it('fix applied marks notesNeedingFix', () => {
    const existing = [note({ id: 'r', content: 'Old' })]
    const rawNotes = toMap([note({ id: 'r', content: 'New', children: ['orphan'] })])
    const result = rebuildAffectedNotes(existing, new Set(['r']), rawNotes)
    expect([...result.notesNeedingFix]).toEqual(['r'])
  })
})

describe('reconstructNoteContent', () => {
  it('no children or refs returns same instance', () => {
    const n = note({ id: 'a', content: 'Plain' })
    const raw = toMap([n])
    const [result, fixed] = reconstructNoteContent(n, raw, childrenByParent(raw))
    expect(result).toBe(n)
    expect(fixed).toBe(false)
  })

  it('declared children in order', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'A', parentId: 'r' })
    const c2 = note({ id: 'c2', content: 'B', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [result, fixed] = reconstructNoteContent(root, raw, childrenByParent(raw))
    expect(result.content).toBe('Root\nA\nB')
    expect(fixed).toBe(false)
  })

  it('legacy "" in children is dropped as an orphan (post-migration)', () => {
    // Pre-migration, "" was a spacer sentinel. Post-migration, all empty
    // lines are real docs — an "" entry is data corruption that the orphan-
    // drop path catches and flags via `fixed = true`.
    const root = note({ id: 'r', content: 'Root', children: ['c1', '', 'c2'] })
    const c1 = note({ id: 'c1', content: 'A', parentId: 'r' })
    const c2 = note({ id: 'c2', content: 'B', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [result, fixed] = reconstructNoteContent(root, raw, childrenByParent(raw))
    expect(result.content).toBe('Root\nA\nB')
    expect(fixed).toBe(true)
  })

  it('orphan ref dropped sets fixed true', () => {
    const root = note({ id: 'r', content: 'Root', children: ['missing'] })
    const raw = toMap([root])
    const [, fixed] = reconstructNoteContent(root, raw, childrenByParent(raw))
    expect(fixed).toBe(true)
  })

  it('stray child appended sets fixed true', () => {
    const root = note({ id: 'r', content: 'Root' })
    const stray = note({ id: 's', content: 'Stray', parentId: 'r' })
    const raw = toMap([root, stray])
    const [result, fixed] = reconstructNoteContent(root, raw, childrenByParent(raw))
    expect(result.content).toBe('Root\nStray')
    expect(fixed).toBe(true)
  })

  it('preserves non-content fields', () => {
    const root = note({
      id: 'r',
      content: 'Root',
      children: ['c1'],
      tags: ['important'],
      state: 'active',
      path: 'my-note',
    })
    const c1 = note({ id: 'c1', content: 'Child', parentId: 'r' })
    const raw = toMap([root, c1])
    const [result] = reconstructNoteContent(root, raw, childrenByParent(raw))
    expect(result.tags).toEqual(['important'])
    expect(result.state).toBe('active')
    expect(result.path).toBe('my-note')
  })
})

describe('reconstructNoteLines', () => {
  it('returns per-line NoteLines with branchIds', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'First', parentId: 'r' })
    const c2 = note({ id: 'c2', content: 'Second', parentId: 'r' })
    const raw = toMap([root, c1, c2])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines).toEqual([
      { content: 'Root', noteId: 'r' },
      { content: 'First', noteId: 'c1' },
      { content: 'Second', noteId: 'c2' },
    ])
    expect(fixed).toBe(false)
  })

  it('drops declared child whose doc is missing from rawNotes (partial-sync window)', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'new_child', 'c2'] })
    const c1 = note({ id: 'c1', content: 'First', parentId: 'r' })
    const c2 = note({ id: 'c2', content: 'Second', parentId: 'r' })
    // new_child absent from raw map
    const raw = toMap([root, c1, c2])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'First', 'Second'])
    expect(fixed).toBe(true)
  })

  it('appends stray (parentId but not in children) at end', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1'] })
    const c1 = note({ id: 'c1', content: 'Known', parentId: 'r' })
    const stray = note({ id: 's', content: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Known', 'Stray'])
    expect(lines.map(l => l.noteId)).toEqual(['r', 'c1', 's'])
    expect(fixed).toBe(true)
  })

  it('matches reconstructNoteContent output line-by-line (drift guard)', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'missing_c', 'c2'] })
    const c1 = note({ id: 'c1', content: 'First', children: ['gc1'], parentId: 'r' })
    const c2 = note({ id: 'c2', content: 'Second', parentId: 'r' })
    const gc1 = note({ id: 'gc1', content: 'GC', parentId: 'c1' })
    const stray = note({ id: 's', content: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, c2, gc1, stray])
    const cbp = childrenByParent(raw)

    const [lines, linesFixed] = reconstructNoteLines(root, raw, cbp)
    const [reconstructed, contentFixed] = reconstructNoteContent(root, raw, cbp)

    expect(lines.map(l => l.content).join('\n')).toBe(reconstructed.content)
    expect(linesFixed).toBe(contentFixed)
  })

  it('duplicate children ref placed once and flagged', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'c1'] })
    const c1 = note({ id: 'c1', content: 'Once', parentId: 'r' })
    const raw = toMap([root, c1])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Once'])
    expect(fixed).toBe(true)
  })

  it('cycle via children does not loop', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1'] })
    const c1 = note({ id: 'c1', content: 'First', children: ['r'], parentId: 'r' })
    const raw = toMap([root, c1])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'First'])
    expect(fixed).toBe(true)
  })

  it('orphan ref and stray child in same walk both applied', () => {
    const root = note({ id: 'r', content: 'Root', children: ['c1', 'missing'] })
    const c1 = note({ id: 'c1', content: 'Declared', parentId: 'r' })
    const stray = note({ id: 's', content: 'Stray', parentId: 'r' })
    const raw = toMap([root, c1, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'Declared', 'Stray'])
    expect(fixed).toBe(true)
  })

  it('deeply nested stray renders at correct depth', () => {
    const root = note({ id: 'r', content: 'Root', children: ['a'] })
    const a = note({ id: 'a', content: 'A', children: ['b'], parentId: 'r' })
    const b = note({ id: 'b', content: 'B', children: ['c'], parentId: 'a' })
    const c = note({ id: 'c', content: 'C', parentId: 'b' })
    const stray = note({ id: 's', content: 'Stray', parentId: 'c' })
    const raw = toMap([root, a, b, c, stray])
    const [lines, fixed] = reconstructNoteLines(root, raw, childrenByParent(raw))
    expect(lines.map(l => l.content)).toEqual(['Root', 'A', '\tB', '\t\tC', '\t\t\tStray'])
    expect(fixed).toBe(true)
  })
})
