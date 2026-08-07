import { describe, it, expect } from 'vitest'
import type { NoteLine } from '@/data/Note'
import { extractSubtree } from '@/data/Note'
import { note as makeNote } from '../factories'

// A root note "Work" with a sub-note "ProjX" (a child branch) that itself has
// two task children, plus an unrelated sibling task "Solo".
//   Work            (w1,   root)
//   ☐ ProjX         (projx child of w1)      → 0 tabs (direct child)
//     ☐ Task1       (task1 child of projx)   → 1 tab
//       ☐ Task1a    (task1a child of task1)  → 2 tabs
//     ☐ Task2       (task2 child of projx)   → 1 tab
//   ☐ Solo          (solo  child of w1)      → 0 tabs
const lines: NoteLine[] = [
  { content: 'Work', branchId: 'w1', parentBranchId: null },
  { content: '☐ ProjX', branchId: 'projx', parentBranchId: 'w1' },
  { content: '\t☐ Task1', branchId: 'task1', parentBranchId: 'projx' },
  { content: '\t\t☐ Task1a', branchId: 'task1a', parentBranchId: 'task1' },
  { content: '\t☐ Task2', branchId: 'task2', parentBranchId: 'projx' },
  { content: '☐ Solo', branchId: 'solo', parentBranchId: 'w1' },
]

const work = makeNote({
  id: 'w1',
  userId: 'u',
  path: 'work',
  rootId: 'w1',
  text: lines.map((l) => l.content).join('\n'),
  lines,
})

describe('extractSubtree', () => {
  it('projects a child subtree re-rooted and re-tabbed to depth 0', () => {
    const sub = extractSubtree(work, 'projx')!
    expect(sub).not.toBeNull()
    expect(sub.id).toBe('projx')
    // ProjX becomes the title (0 tabs); its children lose one tab each; the
    // grandchild Task1a keeps exactly one tab. Sibling "Solo" is excluded.
    expect(sub.text).toBe('☐ ProjX\n☐ Task1\n\t☐ Task1a\n☐ Task2')
    expect(sub.lines!.map((l) => l.branchId)).toEqual(['projx', 'task1', 'task1a', 'task2'])
  })

  it('PRESERVES the real parent and root for save-back (does not reparent to a root)', () => {
    const sub = extractSubtree(work, 'projx')!
    expect(sub.parentId).toBe('w1') // ProjX's true parent in the full tree
    expect(sub.rootId).toBe('w1') // the original root, NOT projx
    // The projection re-roots only for editing: the top line reads as depth 0.
    expect(sub.lines![0]!.parentBranchId).toBeNull()
    // ...but descendants keep their in-subtree parent pointers.
    expect(sub.lines![1]!.parentBranchId).toBe('projx')
    expect(sub.lines![2]!.parentBranchId).toBe('task1')
  })

  it('returns the whole note re-rooted when the id is the root itself', () => {
    const sub = extractSubtree(work, 'w1')!
    expect(sub.id).toBe('w1')
    expect(sub.text).toBe(work.text) // identical tabs — nothing to re-root
    expect(sub.parentId).toBeNull()
  })

  it('returns null when the branch id is not a live line of the note', () => {
    expect(extractSubtree(work, 'nonexistent')).toBeNull()
  })

  it('projects a leaf branch as a single-line note', () => {
    const sub = extractSubtree(work, 'task2')!
    expect(sub.id).toBe('task2')
    expect(sub.text).toBe('☐ Task2')
    expect(sub.parentId).toBe('projx')
    expect(sub.rootId).toBe('w1')
  })
})
