import { describe, expect, it } from 'vitest'
import { note as makeNote } from '../factories'
import {
  InvalidNavigationTargetError,
  resolveNavigationTarget,
} from '@/data/NavigationTarget'
import { NoteState } from '@/data/NoteState'

function lookupOf(...notes: Array<ReturnType<typeof makeNote>>): (id: string) => ReturnType<typeof makeNote> | undefined {
  const map = new Map(notes.map((n) => [n.id, n]))
  return (id) => map.get(id)
}

describe('resolveNavigationTarget', () => {
  it('returns target as its own root for a top-level note', () => {
    const root = makeNote({ id: 'root', rootNoteId: null })
    const target = resolveNavigationTarget('root', lookupOf(root))
    expect(target).toEqual({ rootId: 'root', targetId: 'root' })
  })

  it('returns descendant + its root', () => {
    const root = makeNote({ id: 'root' })
    const child = makeNote({ id: 'child', rootNoteId: 'root' })
    const target = resolveNavigationTarget('child', lookupOf(root, child))
    expect(target).toEqual({ rootId: 'root', targetId: 'child' })
  })

  it('returns deep descendant + its root (rootNoteId points all the way up)', () => {
    const root = makeNote({ id: 'root' })
    const grandchild = makeNote({ id: 'gc', rootNoteId: 'root' })
    const target = resolveNavigationTarget('gc', lookupOf(root, grandchild))
    expect(target).toEqual({ rootId: 'root', targetId: 'gc' })
  })

  it('raises when target id is unresolvable', () => {
    expect(() => resolveNavigationTarget('missing', lookupOf())).toThrow(InvalidNavigationTargetError)
    try {
      resolveNavigationTarget('missing', lookupOf())
    } catch (e) {
      expect((e as InvalidNavigationTargetError).noteId).toBe('missing')
      expect((e as Error).message).toContain('Invalid note reference')
    }
  })

  it('raises when target is soft-deleted', () => {
    const deleted = makeNote({ id: 'd', state: NoteState.DELETED })
    expect(() => resolveNavigationTarget('d', lookupOf(deleted))).toThrow(/deleted note/)
  })

  it('raises when the descendants root is missing', () => {
    const child = makeNote({ id: 'child', rootNoteId: 'ghost' })
    expect(() => resolveNavigationTarget('child', lookupOf(child))).toThrow(/Reference root missing/)
  })

  it('raises when the descendants root is soft-deleted', () => {
    const ghostRoot = makeNote({ id: 'ghost', state: NoteState.DELETED })
    const child = makeNote({ id: 'child', rootNoteId: 'ghost' })
    expect(() => resolveNavigationTarget('child', lookupOf(ghostRoot, child))).toThrow(/Reference root deleted/)
  })

  it('treats cut-delete state as not live', () => {
    const cut = makeNote({ id: 'cut', state: NoteState.CUT_DELETE })
    expect(() => resolveNavigationTarget('cut', lookupOf(cut))).toThrow(/deleted note/)
  })
})
