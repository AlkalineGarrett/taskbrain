import type { Note } from "@/data/Note"
import type { DslValue, NoteVal } from './DslValue'
import { noteVal } from './DslValue'
import type { NoteOperations } from './NoteOperations'
import type { OnceCache } from './OnceCache'
import { InMemoryOnceCache } from './OnceCache'
import type { NoteMutation } from './NoteMutation'
import type { CachedExecutorInterface } from './CachedExecutorInterface'
import type { Executor } from './Executor'

interface NoteContext {
  notes?: Note[]
  currentNote?: Note
  noteOperations?: NoteOperations
  executor?: Executor
  viewStack: string[]
  onceCache?: OnceCache
  mockedTime?: Date
  cachedExecutor?: CachedExecutorInterface
  /** The branchId of the specific line containing the directive being executed. */
  lineBranchId?: string
  /**
   * True when `currentNote` is open in a live editor that will apply and persist a
   * content mutation to it (button taps in the editor). In that case DSL content
   * ops MUST NOT persist the current note themselves — the editor owns it, and a
   * second write duplicates/reorders the line. False for headless contexts.
   */
  liveEditorForCurrentNote?: boolean
}

/**
 * Execution environment for DSL evaluation.
 * Holds variable bindings, context data, and resources for directive execution.
 */
export class Environment {
  private readonly variables = new Map<string, DslValue>()
  private readonly mutations: NoteMutation[] = []

  private constructor(
    private readonly parent: Environment | null,
    private readonly context: NoteContext,
  ) {}

  // ---- Factory methods ----

  static create(context?: Partial<NoteContext>): Environment {
    return new Environment(null, { viewStack: [], ...context })
  }

  static withNotes(notes: Note[]): Environment {
    return Environment.create({ notes })
  }

  static withCurrentNote(currentNote: Note): Environment {
    return Environment.create({ currentNote })
  }

  static withNotesAndCurrentNote(notes: Note[], currentNote: Note): Environment {
    return Environment.create({ notes, currentNote })
  }

  static withNoteOperations(noteOperations: NoteOperations): Environment {
    return Environment.create({ noteOperations })
  }

  static withAll(notes: Note[], currentNote: Note, noteOperations: NoteOperations): Environment {
    return Environment.create({ notes, currentNote, noteOperations })
  }

  // ---- Scoping ----

  child(): Environment {
    return new Environment(this, {
      notes: this.getNotes(),
      currentNote: this.getCurrentNoteRaw(),
      noteOperations: this.getNoteOperations(),
      executor: this.getExecutor(),
      viewStack: this.getViewStack(),
      onceCache: this.getOnceCache(),
      mockedTime: this.getMockedTime(),
      cachedExecutor: this.getCachedExecutor(),
      lineBranchId: this.getLineBranchId(),
    })
  }

  capture(): Environment {
    return this
  }

  // ---- Variables ----

  define(name: string, value: DslValue): void {
    this.variables.set(name, value)
  }

  get(name: string): DslValue | null {
    return this.variables.get(name) ?? this.parent?.get(name) ?? null
  }

  // ---- Notes ----

  getNotes(): Note[] | undefined {
    return this.context.notes ?? this.parent?.getNotes()
  }

  getCurrentNote(): NoteVal | null {
    const note = this.getCurrentNoteRaw()
    return note ? noteVal(note) : null
  }

  getCurrentNoteRaw(): Note | undefined {
    return this.context.currentNote ?? this.parent?.getCurrentNoteRaw()
  }

  /** See `NoteContext.liveEditorForCurrentNote`. */
  liveEditorForCurrentNote(): boolean {
    return this.context.liveEditorForCurrentNote ?? this.parent?.liveEditorForCurrentNote() ?? false
  }

  getNoteOperations(): NoteOperations | undefined {
    return this.context.noteOperations ?? this.parent?.getNoteOperations()
  }

  getNoteById(noteId: string): Note | undefined {
    const notes = this.getNotes()
    return notes ? indexNotesById(notes).get(noteId) : undefined
  }

  getParentNote(note: Note): Note | undefined {
    const parentId = note.parentId
    if (!parentId) return undefined
    return this.getNoteById(parentId)
  }

  // ---- Executor ----

  getExecutor(): Executor | undefined {
    return this.context.executor ?? this.parent?.getExecutor()
  }

  withExecutor(executor: Executor): Environment {
    return new Environment(this, {
      notes: this.getNotes(),
      currentNote: this.getCurrentNoteRaw(),
      noteOperations: this.getNoteOperations(),
      executor,
      viewStack: this.getViewStack(),
      onceCache: this.getOnceCache(),
      mockedTime: this.getMockedTime(),
      cachedExecutor: this.getCachedExecutor(),
      lineBranchId: this.getLineBranchId(),
    })
  }

  // ---- Cached Executor ----

  getCachedExecutor(): CachedExecutorInterface | undefined {
    return this.context.cachedExecutor ?? this.parent?.getCachedExecutor()
  }

  withCachedExecutor(cachedExecutor: CachedExecutorInterface): Environment {
    return new Environment(this, {
      notes: this.getNotes(),
      currentNote: this.getCurrentNoteRaw(),
      noteOperations: this.getNoteOperations(),
      executor: this.getExecutor(),
      viewStack: this.getViewStack(),
      onceCache: this.getOnceCache(),
      mockedTime: this.getMockedTime(),
      cachedExecutor,
      lineBranchId: this.getLineBranchId(),
    })
  }

  // ---- Line NoteBranch ID ----

  getLineBranchId(): string | undefined {
    return this.context.lineBranchId ?? this.parent?.getLineBranchId()
  }

  // ---- OnceCache ----

  getOnceCache(): OnceCache | undefined {
    return this.context.onceCache ?? this.parent?.getOnceCache()
  }

  getOrCreateOnceCache(): OnceCache {
    return this.getOnceCache() ?? new InMemoryOnceCache()
  }

  // ---- View Stack ----

  getViewStack(): string[] {
    const stack = this.context.viewStack
    if (stack.length > 0) return stack
    return this.parent?.getViewStack() ?? []
  }

  isInViewStack(noteId: string): boolean {
    return this.getViewStack().includes(noteId)
  }

  getViewStackPath(): string {
    return this.getViewStack().join(' → ')
  }

  pushViewStack(noteId: string): Environment {
    return new Environment(this, {
      notes: this.getNotes(),
      currentNote: this.getCurrentNoteRaw(),
      noteOperations: this.getNoteOperations(),
      executor: this.getExecutor(),
      viewStack: [...this.getViewStack(), noteId],
      onceCache: this.getOnceCache(),
      mockedTime: this.getMockedTime(),
      cachedExecutor: this.getCachedExecutor(),
      lineBranchId: this.getLineBranchId(),
    })
  }

  // ---- Mocked Time ----

  getMockedTime(): Date | undefined {
    return this.context.mockedTime ?? this.parent?.getMockedTime()
  }

  withMockedTime(time: Date): Environment {
    return new Environment(this, {
      notes: this.getNotes(),
      currentNote: this.getCurrentNoteRaw(),
      noteOperations: this.getNoteOperations(),
      executor: this.getExecutor(),
      viewStack: this.getViewStack(),
      onceCache: this.getOnceCache(),
      mockedTime: time,
      cachedExecutor: this.getCachedExecutor(),
      lineBranchId: this.getLineBranchId(),
    })
  }

  // ---- Mutation Tracking ----

  registerMutation(mutation: NoteMutation): void {
    if (this.parent) {
      this.parent.registerMutation(mutation)
    } else {
      this.mutations.push(mutation)
    }
  }

  getMutations(): NoteMutation[] {
    if (this.parent) return this.parent.getMutations()
    return [...this.mutations]
  }

  clearMutations(): void {
    if (this.parent) {
      this.parent.clearMutations()
    } else {
      this.mutations.length = 0
    }
  }

  // ---- Async Write Tracking ----
  //
  // NoteBranch property assignment, `.append`, and async builtins like `new`/`maybe_new`
  // are evaluated synchronously by the Executor but issue async Firestore writes.
  // The returned Promises are routed through `trackMutation` so:
  //   - Errors that would otherwise be silently swallowed surface in `getMutationErrors()`.
  //   - Callers that need to wait for writes to commit (tests; save flows) can
  //     `await env.awaitMutations()`.

  private readonly pendingMutationPromises: Promise<unknown>[] = []
  private readonly mutationErrors: Error[] = []

  trackMutation<T>(promise: Promise<T>): void {
    if (this.parent) {
      this.parent.trackMutation(promise)
      return
    }
    const tracked = promise.catch((e: unknown) => {
      this.mutationErrors.push(e instanceof Error ? e : new Error(String(e)))
    })
    this.pendingMutationPromises.push(tracked)
  }

  async awaitMutations(): Promise<void> {
    if (this.parent) return this.parent.awaitMutations()
    await Promise.all(this.pendingMutationPromises)
    this.pendingMutationPromises.length = 0
  }

  getMutationErrors(): Error[] {
    if (this.parent) return this.parent.getMutationErrors()
    return [...this.mutationErrors]
  }

  clearMutationErrors(): void {
    if (this.parent) {
      this.parent.clearMutationErrors()
      return
    }
    this.mutationErrors.length = 0
  }
}

// Cache id→note maps keyed on the notes array. NoteStore returns the same
// array reference until it rebuilds, so a WeakMap covers the common case
// where a single page of directives all share one notes snapshot.
const notesByIdCache = new WeakMap<readonly Note[], Map<string, Note>>()

function indexNotesById(notes: readonly Note[]): Map<string, Note> {
  let map = notesByIdCache.get(notes)
  if (map) return map
  map = new Map()
  for (const n of notes) map.set(n.id, n)
  notesByIdCache.set(notes, map)
  return map
}
