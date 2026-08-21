package org.alkaline.taskbrain.ui.currentnote.rendering

import org.alkaline.taskbrain.dsl.runtime.values.ButtonVal
import org.alkaline.taskbrain.dsl.ui.ButtonExecutionState

/**
 * Callbacks for directive interactions (tap, edit, view, refresh).
 * Bundled to reduce parameter sprawl across composable layers.
 *
 * Fields are nullable (consumers gate on non-null to decide whether an affordance is
 * live) but have NO defaults ON PURPOSE: the main editor and the embedded editor each
 * build their own bundle, and a silently-omitted field is a main/embedded parity hole
 * that compiles clean and only fails at runtime (this is exactly how the embedded
 * note-link `onNavigateToNote` gap shipped). Requiring every field forces each site to
 * declare its intent — a real handler, or an explicit `null` a reviewer can question —
 * and makes a newly-added field break every construction site until it's addressed. Use
 * [None] for hosts/previews that genuinely wire nothing.
 */
data class DirectiveCallbacks(
    val onDirectiveTap: ((directiveKey: String, sourceText: String) -> Unit)?,
    val onViewNoteTap: ((directiveKey: String, noteId: String, noteContent: String) -> Unit)?,
    val onViewEditDirective: ((directiveKey: String, sourceText: String) -> Unit)?,
    val onViewDirectiveRefresh: ((lineIndex: Int, directiveKey: String, sourceText: String, newText: String) -> Unit)?,
    val onViewDirectiveConfirm: ((lineIndex: Int, directiveKey: String, sourceText: String, newText: String) -> Unit)?,
    val onViewDirectiveCancel: ((lineIndex: Int, directiveKey: String, sourceText: String) -> Unit)?,
    /** Invoked when a link/view label is clicked. Opens the referenced
     *  note's top-level ancestor and scrolls to the referenced line. */
    val onNavigateToNote: ((noteId: String) -> Unit)?,
) {
    companion object {
        /** No directive interactions wired — for param defaults / previews / display-only hosts. */
        val None = DirectiveCallbacks(
            onDirectiveTap = null,
            onViewNoteTap = null,
            onViewEditDirective = null,
            onViewDirectiveRefresh = null,
            onViewDirectiveConfirm = null,
            onViewDirectiveCancel = null,
            onNavigateToNote = null,
        )
    }
}

/**
 * State and callbacks for button directives.
 * Bundled to reduce parameter sprawl across composable layers.
 *
 * No field defaults, for the same parity reason as [DirectiveCallbacks]; use [None].
 */
data class ButtonCallbacks(
    val onClick: ((directiveKey: String, buttonVal: ButtonVal, sourceText: String) -> Unit)?,
    val executionStates: Map<String, ButtonExecutionState>,
    val errors: Map<String, String>,
) {
    companion object {
        /** No button interaction wired — for param defaults / previews / display-only hosts. */
        val None = ButtonCallbacks(onClick = null, executionStates = emptyMap(), errors = emptyMap())
    }
}
