package org.alkaline.taskbrain.data

import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.deriveParentBranchIds

/**
 * Phase 6 verification: compare the hierarchy **stored in Firestore**
 * (`NoteBranch.parentId`) against the hierarchy the **tab layout** implies for the
 * same reconstructed note.
 *
 * Why this exists: `parentBranchId` is seeded and re-derived from tabs at six
 * sites (load, paste, undo, agent-rewrite, id-remap, directive append). At those
 * sites the dual-write oracle compares the tab derivation *against itself*, so it
 * can never fail -- the pointer carries no independent information. The stored
 * tree is the only genuinely independent source available, and it is the source
 * the editor will read from after the flip. Comparing the two answers the actual
 * question: *would switching readers to the structural pointer change the tree we
 * persist?*
 *
 * Read-only. Nothing here mutates editor or store state.
 *
 * Cross-platform mirror: web/src/data/StoredHierarchyCheck.ts.
 */
data class StoredHierarchyMismatch(
    val index: Int,
    val branchId: String,
    /** `NoteBranch.parentId` as stored in Firestore (null for the note root). */
    val storedParentId: String?,
    /** Parent head branchId implied by the leading tabs of the reconstructed lines. */
    val tabParentId: String?,
)

/**
 * @param lines reconstructed editor lines, in order (line 0 is the note root)
 * @param storedParentOf resolves a branchId to its stored `parentId`. Return
 *        [NOT_LOADED] for a branch that isn't loaded; it is skipped rather than
 *        reported (an absent branch is a load-timing artifact, not a hierarchy bug).
 */
fun compareStoredHierarchyToTabs(
    lines: List<LineState>,
    storedParentOf: (String) -> StoredParent,
): List<StoredHierarchyMismatch> {
    val tabParents = deriveParentBranchIds(lines)
    val out = mutableListOf<StoredHierarchyMismatch>()
    // Line 0 is the note root: its stored parentId points outside this note (or is
    // null), and the tab derivation defines it as null. Not comparable -- skip.
    for (i in 1 until lines.size) {
        val branchId = lines[i].branchIds.firstOrNull() ?: continue
        val stored = storedParentOf(branchId)
        if (stored is StoredParent.NotLoaded) continue
        val storedParentId = (stored as StoredParent.Known).parentId
        val tabParentId = tabParents[i]
        if (storedParentId != tabParentId) {
            out.add(StoredHierarchyMismatch(i, branchId, storedParentId, tabParentId))
        }
    }
    return out
}

/** Distinguishes "branch absent from the store" from "branch has a null parent". */
sealed interface StoredParent {
    data class Known(val parentId: String?) : StoredParent
    data object NotLoaded : StoredParent
}
