package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.FlattenContext
import org.alkaline.taskbrain.data.FlattenDetection
import org.alkaline.taskbrain.data.FlattenGuard
import org.alkaline.taskbrain.data.FlattenGuardStore

/** Per-line forensic dump for the live-op path: index, branchId, parent, content preview. */
internal fun dumpEditorLines(lines: List<LineState>, parents: List<String?>): String =
    lines.mapIndexed { i, l ->
        "  [$i] id=${l.branchIds.firstOrNull()} parent=${parents.getOrNull(i) ?: "-"} " +
            "'${l.text.replace("\t", "\\t").take(60)}'"
    }.joinToString("\n")

/**
 * Wire the flatten guard's live editor-op detection onto an [EditorState]: after a
 * structural op reassigns parents, re-nesting clears any prior acceptance, and an op
 * that collapses a nested note to flat records a detection and routes it to
 * [onDetected]. The forensic dumps are built ONLY when a flatten actually fires (the
 * cheap `isFlatten` predicate gates the hot per-keystroke path). Single-sourced across
 * the main editor and every embedded session, both of which differ only in the noteId
 * source and the prompt sink.
 */
internal fun EditorState.wireFlattenGuardEditOp(
    noteId: () -> String?,
    onDetected: (FlattenDetection) -> Unit,
) {
    onParentsReassigned = { before, after ->
        noteId()?.let { id ->
            if (FlattenGuard.distinctParentCount(after) >= 2) FlattenGuard.clearAccepted(id)
            if (!FlattenGuard.isAccepted(id) && FlattenGuard.isFlatten(before, after)) {
                FlattenGuard.detectFromParents(
                    before, after, id, FlattenContext.EDIT_OP,
                    dumpEditorLines(lines, before), dumpEditorLines(lines, after),
                )?.let { detection ->
                    FlattenGuardStore.record(detection)
                    onDetected(detection)
                }
            }
        }
    }
}
