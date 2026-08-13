package org.alkaline.taskbrain.dsl.runtime

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import org.alkaline.taskbrain.data.BranchId
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteRepository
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
    private val userId: String,
    // Branch-aware save authority. Content mutations (append / setContent / new)
    // MUST route through this — a note's lines are separate NoteBranch docs, so a
    // raw single-doc `content` write would collapse the whole note into the root
    // branch's first-line-only `selfLine` field (the 2026-05-26 schema split).
    private val noteRepository: NoteRepository,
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

        // Branch-aware create so multi-line content becomes a per-line tree rather
        // than a single collapsed selfLine. Then stamp the path (a root-level field,
        // safe as a single-doc update).
        val noteId = noteRepository.createMultiLineNote(content).getOrThrow()
        notesCollection.document(noteId)
            .update(mapOf("path" to path, "updatedAt" to FieldValue.serverTimestamp()))
            .await()
        FirestoreUsage.recordWrite("dsl.createNote.setPath", FirestoreUsage.WriteType.UPDATE)
        UserDocSignal.bump(db, userId, UserDocSignal.Channel.NOTES)

        // Return a first-line projection (lossy — lines = null); reconstruction of
        // the full tree happens via NoteStore once the listener catches up.
        val firstLine = content.lineSequence().firstOrNull()?.trimStart('\t') ?: ""
        return NoteBranch(
            id = noteId,
            userId = userId,
            path = path,
            selfLine = firstLine,
            createdAt = Timestamp.now(),
            updatedAt = Timestamp.now()
        ).toNote()
    }

    override suspend fun createNoteWithoutPath(content: String): Note {
        // Same branch-aware create as createNote, minus the path stamp.
        // createMultiLineNote already bumps the sync signal.
        val noteId = noteRepository.createMultiLineNote(content).getOrThrow()
        val firstLine = content.lineSequence().firstOrNull()?.trimStart('\t') ?: ""
        return NoteBranch(
            id = noteId,
            userId = userId,
            selfLine = firstLine,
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
        // Branch-aware save: splits newContent into per-line NoteBranch docs. A raw
        // single-doc `content` write would collapse a multi-line note into the root
        // branch's first-line-only selfLine (see class doc).
        noteRepository.saveNoteFromText(noteId, newContent).getOrThrow()
        return getNoteById(noteId)
            ?: throw NoteOperationException("Note not found after content update: $noteId")
    }

    override suspend fun appendToNote(noteId: String, text: String): Note {
        // Structural append, NOT content-matching: keep every existing line's real
        // branchId untouched and give each appended line a fresh sentinel. Routing a
        // full re-derive through content matching (saveNoteFromText) can resolve two
        // lines onto the same effective id — planSave then throws a [collision] —
        // especially on a note the old corrupting append left multi-line. Each
        // editor line is its own NoteBranch doc; appended lines land as new docs.
        val existing = NoteStore.getNote(noteId)?.lines
            ?: noteRepository.loadNoteAwait(noteId).getOrThrow().lines
            ?: throw NoteOperationException(
                "Cannot append to note $noteId: its lines could not be reconstructed",
            )
        val appended = text.split("\n").map {
            NoteLine(it, BranchId.allocate())
        }
        noteRepository.saveNote(noteId, existing + appended, null, null).getOrThrow()
        return getNoteById(noteId)
            ?: throw NoteOperationException("Note not found after append: $noteId")
    }

    companion object {
        /**
         * Create a NoteRepositoryOperations instance if user is authenticated.
         * Returns null if no user is signed in.
         */
        fun createIfAuthenticated(
            db: FirebaseFirestore,
            userId: String?,
            noteRepository: NoteRepository,
        ): NoteRepositoryOperations? {
            return userId?.let { NoteRepositoryOperations(db, it, noteRepository) }
        }
    }
}
