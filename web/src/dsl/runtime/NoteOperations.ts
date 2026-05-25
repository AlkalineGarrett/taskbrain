import type { NoteBranch } from '@/data/Note'

/**
 * Interface for note mutation operations in the DSL.
 * Abstraction layer allowing DSL to perform note modifications without
 * direct dependency on the repository, enabling easier testing.
 */
export interface NoteOperations {
  createNote(path: string, content: string): Promise<NoteBranch>
  getNoteById(noteId: string): Promise<NoteBranch | null>
  findByPath(path: string): Promise<NoteBranch | null>
  noteExistsAtPath(path: string): Promise<boolean>
  updatePath(noteId: string, newPath: string): Promise<NoteBranch>
  updateContent(noteId: string, newContent: string): Promise<NoteBranch>
  appendToNote(noteId: string, text: string): Promise<NoteBranch>
}

export class NoteOperationException extends Error {
  constructor(message: string, cause?: Error) {
    super(message)
    if (cause) this.cause = cause
  }
}
