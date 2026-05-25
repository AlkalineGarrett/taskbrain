package org.alkaline.taskbrain.dsl.runtime

import org.alkaline.taskbrain.data.NoteBranch

/**
 * Represents a mutation that occurred during directive execution.
 * Used to propagate changes back to the ViewModel for cache and UI updates.
 */
data class NoteMutation(
    val noteId: String,
    val updatedNote: NoteBranch,
    val mutationType: MutationType,
    /** For CONTENT_APPENDED, the text that was appended (without leading newline) */
    val appendedText: String? = null
)

/**
 * Types of mutations that can occur during directive execution.
 */
enum class MutationType {
    /** NoteBranch path was changed */
    PATH_CHANGED,
    /** NoteBranch content was changed (includes name changes) */
    CONTENT_CHANGED,
    /** Content was appended to the note */
    CONTENT_APPENDED
}
