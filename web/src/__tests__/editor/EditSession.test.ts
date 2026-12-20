import { describe, it, expect, beforeEach } from 'vitest'
import { EditSession } from '../../editor/EditSession'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { UndoManager } from '../../editor/UndoManager'
import { toEditorLines } from '../../data/Note'
import { noteStore } from '../../data/NoteStore'
import { branch } from '../factories'

/**
 * The shared session core the MAIN editor uses directly. The
 * inline-session tests exercise the same base via `InlineEditSession`; these pin
 * the base contract and the two members only the main editor uses — the instant
 * tab-switch cache's `snapshotBaseline` / `adoptBaseline` round-trip.
 */
describe('EditSession — shared main/inline session core', () => {
  beforeEach(() => {
    noteStore.clearAccount()
  })

  function seedFlatNote() {
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1', 'c2'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c2', selfLine: 'second', parentId: 'n1', rootId: 'n1' }),
    ])
  }

  function buildSession(): EditSession {
    const editorState = new EditorState()
    editorState.initFromNoteLines(toEditorLines(noteStore.getNote('n1')!.lines!))
    const controller = new EditorController(editorState, new UndoManager())
    return new EditSession('n1', editorState, controller)
  }

  it('a fresh load is not dirty; a text edit makes it dirty; markSaved clears it', () => {
    seedFlatNote()
    const session = buildSession()
    expect(session.isDirty).toBe(false)

    const secondId = session.editorState.lines[2]!.effectiveId
    session.controller.updateLineContent(secondId, 'second-edited', 'second-edited'.length)
    expect(session.getText()).toBe('root\nfirst\nsecond-edited')
    expect(session.isDirty).toBe(true)

    session.markSaved()
    expect(session.isDirty).toBe(false)
  })

  it('a structural-only edit (indent, no text change) marks it dirty', () => {
    seedFlatNote()
    const session = buildSession()

    session.editorState.focusedLineIndex = 2
    session.controller.indent()
    expect(session.getText()).toBe('root\nfirst\nsecond') // text unchanged
    expect(session.isDirty).toBe(true) // parentBranchId changed
  })

  it('editing back to the original content flips dirty false (baseline comparison, not a flag)', () => {
    seedFlatNote()
    const session = buildSession()
    const secondId = session.editorState.lines[2]!.effectiveId

    session.controller.updateLineContent(secondId, 'second-edited', 'second-edited'.length)
    expect(session.isDirty).toBe(true)

    // Restore the original text — an eager flag would stay dirty; the baseline
    // comparison correctly returns to clean.
    const stillSecondId = session.editorState.lines[2]!.effectiveId
    session.controller.updateLineContent(stillSecondId, 'second', 'second'.length)
    expect(session.getText()).toBe('root\nfirst\nsecond')
    expect(session.isDirty).toBe(false)
  })

  it('snapshotBaseline + adoptBaseline round-trips an unsaved delta across a tab switch', () => {
    seedFlatNote()
    const session1 = buildSession()

    // Edit, then capture the CLEAN baseline (snapshotBaseline returns the saved
    // baseline, not the current content) — this is what the switch-away cache
    // stores alongside the dirty editor lines.
    const secondId = session1.editorState.lines[2]!.effectiveId
    session1.controller.updateLineContent(secondId, 'second-edited', 'second-edited'.length)
    const snapshot = session1.snapshotBaseline()
    expect(snapshot.savedBaseline).toBe('root\nfirst\nsecond')

    // Switch-back: a new session over the restored (already-dirty) editor state
    // captures the dirty content as its baseline, so it would look clean...
    const session2 = new EditSession('n1', session1.editorState, session1.controller)
    expect(session2.isDirty).toBe(false)

    // ...until it re-adopts the carried clean baseline — then the unsaved delta
    // reads as dirty again.
    session2.adoptBaseline(snapshot)
    expect(session2.isDirty).toBe(true)
  })

  it('reloadFrom re-anchors the baseline to the external state and clears dirty', () => {
    seedFlatNote()
    const session = buildSession()
    const secondId = session.editorState.lines[2]!.effectiveId
    session.controller.updateLineContent(secondId, 'local-edit', 'local-edit'.length)
    expect(session.isDirty).toBe(true)

    // A remote change replaced 'second' with 'remote-second'. reloadFrom re-inits
    // the editor from the authoritative lines and re-anchors the baseline, so the
    // session is no longer dirty (the local edit is superseded).
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1', 'c2'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c2', selfLine: 'remote-second', parentId: 'n1', rootId: 'n1' }),
    ])
    session.reloadFrom(noteStore.getNote('n1')!.lines!)
    expect(session.getText()).toBe('root\nfirst\nremote-second')
    expect(session.isDirty).toBe(false)
  })

  // A save captures what it persists before its await; edits made while it is in flight must
  // stay dirty (they were not saved), and the saved-line record must be the saved text.
  it('edits made while a save is in flight stay dirty', () => {
    seedFlatNote()
    const session = buildSession()
    session.controller.updateLineContent('c2', 'saved', 5)
    const snapshot = session.beginSave()
    session.controller.updateLineContent('c2', 'typed during save', 17)
    session.editorState.focusedLineIndex = 2
    session.controller.indent()
    session.markSaved(snapshot)
    expect(session.isDirty).toBe(true)
    expect(session.editorState.savedAttentionTexts.get('c2')).toBe('saved')
  })

})
