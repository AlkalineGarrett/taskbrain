package org.alkaline.taskbrain.dsl.runtime.values

/**
 * A clickable reference to a single note. Rendered as the note's first
 * line (the [label]); clicking it opens the note's top-level ancestor
 * and scrolls to the referenced line. Use `link(note(id: "..."))` in
 * source.
 *
 * The [noteId] is the *target* — possibly a descendant — preserved
 * verbatim so the renderer can route via the navigation primitive,
 * which handles the ancestor walk and the scroll target.
 */
data class LinkVal(
    val noteId: String,
    val label: String,
) : DslValue() {
    override val typeName: String = "link"

    /**
     * Plain-text rendering used when the directive isn't drawn by the
     * editor's custom renderer (serialization, conformance, view's
     * nested-directive text). Falls back to the note id when the label
     * is empty so a placeholder is still visible in copy-out.
     */
    override fun toDisplayString(): String = label.ifEmpty { noteId }

    override fun serializeValue(): Any = mapOf(
        "noteId" to noteId,
        "label" to label,
    )

    companion object {
        fun deserialize(map: Map<String, Any?>): LinkVal = LinkVal(
            noteId = map["noteId"] as? String ?: "",
            label = map["label"] as? String ?: "",
        )
    }
}
