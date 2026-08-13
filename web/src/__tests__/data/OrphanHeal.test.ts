import { describe, it, expect } from 'vitest'
import { editorOwnsOrphan } from '../../data/OrphanHeal'

describe('editorOwnsOrphan', () => {
  const store = (branches: Record<string, { parentId: string | null; children: string[] }>) =>
    (id: string) => branches[id]

  it('true when an editor line is a stray (parent exists but children omits it)', () => {
    // note_1.children = [a1, b1, y1] — x1 clobbered out but x1.parentId = note_1.
    const getBranch = store({
      note_1: { parentId: null, children: ['a1', 'b1', 'y1'] },
      a1: { parentId: 'note_1', children: [] },
      b1: { parentId: 'note_1', children: [] },
      x1: { parentId: 'note_1', children: [] }, // stray
    })
    // Originator editor holds X in position.
    expect(editorOwnsOrphan(['note_1', 'a1', 'x1', 'b1'], getBranch)).toBe(true)
  })

  it('false for the peer that never had the stray line', () => {
    const getBranch = store({
      note_1: { parentId: null, children: ['a1', 'b1', 'y1'] },
      a1: { parentId: 'note_1', children: [] },
      b1: { parentId: 'note_1', children: [] },
      y1: { parentId: 'note_1', children: [] },
    })
    // Peer editor is [Root, A, B, Y] — all its lines are in note_1.children.
    expect(editorOwnsOrphan(['note_1', 'a1', 'b1', 'y1'], getBranch)).toBe(false)
  })

  it('false for a clean tree (every line listed by its parent)', () => {
    const getBranch = store({
      note_1: { parentId: null, children: ['a1'] },
      a1: { parentId: 'note_1', children: ['g1'] },
      g1: { parentId: 'a1', children: [] },
    })
    expect(editorOwnsOrphan(['note_1', 'a1', 'g1'], getBranch)).toBe(false)
  })

  it('ignores the root line and unsaved lines (not in the store)', () => {
    const getBranch = store({ note_1: { parentId: null, children: [] } })
    expect(editorOwnsOrphan(['note_1', 'unsavedLineId0000000'], getBranch)).toBe(false)
  })

  it('detects a deep stray (grandchild dropped from its parent)', () => {
    const getBranch = store({
      note_1: { parentId: null, children: ['a1'] },
      a1: { parentId: 'note_1', children: ['g2'] }, // g1 clobbered out of a1.children
      g1: { parentId: 'a1', children: [] }, // stray under a1
      g2: { parentId: 'a1', children: [] },
    })
    expect(editorOwnsOrphan(['note_1', 'a1', 'g1', 'g2'], getBranch)).toBe(true)
  })
})
