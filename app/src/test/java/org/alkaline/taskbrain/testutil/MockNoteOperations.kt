package org.alkaline.taskbrain.testutil

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.dsl.runtime.NoteOperations
import java.util.Date

/**
 * Mock implementation of NoteOperations for testing.
 *
 * Provides tracking of all operations performed for assertions in tests.
 */
class MockNoteOperations : NoteOperations {
    private val notes = mutableMapOf<String, NoteBranch>()
    private var idCounter = 1

    // Tracking for assertions
    val createdNotes = mutableListOf<NoteBranch>()
    val updatedPaths = mutableListOf<Pair<String, String>>()  // (noteId, newPath)
    val updatedContents = mutableListOf<Pair<String, String>>()  // (noteId, newContent)
    val appendedTexts = mutableListOf<Pair<String, String>>()  // (noteId, text)

    /**
     * Add a note to the mock store. Useful for setting up test fixtures.
     */
    fun addNote(note: NoteBranch) {
        notes[note.id] = note
    }

    /**
     * Clear all tracked operations. Call between tests if reusing the mock.
     */
    fun clearTracking() {
        createdNotes.clear()
        updatedPaths.clear()
        updatedContents.clear()
        appendedTexts.clear()
    }

    /**
     * Clear all notes from the mock store.
     */
    fun clearNotes() {
        notes.clear()
    }

    override suspend fun createNote(path: String, content: String): NoteBranch {
        val note = NoteBranch(
            id = "new-note-${idCounter++}",
            userId = "test-user",
            path = path,
            selfLine = content,
            createdAt = Timestamp(Date())
        )
        notes[note.id] = note
        createdNotes.add(note)
        return note
    }

    override suspend fun getNoteById(noteId: String): NoteBranch? = notes[noteId]

    override suspend fun findByPath(path: String): NoteBranch? =
        notes.values.find { it.path == path }

    override suspend fun noteExistsAtPath(path: String): Boolean =
        notes.values.any { it.path == path }

    override suspend fun updatePath(noteId: String, newPath: String): NoteBranch {
        val note = notes[noteId] ?: throw RuntimeException("Note not found: $noteId")
        val updated = note.copy(path = newPath)
        notes[noteId] = updated
        updatedPaths.add(noteId to newPath)
        return updated
    }

    override suspend fun updateContent(noteId: String, newContent: String): NoteBranch {
        val note = notes[noteId] ?: throw RuntimeException("Note not found: $noteId")
        val updated = note.copy(selfLine = newContent)
        notes[noteId] = updated
        updatedContents.add(noteId to newContent)
        return updated
    }

    override suspend fun appendToNote(noteId: String, text: String): NoteBranch {
        val note = notes[noteId] ?: throw RuntimeException("Note not found: $noteId")
        val newContent = if (note.selfLine.isEmpty()) text else "${note.selfLine}\n$text"
        val updated = note.copy(selfLine = newContent)
        notes[noteId] = updated
        appendedTexts.add(noteId to text)
        return updated
    }
}
