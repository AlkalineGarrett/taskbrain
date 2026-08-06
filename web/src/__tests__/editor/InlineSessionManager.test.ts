import { describe, it, expect, beforeEach } from 'vitest'
import { InlineSessionManager } from '../../editor/InlineSessionManager'
import { noteStore } from '../../data/NoteStore'
import { isSentinelBranchId } from '../../data/BranchIdSentinel'
import { branch, note } from "../factories"

/**
 * Regression tests for the 581c5a1 content-drop bug.
 *
 * The bug: `InlineSessionManager.syncExternalChanges` removed its
 * caller-supplied `newContent` parameter and read
 * `noteStore.getBranch(id).content` (the Firestore-stored
 * first-line-only field) instead, comparing that against
 * `session.getSavedBaseline()` (full joined-lines content). Two
 * problems compounded:
 *
 *   1. SHAPE asymmetry — first-line-only on one side, full multi-line on
 *      the other. Always unequal for any multi-line note. Reload runs
 *      unconditionally every time the effect fires for a multi-line note.
 *
 *   2. STALENESS — raw notes do NOT reflect optimistic updates from
 *      `NoteStore.updateNoteText` (that only mutates the
 *      reconstructed list). So even with a same-shape branches-derived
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
 * `NoteStore.test.ts` (`getBranch.content` vs `getNote.content`).
 */
describe('InlineSessionManager — 581c5a1 content-drop regression', () => {
  beforeEach(() => {
    noteStore.detach()
  })

  function seedMultiLineNote(noteId: string) {
    const parent = branch({ id: noteId, selfLine: 'First line only', children: ['c1', 'c2'] })
    const c1 = branch({ id: 'c1', selfLine: 'second line', parentId: noteId, rootId: noteId })
    const c2 = branch({ id: 'c2', selfLine: 'third line', parentId: noteId, rootId: noteId })
    noteStore.applyDeltaForTest([parent, c1, c2])
  }

  /** The content shape the caller is required to pass in: full joined lines. */
  function joinedContent(noteId: string): string {
    return noteStore.getNote(noteId)!.text
  }

  it('session created via ensureSessions is not dirty for a multi-line note', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    expect(session.isDirty).toBe(false)
  })

  it('builds a hopper session over the FULL backing note, filtered to the visible lines', async () => {
    // Phase 7 Step 3 (SAFETY-CRITICAL): a hopper (synthesized) note gets an
    // EDITABLE session, but over the whole backing note — only the visible lines
    // (the synthesized subset's branchIds) are shown; the rest are hidden. So a
    // save writes the FULL note and can NEVER soft-delete the filtered-out
    // siblings.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a', 'b', 'c'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'b', selfLine: '☑ B', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c', selfLine: '☐ C', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    // The ViewVal's synthesized note: the SUBSET (label + unchecked A, C).
    const synthesized = note({
      id: 'n1',
      text: 'Tasks\n☐ A\n☐ C',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    // loadNote returns the FULL backing note.
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'a', 'c']))
    // The session holds ALL FOUR backing lines (not the 3-line subset).
    expect(session.editorState.lines.map((l) => l.branchIds[0])).toEqual(['n1', 'a', 'b', 'c'])
    // The checked, filtered-out sibling B (index 2) is hidden from display...
    expect(session.controller.hiddenIndices).toEqual(new Set([2]))
    // ...but is STILL in the save payload — so saving the hopper can't drop it.
    expect(session.getTrackedLines().map((l) => l.branchId)).toEqual(['n1', 'a', 'b', 'c'])
    expect(session.isDirty).toBe(false)
  })

  it('re-derives a hopper session after a backing change (check → next rises)', async () => {
    // Phase 7 Step 3b: initial hopper shows A + C (B is checked). After A is
    // checked (and saved), the re-derived synthesized note drops A; syncHopperFilter
    // reloads the full note + swaps the visible set so A hides and C stays.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a', 'b', 'c'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'b', selfLine: '☑ B', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c', selfLine: '☐ C', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    const synthesized = note({
      id: 'n1',
      text: 'Tasks\n☐ A\n☐ C',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    expect(session.controller.hiddenIndices).toEqual(new Set([2])) // B hidden

    // The user checked A and it saved: backing note now has A checked.
    noteStore.applyDeltaForTest([
      branch({ id: 'a', selfLine: '☑ A', parentId: 'n1', rootId: 'n1' }),
    ])
    // Directive re-evaluates → new synthesized note visible set is {n1, c}.
    manager.syncHopperFilter('n1', new Set(['n1', 'c']), false)

    // Full note still fully present; now A (1) and B (2) are hidden, C shows.
    expect(session.editorState.lines.map((l) => l.branchIds[0])).toEqual(['n1', 'a', 'b', 'c'])
    expect(session.hopperVisibleIds).toEqual(new Set(['n1', 'c']))
    expect(session.controller.hiddenIndices).toEqual(new Set([1, 2]))
    // Save payload still carries every line — no clobber.
    expect(session.getTrackedLines().map((l) => l.branchId)).toEqual(['n1', 'a', 'b', 'c'])
  })

  it('hopper boundary (3c): the label is fixed — no move can demote the title', async () => {
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a', 'c'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c', selfLine: '☐ C', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    const synthesized = note({
      id: 'n1', text: 'Tasks\n☐ A\n☐ C',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    expect(session.controller.protectTopLine).toBe(true)

    // Move-up of the first task (index 1) is BLOCKED — it would land at index 0
    // (above the label) and become the note's root on save.
    session.editorState.focusedLineIndex = 1
    expect(session.controller.getMoveUpState().isEnabled).toBe(false)
    expect(session.controller.moveUp()).toBe(false)
    expect(session.editorState.lines[0]!.branchIds[0]).toBe('n1') // label still on top

    // The label (index 0) can't be moved down either.
    session.editorState.focusedLineIndex = 0
    expect(session.controller.getMoveDownState().isEnabled).toBe(false)
    expect(session.controller.moveDown()).toBe(false)
    expect(session.editorState.lines[0]!.branchIds[0]).toBe('n1')

    // A move BETWEEN visible tasks (C up, past A but below the label) is allowed.
    session.editorState.focusedLineIndex = 2
    expect(session.controller.getMoveUpState().isEnabled).toBe(true)
  })

  it('a line inserted in the hopper stays visible until save (3d insert-after)', async () => {
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    const synthesized = note({
      id: 'n1', text: 'Tasks\n☐ A',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!

    // Press Enter at the end of task A → a new (sentinel) line after it.
    const aId = session.editorState.lines[1]!.effectiveId
    session.editorState.focusedLineIndex = 1
    session.editorState.lines[1]!.cursorPosition = session.editorState.lines[1]!.text.length
    session.controller.splitLine(aId)
    session.updateHiddenIndices()

    // The new line is a sentinel and is NOT hidden — without the insert-after fix
    // the filter (visible-ids-only) would hide it and it would vanish as you type.
    const newLine = session.editorState.lines[2]!
    expect(isSentinelBranchId(newLine.branchIds[0]!)).toBe(true)
    expect(session.controller.hiddenIndices.has(2)).toBe(false)
  })

  it('hopper defer/advance-to-next works via recycle on the top item (3d)', async () => {
    // The plan's "hopper-aware move-down" (defer the top, show the next unchecked)
    // is delivered by the general recycle primitive (Phase 1) — it operates on the
    // FULL note (ignoring the filter) and leapfrogs the top item past the next
    // unchecked sibling, so no hopper-specific move code is needed.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a', 'b'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'b', selfLine: '☐ B', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    const synthesized = note({
      id: 'n1', text: 'Tasks\n☐ A', // N=1: only A visible; B is the hidden "next".
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!

    session.editorState.focusedLineIndex = 1 // A (the visible top item)
    expect(session.controller.getRecycleState().isEnabled).toBe(true)
    expect(session.controller.recycle()).toBe(true)
    // A is deferred past the next unchecked B in the full note; on save + re-derive
    // B becomes the new visible top ("next rises").
    expect(session.editorState.lines.map((l) => l.branchIds[0])).toEqual(['n1', 'b', 'a'])
  })

  it('syncHopperFilter skips while the hopper session has unsaved edits', async () => {
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'Tasks', children: ['a', 'b'] }),
      branch({ id: 'a', selfLine: '☐ A', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'b', selfLine: '☐ B', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    const synthesized = note({
      id: 'n1', text: 'Tasks\n☐ A',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      ],
      synthesized: true,
    })
    await manager.ensureSessions([synthesized], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    // Dirty the session (a local edit in progress).
    session.editorState.lines[1]!.updateFull('☐ A edited', 0)
    session.editorState.notifyChange()
    expect(session.isDirty).toBe(true)
    const before = new Set(session.hopperVisibleIds)

    manager.syncHopperFilter('n1', new Set(['n1', 'b']), false)
    // Unchanged — the in-progress edit is preserved.
    expect(session.hopperVisibleIds).toEqual(before)
    expect(session.editorState.lines[1]!.text).toBe('☐ A edited')
  })

  it('dedups in-flight loads across concurrent ensureSessions calls (fresh-load view perf)', async () => {
    // Regression: on a view matching many notes, concurrent ensureSessions
    // calls (StrictMode double-invoke, or several directive-generation bumps
    // in quick succession) each saw an empty sessions map and re-issued the
    // same loads — multiplying every note's load (including slow orphan
    // fallbacks) by the number of overlapping calls. The pending-load map
    // collapses them to one load per note.
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })

    let calls = 0
    let resolveLoad!: (n: ReturnType<typeof note>) => void
    const loadNote = (_id: string) => {
      calls++
      return new Promise<ReturnType<typeof note>>((res) => { resolveLoad = res })
    }

    // Two overlapping calls fired before the first load resolves.
    const p1 = manager.ensureSessions([noteForView], loadNote)
    const p2 = manager.ensureSessions([noteForView], loadNote)
    resolveLoad(noteStore.getNote('n1')!)
    await Promise.all([p1, p2])

    expect(calls).toBe(1)
    expect(manager.getSession('n1')).toBeDefined()
  })

  it('publishes each session as it resolves — a slow note does not block fast ones', async () => {
    // Regression: ensureSessions used to await Promise.all and publish all
    // sessions in one batch, so a single slow load (e.g. an orphan-bearing
    // note paying the Firestore fallback) gated every other note's session —
    // and thus the whole view — from rendering.
    noteStore.applyDeltaForTest([
      branch({ id: 'fast', selfLine: 'Fast' }),
      branch({ id: 'slow', selfLine: 'Slow' }),
    ])
    const manager = new InlineSessionManager()
    const fastNote = note({ id: 'fast', text: 'Fast' })
    const slowNote = note({ id: 'slow', text: 'Slow' })

    let resolveSlow!: (n: ReturnType<typeof note>) => void
    const loadNote = (id: string) =>
      id === 'slow'
        ? new Promise<ReturnType<typeof note>>((res) => { resolveSlow = res })
        : Promise.resolve(noteStore.getNote(id)!)

    const ready: string[] = []
    const done = manager.ensureSessions([fastNote, slowNote], loadNote, (id) => ready.push(id))

    // Flush microtasks: the fast note resolves; the slow one is still pending.
    await new Promise((r) => setTimeout(r, 0))
    expect(ready).toEqual(['fast'])
    expect(manager.getSession('fast')).toBeDefined()
    expect(manager.getSession('slow')).toBeUndefined()

    resolveSlow(noteStore.getNote('slow')!)
    await done
    expect(ready).toEqual(['fast', 'slow'])
    expect(manager.getSession('slow')).toBeDefined()
  })

  it('syncExternalChanges is a no-op when newContent matches session content', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const fullContent = joinedContent('n1')
    const noteForView = note({ id: 'n1', text: fullContent })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    const editorTextBefore = session.editorState.text

    manager.syncExternalChanges('n1', fullContent, false)

    expect(session.isDirty).toBe(false)
    expect(session.editorState.text).toBe(editorTextBefore)
  })

  it('syncExternalChanges reloads when newContent differs from session content', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!

    // External change: a new child arrives in NoteStore. The directive
    // re-evaluates and produces an updated note.content reflecting the
    // new tree.
    const parentUpdated = branch({
      id: 'n1', selfLine: 'First line only',
      children: ['c1', 'c2', 'c3'],
    })
    const c3 = branch({ id: 'c3', selfLine: 'fourth line', parentId: 'n1', rootId: 'n1' })
    noteStore.applyDeltaForTest([parentUpdated, c3])
    const newDirectiveContent = joinedContent('n1')

    manager.syncExternalChanges('n1', newDirectiveContent, false)

    expect(session.isDirty).toBe(false)
    expect(session.editorState.text).toBe(newDirectiveContent)
  })

  it('syncExternalChanges skips when save is in flight (mid-batch echo guard)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!
    const editorTextBefore = session.editorState.text

    // External change AND save in flight — should NOT reload yet.
    const parentUpdated = branch({
      id: 'n1', selfLine: 'First line only',
      children: ['c1', 'c2', 'c3'],
    })
    const c3 = branch({ id: 'c3', selfLine: 'fourth line', parentId: 'n1', rootId: 'n1' })
    noteStore.applyDeltaForTest([parentUpdated, c3])

    manager.syncExternalChanges('n1', joinedContent('n1'), true)  // isSaveInFlight=true

    expect(session.editorState.text).toBe(editorTextBefore)
  })

  it('syncExternalChanges skips when session is dirty (user has unsaved edits)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!

    // User types — session becomes dirty.
    session.editorState.lines[1]!.updateFull('user edit', 9)
    expect(session.isDirty).toBe(true)

    // External change arrives.
    const c3 = branch({ id: 'c3', selfLine: 'extra', parentId: 'n1', rootId: 'n1' })
    const parentUpdated = branch({
      id: 'n1', selfLine: 'First line only',
      children: ['c1', 'c2', 'c3'],
    })
    noteStore.applyDeltaForTest([parentUpdated, c3])

    manager.syncExternalChanges('n1', joinedContent('n1'), false)

    expect(session.editorState.lines[1]!.text).toBe('user edit')
    expect(session.isDirty).toBe(true)
  })

  // Key regression test: simulate the exact sequence from the bug report.
  // Optimistic update writes to the reconstructed list (the directive's
  // source). markSaved sets savedBaseline = editorState.text. Then the
  // directive re-evaluation fires syncExternalChanges with note.content
  // sourced from the reconstructed list. Both ends of the equality match;
  // no reload; user's edit preserved.
  it('post-save: optimistic update + markSaved + directive re-eval is a no-op (regression: 581c5a1)', async () => {
    seedMultiLineNote('n1')
    const manager = new InlineSessionManager()
    const noteForView = note({ id: 'n1', text: joinedContent('n1') })
    await manager.ensureSessions([noteForView], async (id) => noteStore.getNote(id)!)
    const session = manager.getSession('n1')!

    // User edits line 1.
    session.editorState.lines[1]!.updateFull('user edit', 9)
    const editorTextWithEdit = session.editorState.text

    // Simulate saveAll's optimistic NoteStore update (updateNoteText
    // on the reconstructed list — NOT on branches).
    noteStore.updateNoteText('n1', editorTextWithEdit)
    // Then save success → markSaved.
    session.markSaved()
    expect(session.isDirty).toBe(false)

    // Directive re-evaluates after save. The caller passes the directive's
    // reconstructed note.text as newContent — equal to session.savedBaseline.
    const newContentFromDirective = noteStore.getNote('n1')!.text
    expect(newContentFromDirective).toBe(editorTextWithEdit)
    manager.syncExternalChanges('n1', newContentFromDirective, false)

    // No reload — user's edit preserved.
    expect(session.editorState.text).toBe(editorTextWithEdit)
    expect(session.isDirty).toBe(false)
  })

  it('absorbs a REMOTE structural indent (text unchanged) without going stale or dirty', async () => {
    // Note: root + two top-level siblings (flat, no tabs).
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1', 'c2'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1' }),
      branch({ id: 'c2', selfLine: 'second', parentId: 'n1', rootId: 'n1' }),
    ])
    const manager = new InlineSessionManager()
    await manager.ensureSessions(
      [note({ id: 'n1', text: joinedContent('n1') })],
      async (id) => noteStore.getNote(id)!,
    )
    const session = manager.getSession('n1')!
    expect(session.isDirty).toBe(false)

    // A peer indents c2 under c1 — structural only: c2.parentId c1, tabs in text
    // but the TAB-FREE text is identical to before.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'root', children: ['c1'] }),
      branch({ id: 'c1', selfLine: 'first', parentId: 'n1', rootId: 'n1', children: ['c2'] }),
      branch({ id: 'c2', selfLine: 'second', parentId: 'c1', rootId: 'n1' }),
    ])
    // Directive re-eval fires syncExternalChanges with the new (tab-bearing) note.text.
    manager.syncExternalChanges('n1', noteStore.getNote('n1')!.text, false)

    // The session must absorb the reparent...
    expect(session.editorState.lines[2]!.parentBranchId).toBe('c1')
    // ...and NOT be spuriously dirty (the save button must not light up on a
    // remote edit — this is the reported cross-device regression).
    expect(session.isDirty).toBe(false)
  })

  it('syncExternalChanges refreshes the 3-way-merge base to remote state (BUG W1)', async () => {
    seedMultiLineNote('n1') // parent children [c1, c2]
    const manager = new InlineSessionManager()
    await manager.ensureSessions(
      [note({ id: 'n1', text: joinedContent('n1') })],
      async (id) => noteStore.getNote(id)!,
    )
    const session = manager.getSession('n1')!
    expect(session.isDirty).toBe(false)
    // Base captured at session start.
    expect(session.getChildrenBases().get('n1')).toEqual(['c1', 'c2'])

    // A peer adds a third child remotely, then the directive re-eval drives a sync.
    noteStore.applyDeltaForTest([
      branch({ id: 'n1', selfLine: 'First line only', children: ['c1', 'c2', 'c3'] }),
      branch({ id: 'c3', selfLine: 'third line', parentId: 'n1', rootId: 'n1' }),
    ])
    manager.syncExternalChanges('n1', noteStore.getNote('n1')!.text, false)

    // The merge base must track the remote children now, not the stale start —
    // else a later local delete would resurrect c3 via planSave's mergeContainedNotes.
    expect(session.getChildrenBases().get('n1')).toEqual(['c1', 'c2', 'c3'])
  })
})
