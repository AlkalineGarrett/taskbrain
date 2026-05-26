package org.alkaline.taskbrain.testutil

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteLine

/**
 * Build a fully-populated user-facing [Note] for tests. Use this when the
 * code under test consumes the reconstructed-whole view (e.g., from
 * `NoteStore.getNote`, `notes.value`, DSL `find`/`view` results).
 *
 * For raw Firestore-doc shape ([org.alkaline.taskbrain.data.NoteBranch]), construct it
 * directly — there's no factory for that side because the field set is small
 * and the persistence shape is what tests of `NoteRepository` etc. care about.
 */
fun testNote(
    id: String,
    text: String = "",
    path: String = "",
    userId: String = "",
    parentId: String? = null,
    rootId: String? = null,
    state: String? = null,
    tags: List<String> = emptyList(),
    createdAt: Timestamp? = null,
    updatedAt: Timestamp? = null,
    showCompleted: Boolean = true,
    onceCache: Map<String, Map<String, Any>> = emptyMap(),
    deletionBatchId: String? = null,
    lines: List<NoteLine>? = null,
): Note = Note(
    id = id,
    userId = userId,
    parentId = parentId,
    rootId = rootId,
    path = path,
    text = text,
    lines = lines,
    state = state,
    showCompleted = showCompleted,
    tags = tags,
    onceCache = onceCache,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletionBatchId = deletionBatchId,
)
