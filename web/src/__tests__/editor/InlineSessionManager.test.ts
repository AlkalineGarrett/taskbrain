import { describe, it, expect, beforeEach } from 'vitest'
import { InlineSessionManager } from '../../editor/InlineSessionManager'
import { noteStore } from '../../data/NoteStore'
import { note } from '../factories'

/**
 * Regression tests for the 581c5a1 content-drop bug.
 *
 * The bug: `InlineSessionManager.syncExternalChanges` removed its
 * caller-supplied `newContent` parameter and read
 * `noteStore.getRawNoteById(id).content` (the Firestore-stored
 * first-line-only field) instead, comparing that against
 * `session.getOriginalContent()` (full joined-lines content). Two
 * problems compounded:
 *
 *   1. SHAPE asymmetry — first-line-only on one side, full multi-line on
 *      the other. Always unequal for any multi-line note. Reload runs
 *      unconditionally every time the effect fires for a multi-line note.
 *
 *   2. STALENESS — raw notes do NOT reflect optimistic updates from
 *      `NoteStore.updateContentIfChanged` (that only mutates the
 *      reconstructed list). So even with a same-shape rawNotes-derived
 *      comparison, the post-save optimistic state isn't visible: the
 *      reload would fire after every save, overwriting the editor with
 *      pre-optimistic-update content.
 *
 * The fix re-introduces the `newContent: string` parameter, sourced by
 * the caller from `note.content` of the directive evaluation
 * (reconstructed list, reflects optimistic updates). These tests pin
 * that contract.
 *
 * Root-cause invariant tests for the content-shape asymmetry live in
 * `NoteStore.test.ts` (`getRawNoteById.content` vs `getNoteById.content`).
 */
describe('InlineSessionManager — 581c5a1 content-drop regression', () => {
  beforeEach(() => {
    noteStore.detach()
  })

  function seedMultiLineNote(noteId: string) {
    const parent = note({ id: noteId, content: 'First line only', containedNotes: ['c1', 'c2'] })
    const c1 = note({ id: 'c1', content: 'second line', parentNoteId: noteId, rootNoteId: noteId })
    const c2 = note({ id: 'c2', content: 'third line', parentNoteId: noteId, rootNoteId: noteId })
    noteStore.applyDeltaForTest([parent, c1, c2])
  }

  /** The content shape the caller is required to pass in: full joined lines. */
  function joinedContent(noteId: string): string {
    return noteStore.getNoteLinesById(noteId)!.map(l => l.content).join('\n')
  }

  it('session created via ensureSessions is not dirty for a multi-line note', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', content: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!
    expect(session.isDirty).toBe(false)
  })

  it('syncExternalChanges is a no-op when newContent matches session content', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const fullContent = joinedContent('n1')
    const noteForView = note({ id: 'n1', content: fullContent })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!
    const editorTextBefore = session.editorState.text

    manager.syncExternalChanges('n1', fullContent, false)

    expect(session.isDirty).toBe(false)
    expect(session.editorState.text).toBe(editorTextBefore)
  })

  it('syncExternalChanges reloads when newContent differs from session content', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', content: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!

    // External change: a new child arrives in NoteStore. The directive
    // re-evaluates and produces an updated note.content reflecting the
    // new tree.
    const parentUpdated = note({
      id: 'n1', content: 'First line only',
      containedNotes: ['c1', 'c2', 'c3'],
    })
    const c3 = note({ id: 'c3', content: 'fourth line', parentNoteId: 'n1', rootNoteId: 'n1' })
    noteStore.applyDeltaForTest([parentUpdated, c3])
    const newDirectiveContent = joinedContent('n1')

    manager.syncExternalChanges('n1', newDirectiveContent, false)

    expect(session.isDirty).toBe(false)
    expect(session.editorState.text).toBe(newDirectiveContent)
  })

  it('syncExternalChanges skips when save is in flight (mid-batch echo guard)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', content: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!
    const editorTextBefore = session.editorState.text

    // External change AND save in flight — should NOT reload yet.
    const parentUpdated = note({
      id: 'n1', content: 'First line only',
      containedNotes: ['c1', 'c2', 'c3'],
    })
    const c3 = note({ id: 'c3', content: 'fourth line', parentNoteId: 'n1', rootNoteId: 'n1' })
    noteStore.applyDeltaForTest([parentUpdated, c3])

    manager.syncExternalChanges('n1', joinedContent('n1'), true)  // isSaveInFlight=true

    expect(session.editorState.text).toBe(editorTextBefore)
  })

  it('syncExternalChanges skips when session is dirty (user has unsaved edits)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', content: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!

    // User types — session becomes dirty.
    session.editorState.lines[1]!.updateFull('user edit', 9)
    expect(session.isDirty).toBe(true)

    // External change arrives.
    const c3 = note({ id: 'c3', content: 'extra', parentNoteId: 'n1', rootNoteId: 'n1' })
    const parentUpdated = note({
      id: 'n1', content: 'First line only',
      containedNotes: ['c1', 'c2', 'c3'],
    })
    noteStore.applyDeltaForTest([parentUpdated, c3])

    manager.syncExternalChanges('n1', joinedContent('n1'), false)

    expect(session.editorState.lines[1]!.text).toBe('user edit')
    expect(session.isDirty).toBe(true)
  })

  // Key regression test: simulate the exact sequence from the bug report.
  // Optimistic update writes to the reconstructed list (the directive's
  // source). markSaved sets originalContent = editorState.text. Then the
  // directive re-evaluation fires syncExternalChanges with note.content
  // sourced from the reconstructed list. Both ends of the equality match;
  // no reload; user's edit preserved.
  it('post-save: optimistic update + markSaved + directive re-eval is a no-op (regression: 581c5a1)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', content: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNoteLinesById(id)!)
    const session = manager.getSession('n1')!

    // User edits line 1.
    session.editorState.lines[1]!.updateFull('user edit', 9)
    const editorTextWithEdit = session.editorState.text

    // Simulate saveAll's optimistic NoteStore update (updateContentIfChanged
    // on the reconstructed list — NOT on rawNotes).
    noteStore.updateContentIfChanged('n1', editorTextWithEdit)
    // Then save success → markSaved.
    session.markSaved()
    expect(session.isDirty).toBe(false)

    // Directive re-evaluates after save. The caller passes the directive's
    // reconstructed note.content as newContent — equal to session.originalContent.
    const newContentFromDirective = noteStore.getNoteById('n1')!.content
    expect(newContentFromDirective).toBe(editorTextWithEdit)
    manager.syncExternalChanges('n1', newContentFromDirective, false)

    // No reload — user's edit preserved.
    expect(session.editorState.text).toBe(editorTextWithEdit)
    expect(session.isDirty).toBe(false)
  })
})
