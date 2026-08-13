import {
  collection,
  doc,
  getDoc,
  getDocs,
  query,
  serverTimestamp,
  updateDoc,
  where,
  type Firestore,
} from 'firebase/firestore'
import type { Note, NoteLine } from '@/data/Note'
import { branchToNote, noteFromFirestore } from '@/data/NoteBranch'
import { allocateBranchId } from '@/data/BranchId'
import { NoteRepository } from '@/data/NoteRepository'
import { firestoreUsage } from '@/data/FirestoreUsage'
import { UserDocSignal } from '@/data/UserDocSignal'
import { type NoteOperations, NoteOperationException } from './NoteOperations'

/**
 * Firebase-backed implementation of NoteOperations for DSL mutations.
 */
export class NoteRepositoryOperations implements NoteOperations {
  private readonly notesRef

  constructor(
    private readonly db: Firestore,
    private readonly userId: string,
    // Branch-aware save authority. Content mutations (append / setContent / new)
    // MUST route through this — a note's lines are separate NoteBranch docs, so a
    // raw single-doc `content` write would collapse the whole note into the root
    // branch's first-line-only `selfLine` field (the 2026-05-26 schema split).
    private readonly noteRepository: NoteRepository,
  ) {
    this.notesRef = collection(db, 'notes')
  }

  private noteRef(noteId: string) {
    return doc(this.notesRef, noteId)
  }

  private async fetchNote(noteId: string): Promise<Note> {
    const snap = await getDoc(this.noteRef(noteId))
    firestoreUsage.recordRead('dsl.fetchNote', 'DOC_GET')
    if (!snap.exists()) {
      throw new NoteOperationException(`Note not found: ${noteId}`)
    }
    return branchToNote(noteFromFirestore(snap.id, snap.data()))
  }

  private async updateAndFetch(noteId: string, updates: Record<string, unknown>): Promise<Note> {
    const ref = this.noteRef(noteId)
    await updateDoc(ref, { ...updates, updatedAt: serverTimestamp() })
    firestoreUsage.recordWrite('dsl.updateNote', 'UPDATE')
    void UserDocSignal.bump(this.db, this.userId, 'NOTES')
    return this.fetchNote(noteId)
  }

  async createNote(path: string, content: string): Promise<Note> {
    // Branch-aware create so multi-line content becomes a per-line tree rather
    // than a single collapsed selfLine. Then stamp the path (a root-level field,
    // safe as a single-doc update).
    const newId = await this.noteRepository.createMultiLineNote(content)
    return this.updateAndFetch(newId, { path })
  }

  async createNoteWithoutPath(content: string): Promise<Note> {
    // Same branch-aware create as createNote, minus the path stamp.
    const newId = await this.noteRepository.createMultiLineNote(content)
    return this.fetchNote(newId)
  }

  async getNoteById(noteId: string): Promise<Note | null> {
    const snap = await getDoc(this.noteRef(noteId))
    firestoreUsage.recordRead('dsl.getNoteById', 'DOC_GET')
    if (!snap.exists()) return null
    return branchToNote(noteFromFirestore(snap.id, snap.data()))
  }

  async findByPath(path: string): Promise<Note | null> {
    const q = query(
      this.notesRef,
      where('userId', '==', this.userId),
      where('path', '==', path),
    )
    const snapshot = await getDocs(q)
    firestoreUsage.recordRead('dsl.findByPath', 'GET_DOCS', snapshot.size)
    if (snapshot.empty) return null
    const d = snapshot.docs[0]!
    return branchToNote(noteFromFirestore(d.id, d.data()))
  }

  async noteExistsAtPath(path: string): Promise<boolean> {
    const note = await this.findByPath(path)
    return note != null
  }

  async updatePath(noteId: string, newPath: string): Promise<Note> {
    // Check path uniqueness
    const existing = await this.findByPath(newPath)
    if (existing && existing.id !== noteId) {
      throw new NoteOperationException(`Path already in use: ${newPath}`)
    }
    return this.updateAndFetch(noteId, { path: newPath })
  }

  async updateContent(noteId: string, newContent: string): Promise<Note> {
    // Branch-aware save: splits newContent into per-line NoteBranch docs. A raw
    // single-doc `content` write would collapse a multi-line note (see ctor doc).
    await this.noteRepository.saveNoteFromText(noteId, newContent)
    return this.noteRepository.loadNoteAwait(noteId)
  }

  async appendToNote(noteId: string, text: string): Promise<Note> {
    // Structural append, NOT content-matching: keep every existing line's real
    // branchId untouched and give each appended line a fresh sentinel, then call
    // saveNote directly. A full re-derive through content matching
    // (saveNoteFromText) can resolve two lines onto the same effective id, which
    // planSave rejects as a [collision] — especially on a note the old corrupting
    // append left multi-line. Each editor line is its own NoteBranch doc.
    const note = await this.noteRepository.loadNoteAwait(noteId)
    const existing = note.lines
    if (!existing) {
      throw new NoteOperationException(
        `Cannot append to note ${noteId}: its lines could not be reconstructed`,
      )
    }
    const appended: NoteLine[] = text.split('\n').map((content) => ({
      content,
      branchId: allocateBranchId(),
    }))
    await this.noteRepository.saveNote(noteId, [...existing, ...appended], null)
    return this.noteRepository.loadNoteAwait(noteId)
  }
}
