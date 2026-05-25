package org.alkaline.taskbrain.data

/**
 * The top-level note to open ([rootId]) and the specific descendant to
 * scroll/focus once it loads ([targetId]). [targetId] equals [rootId] when
 * the target is itself a top-level note.
 */
data class NavigationTarget(val rootId: String, val targetId: String)

class InvalidNavigationTargetException(message: String, val noteId: String) : RuntimeException(message)

/**
 * Resolve a note id to a navigation target: the top-level ancestor to load
 * and the specific line to scroll to. Raises when either the target or its
 * root is missing or soft-deleted — both are user-visible "broken link"
 * conditions, so callers should surface the error rather than no-op.
 *
 * Every descendant stores [NoteBranch.rootId] directly, so this is a constant
 * pair of map lookups rather than a parent-chain walk.
 */
fun resolveNavigationTarget(noteId: String, lookup: (String) -> NoteBranch?): NavigationTarget {
    val target = lookup(noteId)
        ?: throw InvalidNavigationTargetException("Invalid note reference: $noteId", noteId)
    if (!isLive(target.state)) {
        throw InvalidNavigationTargetException("Reference to deleted note: $noteId", noteId)
    }
    val rootId = target.rootId ?: target.id
    if (rootId == noteId) return NavigationTarget(rootId, noteId)
    val root = lookup(rootId)
        ?: throw InvalidNavigationTargetException("Reference root missing: $rootId (target $noteId)", noteId)
    if (!isLive(root.state)) {
        throw InvalidNavigationTargetException("Reference root deleted: $rootId (target $noteId)", noteId)
    }
    return NavigationTarget(rootId, noteId)
}
