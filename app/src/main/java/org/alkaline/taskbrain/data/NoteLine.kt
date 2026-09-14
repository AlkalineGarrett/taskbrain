package org.alkaline.taskbrain.data

/**
 * A line within a note tree at save time. [branchId] is always present —
 * a real Firestore document ID allocated when the line is created.
 * The save planner enforces this at runtime; the type system captures it
 * here so upstream paths can't silently produce nulls.
 */
data class HistoryChange(val entry: LineHistoryEntry, val remove: Boolean = false)

data class NoteLine(
    val content: String,
    val branchId: String,
    /**
     * the line's structural parent branchId (immediate parent's head), or
     * null for the root line. Populated by reconstruction from the stored
     * `parentId` tree; seeds `LineState.parentBranchId` at editor init so depth
     * comes from structure, not tabs.
     *
     * Cross-platform mirror: web/src/data/Note.ts (NoteLine.parentBranchId).
     */
    val parentBranchId: String? = null,
    /**
     * flip plumbing: the line's structural parent as an index into the
     * same line array (planSave's `parentOfLine` convention -- 0 = note root).
     * Populated by `resolveBranchIds` from the editor's `parentBranchId` chain
     * when the caller supplies it; null for non-editor callers so `planSave`
     * skips the pointer cross-check for them. Positional so it survives
     * `resolveBranchIds`'s id remap. See `structuralParentIndices`.
     *
     * Cross-platform mirror: web/src/data/Note.ts.
     */
    val parentIndex: Int? = null,
    /** Save-only occurrence write, committed with the backing branch. */
    val historyChange: HistoryChange? = null,
)

/**
 * A structural fingerprint of a note's lines: per line, the tab-free text paired
 * with its structural parent (`parentBranchId`).
 *
 * The canonical way to decide whether a loaded/echoed state differs from what the
 * editor shows (see `docs/note-types.md` Anti-pattern 5), so a note's own save
 * echo doesn't trigger a spurious reload (rebuild → dropped editor focus). Pairs
 * with `EditorState.structuralSignature()` (identical shape) for store-vs-editor
 * compares. Two subtleties it handles that a joined-string compare does NOT:
 * - **Tabs:** reconstruction re-prefixes outline depth as leading tabs into
 * `content`, but the editor (and its save payload) is tab-free (, the
 * flip). `trimStart('\t')` normalizes both to the tab-free form.
 * - **Structure:** depth is derived from `parentBranchId` (one valid depth per
 * direct parent), so comparing the parent directly catches an external indent
 * OR a same-depth reparent — which a tab-stripped text compare would miss.
 * Cross-platform mirror: `web/src/data/Note.ts` `structuralSignature`.
 */
internal fun List<NoteLine>.structuralSignature(): List<Pair<String, String?>> =
    mapIndexed { i, line ->
        // Normalize the parent to a real head branchId across the NoteLine sources,
        // which encode structure differently: reconstruction sets `parentBranchId`
        // (leaves `parentIndex` null); the editor's save payload (toNoteLines) sets
        // `parentIndex` (0 = note root) and leaves `parentBranchId` null. For the
        // index form, index 0 means "child of root" for a non-root line (→ the root
        // line's branchId, matching what the editor stores) and "is root" for line 0
        // (→ null). parentIndex is always < i (forward/cyclic pointers collapsed to
        // 0 by structuralParentIndices), so the lookup is well-defined.
        val parent = line.parentBranchId
            ?: line.parentIndex?.let { pi -> if (i == 0) null else getOrNull(pi)?.branchId }
        line.content.trimStart('\t') to parent
    }
