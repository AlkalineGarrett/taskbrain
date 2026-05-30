package org.alkaline.taskbrain.dsl.runtime.values

/**
 * A clickable reference to a single note. Rendered as the note's first
 * line (the [label]); clicking it opens the note's top-level ancestor
 * and scrolls to the referenced line. Use `link(note(id: "..."))` in
 * source.
 *
 * The [branchId] is the *target* — possibly a descendant — preserved
 * verbatim so the renderer can route via the navigation primitive,
 * which handles the ancestor walk and the scroll target.
 *
 * [branchId] is persisted on disk under the legacy key "noteId" (a holdover
 * from before the noteId/branchId distinction). serialize/deserialize below
 * preserve that on-disk key. See `docs/note-types.md` (Legacy on-disk field
 * names) for the full list of types with this discrepancy.
 */
data class LinkVal(
    val branchId: String,
    val label: String,
) : DslValue() {
    override val typeName: String = "link"

    /**
     * Plain-text rendering used when the directive isn't drawn by the
     * editor's custom renderer (serialization, conformance, view's
     * nested-directive text). Falls back to the branch id when the label
     * is empty so a placeholder is still visible in copy-out.
     */
    override fun toDisplayString(): String = label.ifEmpty { branchId }

    override fun serializeValue(): Any = mapOf(
        // On-disk key stays "noteId" for data compatibility; the value is a branchId.
        "noteId" to branchId,
        "label" to label,
    )

    companion object {
        fun deserialize(map: Map<String, Any?>): LinkVal = LinkVal(
            // On-disk key stays "noteId"; the value is a branchId.
            branchId = map["noteId"] as? String ?: "",
            label = map["label"] as? String ?: "",
        )
    }
}
