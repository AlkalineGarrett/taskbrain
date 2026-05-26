package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp

/**
 * The user-facing whole note. Reconstructed from a root [NoteBranch] plus
 * all of its descendants — what the user perceives as "a note" of one or
 * more lines.
 *
 * - [text] is the joined multi-line content (root branch's selfLine +
 *   every descendant's selfLine, joined with `\n`, with per-depth indents).
 *   Always populated.
 * - [lines] is the per-line projection (each line carries the branchId of
 *   the doc that backs it). `null` when the most recent reconstruction had
 *   to heal a structural issue (orphan ref dropped, stray child appended,
 *   cycle broken). Callers that need the heal-aware signal can also check
 *   [NoteStore.notesNeedingFix].
 *
 * Freshness: [text] advances optimistically via [NoteStore.updateNoteText]
 * (in-flight editor writes the save path applies before Firestore confirms).
 * [lines] lags — it is only recomputed by reconstruction, so for a brief
 * window after `updateNoteText` it reflects the previous structural layout.
 * Callers that need the post-edit lines should re-read via the editor's
 * own tracked lines, not via this field.
 *
 * IMPORTANT: Keep in sync with web Note.ts and docs/schema.md.
 */
data class Note(
    val id: String,
    val userId: String,
    val parentId: String?,
    val rootId: String?,
    val path: String,
    val text: String,
    val lines: List<NoteLine>?,
    val state: String?,
    val showCompleted: Boolean,
    val tags: List<String>,
    val onceCache: Map<String, Map<String, Any>>,
    val createdAt: Timestamp?,
    val updatedAt: Timestamp?,
    val deletionBatchId: String?,
)

/**
 * A line within a note tree at save time. [branchId] is always present —
 * either a real Firestore doc id or a sentinel ("new line, allocate fresh").
 * The save planner enforces this at runtime; the type system captures it
 * here so upstream paths can't silently produce nulls.
 */
fun Note.firstLine(): String = text.lineSequence().firstOrNull() ?: ""
