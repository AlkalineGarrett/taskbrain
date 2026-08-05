package org.alkaline.taskbrain.data

/**
 * A line within a note tree at save time. [branchId] is always present —
 * either a real Firestore doc id or a sentinel ("new line, allocate fresh").
 * The save planner enforces this at runtime; the type system captures it
 * here so upstream paths can't silently produce nulls.
 */
data class NoteLine(
    val content: String,
    val branchId: String,
    /**
     * Phase 6: the line's structural parent branchId (immediate parent's head), or
     * null for the root line. Populated by reconstruction from the stored
     * `parentId` tree; seeds `LineState.parentBranchId` at editor init so depth
     * comes from structure, not tabs.
     *
     * Cross-platform mirror: web/src/data/Note.ts (NoteLine.parentBranchId).
     */
    val parentBranchId: String? = null,
    /**
     * Phase 6 flip plumbing: the line's structural parent as an index into the
     * same line array (planSave's `parentOfLine` convention -- 0 = note root).
     * Populated by `resolveBranchIds` from the editor's `parentBranchId` chain
     * when the caller supplies it; null for non-editor callers so `planSave`
     * skips the pointer cross-check for them. Positional so it survives
     * `resolveBranchIds`'s id remap. See `structuralParentIndices`.
     *
     * Cross-platform mirror: web/src/data/Note.ts.
     */
    val parentIndex: Int? = null,
)
