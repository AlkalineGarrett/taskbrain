package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.PropertyName

/**
 * One Firestore document — the persistence-layer record. A multi-line note
 * is stored as a tree of `NoteBranch` documents (one document per line);
 * the user-facing whole is `Note` (see Note.kt), which is reconstructed
 * from a root branch and its descendants.
 *
 * `selfLine` is **always the first line only** — it is the on-disk
 * `content` field as Firestore stores it. For joined multi-line content,
 * use `Note.text` (the reconstructed projection from `NoteStore.getNote`).
 *
 * IMPORTANT: Keep in sync with web NoteBranch.ts and docs/schema.md.
 */
data class NoteBranch(
    val id: String = "",
    val userId: String = "",
    @get:PropertyName("parentNoteId") @set:PropertyName("parentNoteId")
    var parentId: String? = null,
    /** The first line of the user-visible note. Additional lines live in child docs. */
    @get:PropertyName("content")
    @set:PropertyName("content") var selfLine: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null,
    val tags: List<String> = emptyList(),
    @get:PropertyName("containedNotes") @set:PropertyName("containedNotes")
    var children: List<String> = emptyList(),
    val state: String? = null,
    /** Unique path identifier for this note (URL-safe: alphanumeric, -, _, /). */
    val path: String = "",
    /** Root note ID for tree queries. Null for root notes, set on all descendants. */
    @get:PropertyName("rootNoteId") @set:PropertyName("rootNoteId")
    var rootId: String? = null,
    /** Whether completed (checked) lines are shown. Per-note toggle, defaults to true. */
    val showCompleted: Boolean = true,
    val showActive: Boolean = true,
    val showFuture: Boolean = true,
    val showHidden: Boolean = true,
    /** Persistent cache for once{...} expression results. Keys are normalized AST strings, values are serialized DslValues. */
    val onceCache: Map<String, Map<String, Any>> = emptyMap(),
    /**
     * Snapshot of `children` as the saving client read it before applying
     * its diff. Receiving clients use this for 3-way merge: base = this field,
     * local = client's current view, remote = the new `children`. Only
     * present on writes that staged a 3-way-merge-eligible change. Null
     * otherwise.
     */
    @get:PropertyName("containedNotesBase") @set:PropertyName("containedNotesBase")
    var childrenBase: List<String>? = null,
    /**
     * Source-tagged batch identifier stamped when this note's `state` flips
     * to a removed state (DELETED). Format: `<source>_<uuid>` — e.g.
     * `whole-note_<uuid>` for `softDeleteNote`, `selection-delete_<uuid>`
     * for an editor selection-delete. Notes deleted as part of the same
     * operation share the same id; later operations get fresh ids.
     *
     * Used by reconstruction to render the structure of a deleted note
     * (children with matching id are part of the same delete batch),
     * by undelete to scope the restore set, and by forensics to attribute
     * unaccounted-for losses to their originating code path. `unknown_*`
     * is the fallback for paths that haven't been instrumented.
     *
     * Cleared (set to null) on undelete so a subsequent re-delete starts
     * a fresh batch.
     */
    val deletionBatchId: String? = null,
    /**
     * Derived query cache — a flat projection of the task-scheduling *directive*
     * values parsed from [selfLine] (`{.due}` / `{.start}` / `{.prominence}` /
     * `{.resolved_at}` / `{.canceled_at}`), so the server can index e.g. `attrs.due` and history can
     * page by it without reading `content`. See `docs/unified-schedule.md`.
     *
     * **Strictly derived, never hand-edited.** Regenerated from text and written
     * **atomically with `content`** on every save (merge writes delete the field
     * when empty; new-document writes omit it), so it converges wherever the text
     * converges. Not projected into [Note] — it lives only on the raw branch.
     */
    val attrs: Map<String, Any> = emptyMap(),
)

fun NoteBranch.firstLine(): String = selfLine.lineSequence().firstOrNull() ?: ""

/**
 * Project a single [NoteBranch] into a [Note] shape for DSL/mutation
 * consumers. This is the **single-branch lossy projection** — the resulting
 * `Note.text` is just the branch's `selfLine`, and `lines` is `null` because
 * we don't have the rest of the tree on hand to reconstruct authoritative
 * per-line structure. Callers that need true reconstructed `lines` should
 * read via `NoteStore.getNote(branch.id)`.
 */
fun NoteBranch.toNote(): Note = Note(
    id = id,
    userId = userId,
    parentId = parentId,
    rootId = rootId,
    path = path,
    text = selfLine,
    lines = null,
    state = state,
    showCompleted = showCompleted,
    showActive = showActive,
    showFuture = showFuture,
    showHidden = showHidden,
    tags = tags,
    onceCache = onceCache,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletionBatchId = deletionBatchId,
)
