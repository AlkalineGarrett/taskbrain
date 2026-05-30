package org.alkaline.taskbrain.data

/**
 * The top-level note to open ([noteId]) and the specific descendant to
 * scroll/focus once it loads ([targetBranchId]). [targetBranchId] equals [noteId] when
 * the target is itself a top-level note.
 */
data class NavigationTarget(val noteId: String, val targetBranchId: String)

class InvalidNavigationTargetException(message: String, val branchId: String) : RuntimeException(message)

/**
 * Resolve a note id to a navigation target: the top-level ancestor to load
 * and the specific line to scroll to. Raises when either the target or its
 * root is missing or soft-deleted — both are user-visible "broken link"
 * conditions, so callers should surface the error rather than no-op.
 *
 * Every descendant stores [NoteBranch.rootId] directly, so this is a constant
 * pair of map lookups rather than a parent-chain walk.
 */
fun resolveNavigationTarget(targetBranchId: String, lookup: (String) -> NoteBranch?): NavigationTarget {
    val target = lookup(targetBranchId)
        ?: throw InvalidNavigationTargetException("Invalid note reference: $targetBranchId", targetBranchId)
    if (!isLive(target.state)) {
        throw InvalidNavigationTargetException("Reference to deleted note: $targetBranchId", targetBranchId)
    }
    val rootId = target.rootId ?: target.id
    if (rootId == targetBranchId) return NavigationTarget(rootId, targetBranchId)
    val root = lookup(rootId)
        ?: throw InvalidNavigationTargetException("Reference root missing: $rootId (target $targetBranchId)", targetBranchId)
    if (!isLive(root.state)) {
        throw InvalidNavigationTargetException("Reference root deleted: $rootId (target $targetBranchId)", targetBranchId)
    }
    return NavigationTarget(rootId, targetBranchId)
}
