import {
  collection,
  doc,
  getDoc,
  getDocs,
  query,
  setDoc,
  serverTimestamp,
  updateDoc,
  where,
  type Firestore,
} from 'firebase/firestore'
import type { Note } from '@/data/Note'
import { branchToNote, noteFromFirestore } from '@/data/NoteBranch'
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
    const newRef = doc(this.notesRef)
    await setDoc(newRef, {
      userId: this.userId,
      content,
      path,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
      parentNoteId: null,
    })
    firestoreUsage.recordWrite('dsl.createNote', 'SET')
    void UserDocSignal.bump(this.db, this.userId, 'NOTES')
    return this.fetchNote(newRef.id)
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
    return this.updateAndFetch(noteId, { content: newContent })
  }

  async appendToNote(noteId: string, text: string): Promise<Note> {
    const note = await this.fetchNote(noteId)
    const newContent = note.text.length > 0
      ? note.text + '\n' + text
      : text
    return this.updateAndFetch(noteId, { content: newContent })
  }
}
