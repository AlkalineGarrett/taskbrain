package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.PropertyName

/** IMPORTANT: Keep in sync with docs/schema.md and web NoteBranch.ts **/
data class NoteBranch(
    val id: String = "",
    val userId: String = "",
    @get:PropertyName("parentNoteId") @set:PropertyName("parentNoteId")
    var parentId: String? = null,
    /**
     * The note's own content as stored in Firestore. **Has two meanings
     * depending on which accessor produced this NoteBranch** — read carefully
     * before using:
     *
     * - On a NoteBranch from [NoteStore.getBranch] / raw delta-pull
     *   results / `noteFromFirestore`: this is the **FIRST LINE ONLY**
     *   of the user-visible note. Additional body lines live in
     *   separate child documents (one Firestore doc per line, parent's
     *   `children` lists them in order). The full body is
     *   reconstructed by walking the tree.
     *
     * - On a NoteBranch from [NoteStore.getNote] / `notes.value` /
     *   `directiveResults.viewNotes`: this is the **FULL reconstructed
     *   multi-line content** (parent's first line + every descendant's
     *   content, joined with `\n`). Also reflects optimistic
     *   `updateNoteText` writes that the save path applies
     *   before Firestore confirms.
     *
     * The post-mortem for commit 581c5a1 walks through the exact
     * regression caused by conflating the two; tests pinning the
     * shapes live in `NoteStoreTest` (content-shape asymmetry section)
     * and `InlineEditSessionTest`. When in doubt: editor sessions hold
     * the multi-line shape; if you need to compare against an editor's
     * `editorState.text` or `InlineEditSession.originalContent`, use
     * the reconstructed accessor.
     */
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
    /** Persistent cache for once[...] expression results. Keys are normalized AST strings, values are serialized DslValues. */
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
)

fun NoteBranch.firstLine(): String = selfLine.lineSequence().firstOrNull() ?: ""
