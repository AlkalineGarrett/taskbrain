package org.alkaline.taskbrain.dsl.runtime.values

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.structuralSignature
import org.alkaline.taskbrain.data.toNote

/**
 * A view value representing inline note content.
 * Created by the view() function to display notes inline with the directive.
 *
 * View functionality for rendering notes inline.
 *
 * Display: Notes' content is inlined as raw text, separated by dividers.
 * No path headers are shown because the first line of each note serves as its title.
 *
 * Recursion: Viewed notes' directives also execute, including nested view directives.
 * Circular dependency: If a view creates a cycle (A views B views A), an error is shown.
 *
 * @param notes The source notes being viewed
 * @param renderedContents The rendered content for each note (directives evaluated).
 *        If null, falls back to raw note content (for backward compatibility).
 */
data class ViewVal(
    val notes: List<Note>,
    val renderedContents: List<String>? = null
) : DslValue() {
    override val typeName: String = "view"

    /**
     * Display string shows the rendered content of viewed notes.
     * Uses renderedContents if available (directives evaluated), otherwise raw content.
     */
    override fun toDisplayString(): String {
        val contents = renderedContents ?: notes.map { it.text }
        return when (contents.size) {
            0 -> "[empty view]"
            1 -> contents.first()
            else -> contents.joinToString("\n---\n")
        }
    }

    override fun serializeValue(): Any = mapOf(
        "notes" to notes.map { note ->
            mapOf(
                "id" to note.id,
                "userId" to note.userId,
                "path" to note.path,
                "content" to note.text,
                // Per-line branchIds so an embedded note is as identity-complete
                // as the main note: a cold-start inline-edit session can be built
                // synchronously (from the on-disk snapshot on Android, or this
                // shared Firestore directive-result cache) instead of waiting for
                // the hydrate to resolve line ids — the fix for the embedded-note
                // placeholder swap. Only the ids are stored; each line's content
                // is recovered by splitting `content` above (text == join of the
                // per-line contents), so we don't triplicate the note text.
                // Null when reconstruction had to heal (Note.lines == null); the
                // reader then falls through to loadNoteAwait.
                "lineBranchIds" to note.lines?.map { it.branchId },
                // Runtime marker (hopper etc.): must survive the cache round-trip
                // so a cold-started view still renders the note read-only. Mirrors web.
                "synthesized" to note.synthesized,
                "createdAt" to note.createdAt?.toDate()?.time,
                "updatedAt" to note.updatedAt?.toDate()?.time,
            )
        },
        "renderedContents" to renderedContents
    )

    /**
     * Self-echo signature: each note's structural content (tab/timestamp-free) + the
     * rendered strings — but NOT the `createdAt`/`updatedAt` [serializeValue] embeds,
     * so a Firestore echo that changes only the timestamp compares equal. See
     * [DslValue.stableSignature].
     */
    override fun stableSignature(): Any =
        notes.map { it.id to (it.lines?.structuralSignature() ?: it.text) } to renderedContents

    /** Number of notes in the view. */
    val size: Int get() = notes.size

    /** Check if the view is empty. */
    fun isEmpty(): Boolean = notes.isEmpty()

    /** Check if the view is not empty. */
    fun isNotEmpty(): Boolean = notes.isNotEmpty()

    companion object {
        /**
         * Deserialize a ViewVal from a Firestore map.
         */
        @Suppress("UNCHECKED_CAST")
        fun deserialize(map: Map<String, Any?>): ViewVal {
            val notesData = map["notes"] as? List<Map<String, Any?>> ?: emptyList()
            val notes = notesData.map { noteMap ->
                val createdAtMillis = noteMap["createdAt"] as? Long
                val updatedAtMillis = noteMap["updatedAt"] as? Long
                val content = noteMap["content"] as? String ?: ""

                // Restore per-line identity when present (new payloads). Recover
                // each line's content by splitting `content` — the inverse of the
                // serializer's `text == join("\n", lines[].content)`. Absent on
                // legacy payloads, or a count mismatch (defensive), → lines stays
                // null and the cold-start reader falls through to loadNoteAwait,
                // i.e. the pre-fix behavior.
                val lineBranchIds = (noteMap["lineBranchIds"] as? List<*>)?.map { it as? String ?: "" }
                val lineContents = content.split("\n")
                val lines = lineBranchIds
                    ?.takeIf { it.size == lineContents.size }
                    ?.let { ids -> lineContents.zip(ids).map { (c, id) -> NoteLine(c, id) } }

                NoteBranch(
                    id = noteMap["id"] as? String ?: "",
                    userId = noteMap["userId"] as? String ?: "",
                    path = noteMap["path"] as? String ?: "",
                    selfLine = content,
                    createdAt = createdAtMillis?.let { Timestamp(java.util.Date(it)) },
                    updatedAt = updatedAtMillis?.let { Timestamp(java.util.Date(it)) },
                ).toNote().copy(
                    lines = lines,
                    synthesized = (noteMap["synthesized"] as? Boolean) ?: false,
                )
            }
            val renderedContents = map["renderedContents"] as? List<String>
            return ViewVal(notes, renderedContents)
        }
    }
}
