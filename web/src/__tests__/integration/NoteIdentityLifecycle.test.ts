import { describe, it, expect } from 'vitest'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { UndoManager } from '../../editor/UndoManager'
import { matchLinesToIds } from '../../data/NoteRepository'
import { toEditorLines, type NoteLine } from '../../data/Note'

/**
 * Fake in-memory note repository that mimics Firestore's save/load contract.
 *
 * Post-migration model: every line is a real Firestore document, including
 * empty lines. There is no auto-appended trailing-empty UI affordance and no
 * trailing-empty stripping on save.
 *
 * - loadNoteWithChildren: returns stored lines verbatim
 * - saveNoteWithChildren: stores lines, assigns IDs to every null-noteId
 *   descendant (empty or not), returns map of newly assigned IDs
 */
class FakeNoteRepository {
  private notes = new Map<string, NoteLine[]>()
  private nextId = 1

  /** Seed a note with initial lines (simulates existing Firestore data). */
  seed(noteId: string, lines: NoteLine[]): void {
    this.notes.set(noteId, lines)
  }

  async loadNoteWithChildren(noteId: string): Promise<NoteLine[]> {
    const stored = this.notes.get(noteId)
    if (!stored || stored.length === 0) {
      return [{ content: '', branchId: noteId }]
    }
    return [...stored]
  }

  async saveNoteWithChildren(
    noteId: string,
    trackedLines: NoteLine[],
  ): Promise<Map<number, string>> {
    const linesToSave = [...trackedLines]

    // Ensure first line has the parent noteId
    if (linesToSave.length > 0 && linesToSave[0]!.branchId !== noteId) {
      linesToSave[0] = { ...linesToSave[0]!, branchId: noteId }
    }

    // Allocate IDs for every descendant line that lacks a real one — null
    // (legacy) or sentinel (`@origin_token`, e.g. typed/split). Real ids
    // pass through.
    const createdIds = new Map<number, string>()
    const finalLines = linesToSave.map((line, index) => {
      if (index === 0) return line
      const isSentinel = typeof line.branchId === 'string' && line.branchId.startsWith('@')
      if (line.branchId == null || isSentinel) {
        const newId = `generated_${this.nextId++}`
        createdIds.set(index, newId)
        return { ...line, branchId: newId }
      }
      return line
    })

    this.notes.set(noteId, finalLines)
    return createdIds
  }

  /** Direct access to stored state for assertions. */
  getStored(noteId: string): NoteLine[] {
    return this.notes.get(noteId) ?? []
  }
}

// --- Helpers ---

/** Simulates the full save flow from useEditor: matchLinesToIds → save → update tracked. */
async function simulateSave(
  repo: FakeNoteRepository,
  noteId: string,
  editorState: EditorState,
  trackedLines: NoteLine[],
): Promise<NoteLine[]> {
  const currentTexts = editorState.lines.map((l) => l.text)
  const newTracked = matchLinesToIds(noteId, trackedLines, currentTexts)
  const createdIds = await repo.saveNoteWithChildren(noteId, newTracked)

  return newTracked.map((line, index) => {
    const newId = createdIds.get(index)
    return newId ? { ...line, branchId: newId } : line
  })
}

/** Loads a note into editor state, returns [trackedLines, editorState, controller]. */
async function simulateLoad(
  repo: FakeNoteRepository,
  noteId: string,
): Promise<{ tracked: NoteLine[]; state: EditorState; controller: EditorController }> {
  const lines = await repo.loadNoteWithChildren(noteId)
  const state = new EditorState()
  const undoManager = new UndoManager()
  const controller = new EditorController(state, undoManager)

  state.initFromNoteLines(toEditorLines(lines))
  state.requestFocusUpdate()
  undoManager.setBaseline(state.lines, state.focusedLineIndex)

  return { tracked: lines, state, controller }
}

// ==================== Tests ====================

describe('load → save round-trip preserves identity', () => {
  it('save and reload preserves branchIds for unchanged content', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent line', branchId: 'root' },
      { content: '\tChild A', branchId: 'childA' },
      { content: '\tChild B', branchId: 'childB' },
    ])

    // Load
    const { tracked, state } = await simulateLoad(repo, 'root')

    // Save without changes
    await simulateSave(repo, 'root', state, tracked)

    // Reload
    const reloaded = await repo.loadNoteWithChildren('root')

    expect(reloaded[0]!.branchId).toBe('root')
    expect(reloaded[1]!.branchId).toBe('childA')
    expect(reloaded[2]!.branchId).toBe('childB')
  })

  it('new lines get IDs on save, retain them on reload', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
    ])

    // Load
    const { tracked, state } = await simulateLoad(repo, 'root')

    // Add a new line
    state.lines.splice(1, 0, { text: '\tNew child', cursorPosition: 0, branchIds: [] } as any)
    // Fix: create proper LineState
    const { LineState } = await import('../../editor/LineState')
    state.lines[1] = new LineState('\tNew child')

    // Save
    const updatedTracked = await simulateSave(repo, 'root', state, tracked)

    // New line should have gotten an ID
    const newChildLine = updatedTracked.find((l) => l.content === '\tNew child')
    expect(newChildLine).toBeDefined()
    expect(newChildLine!.branchId).toMatch(/^generated_/)

    // Reload and verify it persists
    const reloaded = await repo.loadNoteWithChildren('root')
    const reloadedChild = reloaded.find((l) => l.content === '\tNew child')
    expect(reloadedChild!.branchId).toBe(newChildLine!.branchId)
  })
})

describe('edit operations preserve identity through save cycle', () => {
  it('reordering lines preserves branchIds after save', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tTask A', branchId: 'taskA' },
      { content: '\tTask B', branchId: 'taskB' },
      { content: '\tTask C', branchId: 'taskC' },
    ])

    // Load
    const { tracked, state } = await simulateLoad(repo, 'root')

    // Move Task C to position after Parent (before Task A)
    state.moveLinesInternal(3, 3, 1)

    expect(state.lines[1]!.text).toBe('\tTask C')
    expect(state.lines[1]!.branchIds).toEqual(['taskC'])

    // Save
    await simulateSave(repo, 'root', state, tracked)

    // Verify stored order and IDs
    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('\tTask C')
    expect(stored[1]!.branchId).toBe('taskC')
    expect(stored[2]!.content).toBe('\tTask A')
    expect(stored[2]!.branchId).toBe('taskA')
    expect(stored[3]!.content).toBe('\tTask B')
    expect(stored[3]!.branchId).toBe('taskB')
  })

  it('editing line content uses positional fallback to preserve noteId', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tOriginal task', branchId: 'task1' },
    ])

    // Load
    const { tracked, state } = await simulateLoad(repo, 'root')

    // Edit the task text
    state.lines[1]!.updateFull('\tModified task', '\tModified task'.length)

    // Save — matchLinesToIds should use positional fallback
    await simulateSave(repo, 'root', state, tracked)

    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('\tModified task')
    expect(stored[1]!.branchId).toBe('task1') // preserved via positional fallback
  })

  it('split line creates new note on save, original keeps longer fragment', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tHello World', branchId: 'task1' },
    ])

    // Load
    const { tracked, state, controller } = await simulateLoad(repo, 'root')

    // Split "\tHello World" at position 6 (after "\tHello")
    state.focusedLineIndex = 1
    state.lines[1]!.updateFull('\tHello World', 6)
    controller.splitLine(1)

    // Longer fragment (" World" = 6 chars content > "Hello" = 5 chars) keeps noteId;
    // shorter fragment gets a SPLIT sentinel.
    expect(state.lines[1]!.text).toBe('\tHello')
    expect(state.lines[2]!.text).toBe('\t World')
    expect(state.lines[1]!.branchIds.length).toBe(1)
    expect(state.lines[1]!.branchIds[0]).toMatch(/^@split_/)
    expect(state.lines[2]!.branchIds).toEqual(['task1'])

    // Save — matchLinesToIds uses similarity-based matching
    await simulateSave(repo, 'root', state, tracked)

    const stored = repo.getStored('root')
    // One of the fragments should get task1, the other gets a new ID
    const task1Lines = stored.filter((l) => l.branchId === 'task1')
    const generatedLines = stored.filter((l) => l.branchId?.startsWith('generated_'))
    expect(task1Lines.length).toBe(1)
    expect(generatedLines.length).toBe(1)
  })

  it('merge preserves primary noteId after save', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tFirst part', branchId: 'noteA' },
      { content: '\tSecond', branchId: 'noteB' },
    ])

    // Load
    const { tracked, state, controller } = await simulateLoad(repo, 'root')

    // Merge line 2 into line 1
    state.focusedLineIndex = 2
    state.lines[2]!.updateFull('\tSecond', 0)
    controller.mergeToPreviousLine(2)

    // Merged line should have noteA first (longer content)
    // NoteBranch: merge appends content (prefix stripped) of merged line
    expect(state.lines[1]!.text).toBe('\tFirst partSecond')
    expect(state.lines[1]!.branchIds).toEqual(['noteA', 'noteB'])

    // Save
    await simulateSave(repo, 'root', state, tracked)

    const stored = repo.getStored('root')
    expect(stored.length).toBe(2) // parent + merged line
    expect(stored[1]!.content).toBe('\tFirst partSecond')
    // matchLinesToIds won't find exact match, uses positional: line 1 gets noteA
    expect(stored[1]!.branchId).toBe('noteA')
  })

  it('delete line removes it from saved note', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tKeep this', branchId: 'keep' },
      { content: '\tDelete this', branchId: 'delete' },
    ])

    // Load
    const { tracked, state } = await simulateLoad(repo, 'root')

    // Remove line 2 (simulates selecting and deleting)
    state.lines.splice(2, 1)

    // Save
    await simulateSave(repo, 'root', state, tracked)

    const stored = repo.getStored('root')
    expect(stored.length).toBe(2)
    expect(stored[0]!.branchId).toBe('root')
    expect(stored[1]!.branchId).toBe('keep')
    // 'delete' noteId is gone
    expect(stored.find((l) => l.branchId === 'delete')).toBeUndefined()
  })
})

describe('multi-save cycles maintain stable identity', () => {
  it('multiple edits and saves keep branchIds stable', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tTask A', branchId: 'taskA' },
      { content: '\tTask B', branchId: 'taskB' },
    ])

    // Load
    let { tracked, state } = await simulateLoad(repo, 'root')

    // Edit 1: modify Task A
    state.lines[1]!.updateFull('\tTask A modified', '\tTask A modified'.length)
    tracked = await simulateSave(repo, 'root', state, tracked)

    expect(repo.getStored('root')[1]!.branchId).toBe('taskA')

    // Edit 2: add a new line
    const { LineState } = await import('../../editor/LineState')
    state.lines.splice(2, 0, new LineState('\tTask A.5'))
    tracked = await simulateSave(repo, 'root', state, tracked)

    const newLine = repo.getStored('root').find((l) => l.content === '\tTask A.5')
    expect(newLine).toBeDefined()
    expect(newLine!.branchId).toMatch(/^generated_/)
    const newLineId = newLine!.branchId!

    // Edit 3: reorder — move the new line to the end
    state.moveLinesInternal(2, 2, state.lines.length)
    tracked = await simulateSave(repo, 'root', state, tracked)

    // All IDs should be stable
    const stored = repo.getStored('root')
    expect(stored.find((l) => l.content === '\tTask A modified')!.branchId).toBe('taskA')
    expect(stored.find((l) => l.content === '\tTask B')!.branchId).toBe('taskB')
    expect(stored.find((l) => l.content === '\tTask A.5')!.branchId).toBe(newLineId)
  })

  it('save after undo restores original identity', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tTask A', branchId: 'taskA' },
    ])

    // Load
    const { tracked, state, controller } = await simulateLoad(repo, 'root')

    // Make a change
    controller.state.focusedLineIndex = 1
    controller.undoManager.beginEditingLine(state.lines, state.focusedLineIndex, 1)
    state.lines[1]!.updateFull('\tTask A changed', '\tTask A changed'.length)
    controller.commitUndoState()

    // Undo
    controller.undo()
    expect(state.lines[1]!.text).toBe('\tTask A')
    expect(state.lines[1]!.branchIds).toEqual(['taskA'])

    // Save after undo — should preserve original noteId
    await simulateSave(repo, 'root', state, tracked)

    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('\tTask A')
    expect(stored[1]!.branchId).toBe('taskA')
  })
})

describe('cross-platform parity: branchIds in editor match save output', () => {
  it('editor branchIds align with matchLinesToIds output', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: '\tLine 1', branchId: 'id1' },
      { content: '\tLine 2', branchId: 'id2' },
      { content: '\tLine 3', branchId: 'id3' },
    ])

    const { tracked, state } = await simulateLoad(repo, 'root')

    // Reorder: move line 3 to position 1
    state.moveLinesInternal(3, 3, 1)

    // Editor should have branchIds reordered
    expect(state.lines[1]!.branchIds).toEqual(['id3'])
    expect(state.lines[2]!.branchIds).toEqual(['id1'])
    expect(state.lines[3]!.branchIds).toEqual(['id2'])

    // matchLinesToIds should produce the same mapping
    const currentTexts = state.lines.map((l) => l.text)
    const matched = matchLinesToIds('root', tracked, currentTexts)

    expect(matched[1]!.branchId).toBe('id3')
    expect(matched[2]!.branchId).toBe('id1')
    expect(matched[3]!.branchId).toBe('id2')
  })

  it('editor branchIds survive full round-trip: load → move → save → reload → verify', async () => {
    const repo = new FakeNoteRepository()
    repo.seed('root', [
      { content: 'Root note', branchId: 'root' },
      { content: '\tAlpha', branchId: 'alpha' },
      { content: '\tBeta', branchId: 'beta' },
      { content: '\tGamma', branchId: 'gamma' },
    ])

    // First session: load, reorder, save
    const session1 = await simulateLoad(repo, 'root')
    session1.state.moveLinesInternal(3, 3, 1) // move Gamma before Alpha
    await simulateSave(repo, 'root', session1.state, session1.tracked)

    // Second session: fresh load, verify order and IDs
    const session2 = await simulateLoad(repo, 'root')
    const lines = session2.state.lines

    expect(lines[0]!.text).toBe('Root note')
    expect(lines[0]!.branchIds).toEqual(['root'])
    expect(lines[1]!.text).toBe('\tGamma')
    expect(lines[1]!.branchIds).toEqual(['gamma'])
    expect(lines[2]!.text).toBe('\tAlpha')
    expect(lines[2]!.branchIds).toEqual(['alpha'])
    expect(lines[3]!.text).toBe('\tBeta')
    expect(lines[3]!.branchIds).toEqual(['beta'])
  })
})
