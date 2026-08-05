package org.alkaline.taskbrain.ui.currentnote.undo

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.AlarmStage

/**
 * Snapshot of editor state for undo/redo operations.
 * Captures the full state at an undo boundary.
 */
data class UndoSnapshot(
    val lineContents: List<String>,
    /**
     * Stable id ([LineState.effectiveId]) of the focused line. Primary on
     * restore. [focusedLineIndex] is the positional fallback: a line with no
     * branchId yet carries a `tempId` effectiveId, and restore mints fresh
     * tempIds, so such an id won't resolve in the rebuilt list — then the
     * clamped index is used.
     */
    val focusedLineId: String,
    val focusedLineIndex: Int,
    val cursorPosition: Int,
    val createdAlarm: AlarmSnapshot? = null,
    val lineBranchIds: List<List<String>> = emptyList(),
    /**
     * Per-line structural parent ([LineState.parentBranchId]) at capture time.
     * Restored directly — depth no longer lives in [lineContents] tabs (Phase 6).
     */
    val lineParentBranchIds: List<String?> = emptyList()
)

/**
 * Snapshot of alarm data for undo/redo.
 * Stores all data needed to recreate an alarm on redo.
 */
data class AlarmSnapshot(
    val id: String,
    val branchId: String,
    val lineContent: String,
    val dueTime: Timestamp?,
    val stages: List<AlarmStage>
)
