import { describe, it, expect, beforeEach } from 'vitest'
import { InlineEditSession } from '../../editor/InlineEditSession'
import { structuralIndentLevels } from '../../editor/deriveParentBranchIds'
import { noteStore } from '../../data/NoteStore'
import { branch } from '../factories'

/**
 * Regression: an embedded (inline) editor session must render outline depth the
 * SAME way as the main editor — via the structural `parentBranchId` chain on
 * tab-free text — not from leading tab characters left in the content.
 *
 * The bug: `InlineEditSession`'s constructor hand-rolled `{ text: l.content }`,
 * bypassing `toEditorLines`. Reconstruction re-prefixes depth tabs into
 * `NoteLine.content` (for the joined `Note.text`), so the embedded editor kept
 * those tabs AND dropped `parentBranchId`. A grandchild then drew indentation
 * from a visible tab character (tab-width) while its structural indent was 0 —
 * so embedded notes indented FURTHER than the main editor for the same depth.
 *
 * Tabs only appear at grandchild depth (a direct child of the root is a
 * top-level line = indent 0), so the fixture needs three levels to expose it.
 */
describe('InlineEditSession — embedded indent parity (tab-free + structural parentBranchId)', () => {
  beforeEach(() => {
    noteStore.detach()
  })

  function seedThreeLevelNote() {
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1'] }),
      branch({ id: 'c1', selfLine: 'child', parentId: 'n1', rootId: 'n1', children: ['g1'] }),
      branch({ id: 'g1', selfLine: 'grandchild', parentId: 'c1', rootId: 'n1' }),
    ])
  }

  it('grandchild line is tab-free with a structural parentBranchId, not a tab prefix', () => {
    seedThreeLevelNote()
    const note = noteStore.getNote('n1')!
    // Sanity: reconstruction DOES put a depth tab on the grandchild's content.
    expect(note.text).toBe('root\nchild\n\tgrandchild')

    const session = new InlineEditSession('n1', note.lines!)
    const lines = session.editorState.lines

    // The editor text is tab-free — depth lives in the pointer, not the text.
    expect(lines.map((l) => l.text)).toEqual(['root', 'child', 'grandchild'])
    // parentBranchId chain is carried through (structural depth).
    expect(lines[0]!.parentBranchId).toBeNull()
    expect(lines[1]!.parentBranchId).toBe('n1')
    expect(lines[2]!.parentBranchId).toBe('c1')
    // Structural indent matches the main editor: root/top-level = 0, grandchild = 1.
    expect(structuralIndentLevels(lines)).toEqual([0, 0, 1])
    // Baseline is the tab-free editor shape, so the session isn't spuriously dirty.
    expect(session.isDirty).toBe(false)
  })

  it('a structural indent (no text change) marks the session dirty', () => {
    // Root with two top-level siblings (depth-1 = indent 0, so no tabs).
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1', 'c2'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c2', selfLine: 'second', parentId: 'n1', rootId: 'n1' }),
    ])
    const session = new InlineEditSession('n1', noteStore.getNote('n1')!.lines!)
    expect(session.isDirty).toBe(false)

    // Indent c2 under c1 — the flip makes this change parentBranchId only,
    // leaving the text identical.
    session.editorState.focusedLineIndex = 2
    session.controller.indent()
    expect(session.getText()).toBe('root\nfirst\nsecond') // text unchanged

    // The structure changed, so the session MUST be dirty. If isDirty only
    // compared text it would stay false — the edit would be undoable but never
    // saved (silent data loss on note-switch/unload).
    expect(session.isDirty).toBe(true)
  })

  it('an embedded indent carries the reparent into the save payload (getTrackedLines)', () => {
    // This is what actually persists (and thus propagates cross-platform): the
    // tracked lines fed to saveNote must carry the new structural parentIndex,
    // not the old one.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1', 'c2'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c2', selfLine: 'second', parentId: 'n1', rootId: 'n1' }),
    ])
    const session = new InlineEditSession('n1', noteStore.getNote('n1')!.lines!)

    // Before: c2 (index 2) is a child of the root (index 0).
    expect(session.getTrackedLines()[2]!.parentIndex).toBe(0)

    session.editorState.focusedLineIndex = 2
    session.controller.indent()

    // After: c2 is a child of c1 (index 1). planSave writes c2.parentId = c1
    // and moves it in the children lists — the change that must propagate.
    const tracked = session.getTrackedLines()
    expect(tracked[1]!.parentIndex).toBe(0) // c1 still under root
    expect(tracked[2]!.parentIndex).toBe(1) // c2 now under c1
  })
})
