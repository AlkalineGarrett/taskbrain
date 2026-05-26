package org.alkaline.taskbrain.dsl.runtime

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.UserDocSignal
import org.alkaline.taskbrain.data.toNote

/**
 * Implementation of NoteOperations that uses Firebase Firestore directly.
 *
 * This class provides the note mutation capabilities needed by Mindl
 * (new, maybe_new, append, property setting) by directly interacting
 * with Firestore.
 */
class NoteRepositoryOperations(
    private val db: FirebaseFirestore,
    private val userId: String
) : NoteOperations {

    private val notesCollection get() = db.collection("notes")

    /**
     * Convert a Firestore document to a [Note] (the user-facing whole),
     * setting the id from the document. The result is a single-branch
     * lossy projection — `lines = null`. Callers needing reconstructed
     * lines should re-read via [NoteStore.getNote].
     */
    private fun com.google.firebase.firestore.DocumentSnapshot.toNoteFromDoc(): Note? =
        toObject(NoteBranch::class.java)?.copy(id = id)?.toNote()

    /**
     * Update specific fields on a note and return the updated note as a
     * single-branch [Note] projection. Avoids a Firestore re-read that
     * stalls offline (server-first timeout).
     */
    private suspend fun updateAndFetch(
        noteId: String,
        content: String? = null,
        path: String? = null
    ): Note {
        val updates = buildMap<String, Any> {
            content?.let { put("content", it) }
            path?.let { put("path", it) }
            put("updatedAt", FieldValue.serverTimestamp())
        }
        notesCollection.document(noteId).update(updates).await()
        FirestoreUsage.recordWrite("dsl.updateNote", FirestoreUsage.WriteType.UPDATE)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)

        val base = NoteStore.getBranch(noteId)
            ?: throw NoteOperationException("Note not found after update: $noteId")
        return base.copy(
            selfLine = content ?: base.selfLine,
            path = path ?: base.path,
            updatedAt = Timestamp.now()
        ).toNote()
    }

    override suspend fun createNote(path: String, content: String): Note {
        // Check if path already exists
        if (noteExistsAtPath(path)) {
            throw NoteOperationException("Note already exists at path: $path")
        }

        val noteRef = notesCollection.document()
        val noteData = hashMapOf<String, Any>(
            "userId" to userId,
            "content" to content,
            "path" to path,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
        )
        noteRef.set(noteData).await()
        FirestoreUsage.recordWrite("dsl.createNote", FirestoreUsage.WriteType.SET)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)

        // Return the created note as a Note (lossy projection — lines = null).
        return NoteBranch(
            id = noteRef.id,
            userId = userId,
            path = path,
            selfLine = content,
            createdAt = Timestamp.now(),
            updatedAt = Timestamp.now()
        ).toNote()
    }

    override suspend fun getNoteById(noteId: String): Note? {
        NoteStore.getNote(noteId)?.let { return it }
        val doc = notesCollection.document(noteId).get().await()
        FirestoreUsage.recordRead("dsl.getNoteById", FirestoreUsage.ReadType.DOC_GET)
        return if (doc.exists()) doc.toNoteFromDoc() else null
    }

    override suspend fun findByPath(path: String): Note? {
        NoteStore.getNoteByPath(path)?.let { return it.toNote() }
        val query = notesCollection
            .whereEqualTo("userId", userId)
            .whereEqualTo("path", path)
            .limit(1)
            .get()
            .await()
        FirestoreUsage.recordRead("dsl.findByPath", FirestoreUsage.ReadType.GET_DOCS, query.documents.size)

        return query.documents.firstOrNull()?.toNoteFromDoc()
    }

    override suspend fun noteExistsAtPath(path: String): Boolean =
        findByPath(path) != null

    override suspend fun updatePath(noteId: String, newPath: String): Note {
        // Check if new path is already taken by another note
        val existingAtPath = findByPath(newPath)
        if (existingAtPath != null && existingAtPath.id != noteId) {
            throw NoteOperationException("Path already in use: $newPath")
        }

        return updateAndFetch(noteId, path = newPath)
    }

    override suspend fun updateContent(noteId: String, newContent: String): Note {
        return updateAndFetch(noteId, content = newContent)
    }

    override suspend fun appendToNote(noteId: String, text: String): Note {
        // Get current content
        val note = getNoteById(noteId)
            ?: throw NoteOperationException("Note not found: $noteId")

        // Append text (with newline if content exists)
        val newContent = if (note.text.isEmpty()) text else "${note.text}\n$text"

        return updateAndFetch(noteId, content = newContent)
    }

    companion object {
        /**
         * Create a NoteRepositoryOperations instance if user is authenticated.
         * Returns null if no user is signed in.
         */
        fun createIfAuthenticated(db: FirebaseFirestore, userId: String?): NoteRepositoryOperations? {
            return userId?.let { NoteRepositoryOperations(db, it) }
        }
    }
}
