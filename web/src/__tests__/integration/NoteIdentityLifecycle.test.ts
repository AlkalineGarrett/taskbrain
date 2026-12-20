import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import type { Auth } from 'firebase/auth'
import type { Firestore } from 'firebase/firestore'
import { EditorState } from '../../editor/EditorState'
import { EditorController } from '../../editor/EditorController'
import { UndoManager } from '../../editor/UndoManager'
import { EditSession } from '../../editor/EditSession'
import { NoteRepository } from '../../data/NoteRepository'
import { noteStore } from '../../data/NoteStore'
import { noteFromFirestore } from '../../data/NoteBranch'
import { toEditorLines, type NoteLine } from '../../data/Note'
import { isAllocatedBranchId } from '../support/branchId'

type Fields = Record<string, unknown>
type Ref = { path: string; id: string }
type Filter = { field: string; op: string; value: unknown }
const transport = vi.hoisted(() => ({ documents: new Map<string, Fields>(), deletedField: Symbol('deleteField'), nextId: 0 }))
const notesPath = 'notes'

// Only the Firestore transport is substituted. Session identity resolution,
// save planning, write serialization, and tree reconstruction use production code.
vi.mock('firebase/firestore', async (importOriginal) => {
  const actual = await importOriginal<typeof import('firebase/firestore')>()
  const reference = (parent: Ref | object, ...parts: string[]): Ref => {
    const path = [('path' in parent ? parent.path : ''), ...parts].filter(Boolean).join('/')
    return { path, id: path.split('/').at(-1)! }
  }
  const snapshot = (ref: Ref) => ({ id: ref.id, exists: () => transport.documents.has(ref.path), data: () => transport.documents.get(ref.path) })
  const read = (ref: Ref & { filters?: Filter[] }) => {
    const docs = [...transport.documents].filter(([path, fields]) =>
      path.startsWith(ref.path + '/') && !path.slice(ref.path.length + 1).includes('/') &&
      (ref.filters ?? []).every(f => f.op === '==' ? fields[f.field] === f.value : true),
    ).map(([path]) => snapshot({ path, id: path.split('/').at(-1)! }))
    return { docs, size: docs.length, empty: docs.length === 0 }
  }
  const write = (ref: Ref, data: Fields, merge = false) => {
    const next = merge ? { ...transport.documents.get(ref.path) } : {}
    for (const [key, value] of Object.entries(data)) {
      if (value === transport.deletedField) delete next[key]
      else next[key] = Array.isArray(value) ? [...value] : value
    }
    transport.documents.set(ref.path, next)
  }
  return {
    ...actual,
    collection: reference,
    doc: (parent: Ref, ...parts: string[]) => reference(parent, ...(parts.length ? parts : [`document-${++transport.nextId}`])),
    query: (ref: Ref, ...filters: Filter[]) => ({ ...ref, filters: filters.filter(f => f.field) }),
    where: (field: string, op: string, value: unknown) => ({ field, op, value }),
    orderBy: () => ({}),
    getDocs: async (ref: Ref) => read(ref),
    getDocsFromCache: async () => ({ docs: [], size: 0, empty: true }),
    getDoc: async (ref: Ref) => snapshot(ref),
    getCountFromServer: async (ref: Ref) => ({ data: () => ({ count: read(ref).size }) }),
    onSnapshot: () => () => {},
    serverTimestamp: () => actual.Timestamp.fromMillis(1_000 + ++transport.nextId),
    deleteField: () => transport.deletedField,
    setDoc: async (ref: Ref, data: Fields, options?: { merge: boolean }) => write(ref, data, options?.merge),
    writeBatch: () => {
      const pending: (() => void)[] = []
      return {
        set: (ref: Ref, data: Fields, options?: { merge: boolean }) => pending.push(() => write(ref, data, options?.merge)),
        update: (ref: Ref, data: Fields) => pending.push(() => write(ref, data, true)),
        commit: async () => { for (const apply of pending) apply() },
      }
    },
  }
})

beforeEach(() => {
  noteStore.clearAccount()
  localStorage.clear()
  transport.documents.clear()
  transport.nextId = 0
})
afterEach(() => noteStore.clearAccount())

class RepositoryHarness {
  readonly repository = new NoteRepository({} as Firestore, { currentUser: { uid: 'user' } } as Auth)
  readonly sessions = new WeakMap<EditorState, EditSession>()

  seed(noteId: string, lines: NoteLine[]): void {
    for (const [index, line] of lines.entries()) {
      transport.documents.set(`${notesPath}/${line.branchId}`, {
        userId: 'user', content: line.content, parentNoteId: index === 0 ? null : noteId,
        rootNoteId: index === 0 ? null : noteId,
        containedNotes: index === 0 ? lines.slice(1).map(l => l.branchId) : [],
      })
    }
  }

  async loadNote(noteId: string): Promise<NoteLine[]> {
    if (!noteStore.isLoaded()) {
      noteStore.attach({} as Firestore, { currentUser: { uid: 'user' } } as Auth)
      await noteStore.ensureLoaded()
    }
    return (await this.repository.loadNote(noteId)).lines
  }

  deliverCommittedDocuments(): void {
    noteStore.applyFullPullForTest([...transport.documents]
      .filter(([path]) => path.startsWith(notesPath + '/') && !path.slice(notesPath.length + 1).includes('/'))
      .map(([path, fields]) => noteFromFirestore(path.split('/').at(-1)!, fields)))
  }

  getStored(noteId: string): NoteLine[] {
    return noteStore.reconstructLinesFromCache(noteId) ?? []
  }
}

async function saveSession(repo: RepositoryHarness, noteId: string, state: EditorState): Promise<NoteLine[]> {
  const session = repo.sessions.get(state)!
  session.controller.prepareForSave()
  const lines = session.getTrackedLines()
  const result = await repo.repository.saveNote(noteId, lines, session.getChildrenBases(), session.controller.consumePendingSoftDeletes())
  repo.deliverCommittedDocuments()
  session.markSaved()
  session.refreshChildrenBase(result.postSaveChildren)
  return lines
}

async function loadSession(repo: RepositoryHarness, noteId: string) {
  const lines = await repo.loadNote(noteId)
  const state = new EditorState()
  const undoManager = new UndoManager()
  const controller = new EditorController(state, undoManager)
  state.initFromNoteLines(toEditorLines(lines))
  state.requestFocusUpdate()
  undoManager.setBaseline(state.lines, state.focusedLineIndex)
  const session = new EditSession(noteId, state, controller)
  repo.sessions.set(state, session)
  return { state, controller }
}

describe('load → save round-trip preserves identity', () => {
  it('save and reload preserves branchIds for unchanged content', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent line', branchId: 'root' },
      { content: 'Child A', branchId: 'childA' },
      { content: 'Child B', branchId: 'childB' },
    ])

    // Load
    const { state } = await loadSession(repo, 'root')

    // Save without changes
    await saveSession(repo, 'root', state)

    // Reload
    const reloaded = await repo.loadNote('root')

    expect(reloaded[0]!.branchId).toBe('root')
    expect(reloaded[1]!.branchId).toBe('childA')
    expect(reloaded[2]!.branchId).toBe('childB')
  })

  it('new lines retain their creation-time IDs through save and reload', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
    ])

    // Load
    const { state, controller } = await loadSession(repo, 'root')

    // Add a new line
    controller.splitLine(state.lines[0]!.effectiveId)
    const created = state.lines[1]!
    created.updateFull('New child', 9)
    const allocatedId = created.branchIds[0]

    // Save
    const updatedTracked = await saveSession(repo, 'root', state)

    // New line should have gotten an ID
    const newChildLine = updatedTracked.find((l) => l.content === 'New child')
    expect(newChildLine).toBeDefined()
    expect(isAllocatedBranchId(newChildLine!.branchId)).toBe(true)
    expect(newChildLine!.branchId).toBe(allocatedId)

    // Reload and verify it persists
    const reloaded = await repo.loadNote('root')
    const reloadedChild = reloaded.find((l) => l.content === 'New child')
    expect(reloadedChild!.branchId).toBe(newChildLine!.branchId)
  })
})

describe('edit operations preserve identity through save cycle', () => {
  it('reordering lines preserves branchIds after save', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Task A', branchId: 'taskA' },
      { content: 'Task B', branchId: 'taskB' },
      { content: 'Task C', branchId: 'taskC' },
    ])

    // Load
    const { state } = await loadSession(repo, 'root')

    // Move Task C to position after Parent (before Task A)
    state.moveLinesInternal(3, 3, 1)

    expect(state.lines[1]!.text).toBe('Task C')
    expect(state.lines[1]!.branchIds).toEqual(['taskC'])

    // Save
    await saveSession(repo, 'root', state)

    // Verify stored order and IDs
    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('Task C')
    expect(stored[1]!.branchId).toBe('taskC')
    expect(stored[2]!.content).toBe('Task A')
    expect(stored[2]!.branchId).toBe('taskA')
    expect(stored[3]!.content).toBe('Task B')
    expect(stored[3]!.branchId).toBe('taskB')
  })

  it('editing line content preserves its structural identity', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Original task', branchId: 'task1' },
    ])

    // Load
    const { state } = await loadSession(repo, 'root')

    // Edit the task text
    state.lines[1]!.updateFull('Modified task', 'Modified task'.length)

    await saveSession(repo, 'root', state)

    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('Modified task')
    expect(stored[1]!.branchId).toBe('task1')
  })

  it('split identities survive save with the longer fragment retaining its ID', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Hello World', branchId: 'task1' },
    ])

    // Load
    const { state, controller } = await loadSession(repo, 'root')

    // Split "Hello World" at position 5 (after "Hello")
    state.focusedLineIndex = 1
    state.lines[1]!.updateFull('Hello World', 5)
    controller.splitLine(controller.state.lines[1]!.effectiveId)

    // Longer fragment (" World" = 6 chars content > "Hello" = 5 chars) keeps noteId;
    // shorter fragment gets a new branch ID.
    expect(state.lines[1]!.text).toBe('Hello')
    expect(state.lines[2]!.text).toBe(' World')
    expect(state.lines[1]!.branchIds.length).toBe(1)
    expect(state.lines[1]!.branchIds[0]).toMatch(/^[A-Za-z0-9]{20}$/)
    expect(state.lines[2]!.branchIds).toEqual(['task1'])

    await saveSession(repo, 'root', state)

    const stored = repo.getStored('root')
    // One of the fragments should get task1, the other gets a new ID
    const task1Lines = stored.filter((l) => l.branchId === 'task1')
    const generatedLines = stored.filter((l) => isAllocatedBranchId(l.branchId))
    expect(task1Lines.length).toBe(1)
    expect(generatedLines.length).toBe(1)
  })

  it('merge preserves primary noteId after save', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'First part', branchId: 'noteA' },
      { content: 'Second', branchId: 'noteB' },
    ])

    // Load
    const { state, controller } = await loadSession(repo, 'root')

    // Merge line 2 into line 1
    state.focusedLineIndex = 2
    state.lines[2]!.updateFull('Second', 0)
    controller.mergeToPreviousLine(2)

    // Merged line should have noteA first (longer content)
    // Note: merge appends content (prefix stripped) of merged line
    expect(state.lines[1]!.text).toBe('First partSecond')
    expect(state.lines[1]!.branchIds).toEqual(['noteA', 'noteB'])

    // Save
    await saveSession(repo, 'root', state)

    const stored = repo.getStored('root')
    expect(stored.length).toBe(2) // parent + merged line
    expect(stored[1]!.content).toBe('First partSecond')
    expect(stored[1]!.branchId).toBe('noteA')
  })

  it('delete line removes it from saved note', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Keep this', branchId: 'keep' },
      { content: 'Delete this', branchId: 'delete' },
    ])

    // Load
    const { state } = await loadSession(repo, 'root')

    // Remove line 2 (simulates selecting and deleting)
    state.lines.splice(2, 1)

    // Save
    await saveSession(repo, 'root', state)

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
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Task A', branchId: 'taskA' },
      { content: 'Task B', branchId: 'taskB' },
    ])

    // Load
    const { state, controller } = await loadSession(repo, 'root')

    // Edit 1: modify Task A
    state.lines[1]!.updateFull('Task A modified', 'Task A modified'.length)
    await saveSession(repo, 'root', state)

    expect(repo.getStored('root')[1]!.branchId).toBe('taskA')

    // Edit 2: add a new line
    state.focusedLineIndex = 1
    controller.splitLine(state.lines[1]!.effectiveId)
    state.lines[2]!.updateFull('Task A.5', 8)
    await saveSession(repo, 'root', state)

    const newLine = repo.getStored('root').find((l) => l.content === 'Task A.5')
    expect(newLine).toBeDefined()
    expect(isAllocatedBranchId(newLine!.branchId)).toBe(true)
    const newLineId = newLine!.branchId!

    // Edit 3: reorder — move the new line to the end
    state.moveLinesInternal(2, 2, state.lines.length)
    await saveSession(repo, 'root', state)

    // All IDs should be stable
    const stored = repo.getStored('root')
    expect(stored.find((l) => l.content === 'Task A modified')!.branchId).toBe('taskA')
    expect(stored.find((l) => l.content === 'Task B')!.branchId).toBe('taskB')
    expect(stored.find((l) => l.content === 'Task A.5')!.branchId).toBe(newLineId)
  })

  it('save after undo restores original identity', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Task A', branchId: 'taskA' },
    ])

    // Load
    const { state, controller } = await loadSession(repo, 'root')

    // Make a change
    controller.state.focusedLineIndex = 1
    controller.undoManager.beginEditingLine(state.lines, state.focusedLineIndex, 'l1')
    state.lines[1]!.updateFull('Task A changed', 'Task A changed'.length)
    controller.commitUndoState()

    // Undo
    controller.undo()
    expect(state.lines[1]!.text).toBe('Task A')
    expect(state.lines[1]!.branchIds).toEqual(['taskA'])

    // Save after undo — should preserve original noteId
    await saveSession(repo, 'root', state)

    const stored = repo.getStored('root')
    expect(stored[1]!.content).toBe('Task A')
    expect(stored[1]!.branchId).toBe('taskA')
  })
})

describe('cross-platform parity: branchIds in editor match save output', () => {
  it('editor branchIds align with structured save output', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Parent', branchId: 'root' },
      { content: 'Line 1', branchId: 'id1' },
      { content: 'Line 2', branchId: 'id2' },
      { content: 'Line 3', branchId: 'id3' },
    ])

    const { state } = await loadSession(repo, 'root')

    // Reorder: move line 3 to position 1
    state.moveLinesInternal(3, 3, 1)

    // Editor should have branchIds reordered
    expect(state.lines[1]!.branchIds).toEqual(['id3'])
    expect(state.lines[2]!.branchIds).toEqual(['id1'])
    expect(state.lines[3]!.branchIds).toEqual(['id2'])

    const matched = await saveSession(repo, 'root', state)

    expect(matched[1]!.branchId).toBe('id3')
    expect(matched[2]!.branchId).toBe('id1')
    expect(matched[3]!.branchId).toBe('id2')
  })

  it('editor branchIds survive full round-trip: load → move → save → reload → verify', async () => {
    const repo = new RepositoryHarness()
    repo.seed('root', [
      { content: 'Root note', branchId: 'root' },
      { content: 'Alpha', branchId: 'alpha' },
      { content: 'Beta', branchId: 'beta' },
      { content: 'Gamma', branchId: 'gamma' },
    ])

    // First session: load, reorder, save
    const session1 = await loadSession(repo, 'root')
    session1.state.moveLinesInternal(3, 3, 1) // move Gamma before Alpha
    await saveSession(repo, 'root', session1.state)

    // Second session: fresh load, verify order and IDs
    const session2 = await loadSession(repo, 'root')
    const lines = session2.state.lines

    expect(lines[0]!.text).toBe('Root note')
    expect(lines[0]!.branchIds).toEqual(['root'])
    expect(lines[1]!.text).toBe('Gamma')
    expect(lines[1]!.branchIds).toEqual(['gamma'])
    expect(lines[2]!.text).toBe('Alpha')
    expect(lines[2]!.branchIds).toEqual(['alpha'])
    expect(lines[3]!.text).toBe('Beta')
    expect(lines[3]!.branchIds).toEqual(['beta'])
  })
})
