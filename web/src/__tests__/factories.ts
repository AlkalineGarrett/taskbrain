import type { NoteBranch } from '@/data/Note'

/**
 * Build a fully-populated NoteBranch for tests, defaulting every required field so
 * call sites only specify what matters to their assertions.
 */
export function note(overrides: Partial<NoteBranch> & { id: string }): NoteBranch {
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
    ...overrides,
  }
}
