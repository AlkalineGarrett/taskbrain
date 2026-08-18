package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import org.alkaline.taskbrain.data.FlattenContext

/**
 * The user-facing flatten-guard dialog: shown when a note's structure would collapse
 * to the top level (all nesting lost) — the recurring corruption. The guard has
 * already refused the write; this asks the user what to do.
 *
 * Options depend on [FlattenGuardPrompt.detection] context:
 *  - SAVE: "Save anyway" (persist the flat structure), "Close without save", "Cancel".
 *  - EDIT_OP / LOAD (no save in flight): "Keep editing", "Close without save".
 */
@Composable
fun FlattenGuardDialog(
    prompt: FlattenGuardPrompt,
    onDismiss: () -> Unit,
    onCloseWithoutSave: () -> Unit,
) {
    val isSave = prompt.detection.context == FlattenContext.SAVE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Note would lose all nesting") },
        text = {
            Text(
                "This ${if (isSave) "save" else "change"} would flatten the note — collapsing " +
                    "${prompt.detection.beforeParentCount} nested group(s) into a flat list with no " +
                    "indentation. This may be the note-flattening bug. The change has NOT been saved.",
            )
        },
        confirmButton = {
            if (isSave) {
                TextButton(onClick = {
                    prompt.onSaveAnyway?.invoke()
                    onDismiss()
                }) { Text("Save anyway") }
            } else {
                TextButton(onClick = onDismiss) { Text("Keep editing") }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onCloseWithoutSave) { Text("Close without save") }
                if (isSave) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        },
    )
}
