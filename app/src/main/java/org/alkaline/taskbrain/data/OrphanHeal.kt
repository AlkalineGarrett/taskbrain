package org.alkaline.taskbrain.data

/**
 * Concurrent-edit auto-heal ownership check.
 *
 * When two clients add a line under the same parent at the same time, one client's
 * whole-array write to the parent's `children` overwrites the other's (last-write-
 * wins on the field). The overwritten client's new line falls out of `children`
 * but keeps its `parentId` -- reconstruction still shows it (a "stray") and flags
 * the note needs-fix.
 *
 * The client whose line was dropped is, by construction, the ORIGINATOR of that
 * stray, and its editor still holds the line in the position it intended. This
 * check returns true for exactly that client: some editor line's branch has a
 * `parentId` pointing into the tree, but the parent's `children` doesn't list it.
 * Such a client should re-save (its normal 3-way merge re-links the line in its
 * editor position). Peers that never had the line don't match, so they leave it
 * alone -- which is what makes the heal converge instead of ping-pong.
 *
 * Cross-platform mirror: web/src/data/OrphanHeal.ts.
 */
fun editorOwnsOrphan(
    lineBranchIds: List<String>,
    getBranch: (String) -> NoteBranch?,
): Boolean {
    for (id in lineBranchIds) {
        if (id.isEmpty()) continue
        val branch = getBranch(id) ?: continue // root line / branch not yet persisted
        val parentId = branch.parentId ?: continue
        val parent = getBranch(parentId) ?: continue
        if (id !in parent.children) return true
    }
    return false
}
