import type { Note, NoteLine } from '@/data/Note'
import type { NoteBranch } from '@/data/NoteBranch'

/**
 * Build a fully-populated `NoteBranch` (one Firestore doc — the persistence
 * record) for tests, defaulting every required field so call sites only
 * specify what matters to their assertions. For the user-facing `Note`
 * (reconstructed whole), use [note] below.
 */
export function branch(overrides: Partial<NoteBranch> & { id: string }): NoteBranch {
  return {
    userId: '',
    parentId: null,
    selfLine: '',
    createdAt: null,
    updatedAt: null,
    tags: [],
    children: [],
    state: null,
    path: '',
    rootId: null,
    showCompleted: true,
    onceCache: {},
    childrenBase: null,
    deletionBatchId: null,
    attrs: {},
    ...overrides,
  }
}

/**
 * Build a fully-populated `Note` (user-facing whole) for tests. `text` defaults
 * to empty string; `lines` defaults to a single-line projection of `text`.
 * Override either to test multi-line / null-on-fix shapes.
 */
export function note(overrides: Partial<Note> & { id: string }): Note {
  const text = overrides.text ?? ''
  const defaultLines: NoteLine[] = [{ content: text, branchId: overrides.id }]
  return {
    userId: '',
    parentId: null,
    rootId: null,
    path: '',
    text,
    lines: defaultLines,
    state: null,
    showCompleted: true,
    tags: [],
    onceCache: {},
    createdAt: null,
    updatedAt: null,
    deletionBatchId: null,
    ...overrides,
  }
}
