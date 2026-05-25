import type { NoteBranch } from '@/data/Note'

export enum MutationType {
  PATH_CHANGED = 'PATH_CHANGED',
  CONTENT_CHANGED = 'CONTENT_CHANGED',
  CONTENT_APPENDED = 'CONTENT_APPENDED',
}

export interface NoteMutation {
  noteId: string
  updatedNote: NoteBranch
  mutationType: MutationType
  appendedText?: string
}
