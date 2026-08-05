package org.alkaline.taskbrain.data

import android.util.Log

/**
 * Pure functions for reconstructing top-level user-facing [Note] values
 * from Firestore's tree of [NoteBranch] documents. Extracted from NoteStore
 * for testability.
 *
 * Reconstruction walks the parentId tree (not rootId) so it auto-heals
 * data inconsistencies: stray children reachable via parentId that the
 * parent's [NoteBranch.children] forgot about get appended at the end, and
 * orphan references in [NoteBranch.children] (IDs not in branches, deleted, or
 * parented elsewhere) are dropped. Roots whose content required a fix are
 * reported via [RebuildResult.notesNeedingFix]; saving the note writes the
 * healed state back to Firestore.
 */

private const val TAG = "NoteReconstruction"

/**
 * Result of a rebuild pass.
 *
 * [notesNeedingFix] holds top-level note IDs whose reconstruction had to
 * auto-heal a discrepancy (orphan ref dropped or stray child appended).
 * These notes display with healed content; the UI should prompt a save.
 */
data class RebuildResult(
    val notes: List<Note>,
    val notesNeedingFix: Set<String>,
)

/**
 * Rebuild all top-level notes with content reconstructed from their
 * parentId-linked descendants.
 */
fun rebuildAllNotes(branches: Map<String, NoteBranch>): RebuildResult {
    val childrenByParent = indexChildrenByParent(branches)
    val needsFix = mutableSetOf<String>()
    val notes = mutableListOf<Note>()
    for (branch in branches.values) {
        if (branch.parentId != null) continue
        val (note, fixed) = reconstructNote(branch, branches, childrenByParent)
        notes.add(note)
        if (fixed) needsFix.add(branch.id)
    }
    return RebuildResult(notes, needsFix)
}

/**
 * Rebuild only the top-level notes whose trees were affected by changes.
 * Returns a new list with affected notes updated; unaffected notes preserved
 * by reference. [RebuildResult.notesNeedingFix] reflects only the affected
 * roots — callers merge with previously-known needsFix state themselves.
 */
fun rebuildAffectedNotes(
    currentReconstructed: List<Note>,
    affectedRootIds: Set<String>,
    branches: Map<String, NoteBranch>
): RebuildResult {
    val childrenByParent = indexChildrenByParent(branches)
    var changed = false
    val newNotes = currentReconstructed.toMutableList()
    val needsFix = mutableSetOf<String>()

    for (rootId in affectedRootIds) {
        val rootBranch = branches[rootId]
        if (rootBranch == null || rootBranch.parentId != null) {
            val idx = newNotes.indexOfFirst { it.id == rootId }
            if (idx >= 0) {
                newNotes.removeAt(idx)
                changed = true
            }
            continue
        }

        val (note, fixed) = reconstructNote(rootBranch, branches, childrenByParent)
        if (fixed) needsFix.add(rootId)
        val idx = newNotes.indexOfFirst { it.id == rootId }
        if (idx >= 0) {
            newNotes[idx] = note
            changed = true
        } else {
            newNotes.add(note)
            changed = true
        }
    }

    return RebuildResult(
        notes = if (changed) newNotes else currentReconstructed,
        notesNeedingFix = needsFix,
    )
}

/**
 * Reconstruct the per-line list for a root [NoteBranch] by walking the
 * parentId tree.
 *
 * Ordering: each parent renders its [NoteBranch.children] entries in declared
 * order. Stray children (same parentId but absent from children)
 * are appended at the parent's child level after declared entries — the
 * parent has no ordering information for them. Orphan children entries
 * (IDs not in branches, deleted, or parented elsewhere) are dropped.
 *
 * Returns the per-line structure (content + branchId) and a flag indicating
 * whether any fix was applied (stray appended or orphan dropped). The
 * primitive that [reconstructNote] composes into a [Note] (with `text`
 * joining the lines and `lines` nulled out when `fixed` is true).
 */
fun reconstructNoteLines(
    branch: NoteBranch,
    branches: Map<String, NoteBranch>,
    childrenByParent: Map<String, List<NoteBranch>>,
): Pair<List<NoteLine>, Boolean> {
    val hasRealChildren = childrenByParent[branch.id]?.isNotEmpty() == true
    if (branch.children.isEmpty() && !hasRealChildren) {
        return listOf(NoteLine(branch.selfLine, branch.id)) to false
    }

    val lines = mutableListOf(NoteLine(branch.selfLine, branch.id))
    val visited = hashSetOf(branch.id)
    val fixed = renderChildrenOf(
        parent = branch,
        branches = branches,
        childrenByParent = childrenByParent,
        lines = lines,
        childDepth = 0,
        visited = visited,
    )

    if (lines.size == 1 && branch.children.isNotEmpty()) {
        val diagnosis = branch.children.joinToString(", ") { id ->
            val child = branches[id]
            when {
                id.isEmpty() -> "<empty-string>"
                child == null -> "$id=absent"
                !isLive(child.state) -> "$id=${child.state ?: "deleted"}"
                child.parentId != branch.id ->
                    "$id=mis-parented(parentId=${child.parentId})"
                else -> "$id=ok?"
            }
        }
        Log.w(
            TAG,
            "reconstructNoteLines: branch ${branch.id} has ${branch.children.size} " +
                "declared children but rendered zero — ${diagnosis}. " +
                "strays=${childrenByParent[branch.id]?.size ?: 0}, " +
                "rootContent='${branch.selfLine.take(40)}'"
        )
    }
    return lines to fixed
}

/**
 * Build a user-facing [Note] from a root [NoteBranch]. `text` is the joined
 * multi-line content (always populated, even when healing was required).
 * `lines` is the per-line list (null when reconstruction had to heal a
 * structural issue — mirrors the legacy `getNoteLinesById` null-on-fix
 * contract so editor / save callers can route to the authoritative
 * Firestore one-shot path).
 */
fun reconstructNote(
    branch: NoteBranch,
    branches: Map<String, NoteBranch>,
    childrenByParent: Map<String, List<NoteBranch>>,
): Pair<Note, Boolean> {
    val (lines, fixed) = reconstructNoteLines(branch, branches, childrenByParent)
    val text = lines.joinToString("\n") { it.content }
    val note = Note(
        id = branch.id,
        userId = branch.userId,
        parentId = branch.parentId,
        rootId = branch.rootId,
        path = branch.path,
        text = text,
        lines = if (fixed) null else lines,
        state = branch.state,
        showCompleted = branch.showCompleted,
        tags = branch.tags,
        onceCache = branch.onceCache,
        createdAt = branch.createdAt,
        updatedAt = branch.updatedAt,
        deletionBatchId = branch.deletionBatchId,
    )
    return note to fixed
}

/**
 * Renders all children of [parent] into [lines] at [childDepth] tabs of indent.
 * Returns true if any fix was applied at this level or deeper.
 */
private fun renderChildrenOf(
    parent: NoteBranch,
    branches: Map<String, NoteBranch>,
    childrenByParent: Map<String, List<NoteBranch>>,
    lines: MutableList<NoteLine>,
    childDepth: Int,
    visited: MutableSet<String>,
): Boolean {
    var fixed = false
    val childPrefix = "\t".repeat(childDepth)
    val placed = mutableSetOf<String>()

    // When the parent is itself deleted, accept children that were deleted
    // in the same batch — they were live at the moment of the delete and
    // are part of this note's structure-as-it-was. Older-deleted children
    // (different batchId) are excluded since they weren't in the note when
    // it was deleted. When the parent is live, only LIVE children render.
    val parentDeleted = !isLive(parent.state)
    val parentBatchId = parent.deletionBatchId
    fun acceptable(child: NoteBranch): Boolean {
        if (isLive(child.state)) return true
        if (!parentDeleted) return false
        if (child.state != NoteState.DELETED) return false
        return parentBatchId != null && child.deletionBatchId == parentBatchId
    }

    // Declared order from children.
    for (childId in parent.children) {
        if (childId.isEmpty()) {
            fixed = true
            Log.e(
                TAG,
                "reconstructNoteLines: empty-string entry in children of ${parent.id} — " +
                    "data corruption (post-migration, every line must have a real branchId). " +
                    "parentContent='${parent.selfLine.take(40)}'"
            )
            continue
        }
        val child = branches[childId]
        if (child == null || !acceptable(child) || child.parentId != parent.id) {
            fixed = true
            Log.w(
                TAG,
                "reconstructNoteLines: dropping orphan ref $childId from parent ${parent.id} " +
                    "(missing/deleted/cut-deleted/mis-parented). parentContent='${parent.selfLine.take(40)}'"
            )
            continue
        }
        if (!visited.add(child.id)) {
            fixed = true
            continue
        }
        // Defensive strip-on-read: depth comes from the tree (childPrefix); a
        // legacy/buggy tab-prefixed selfLine would otherwise render double-tabbed.
        // Saves already strip tabs from selfLine, so live data should be clean.
        lines.add(NoteLine(childPrefix + child.selfLine.trimStart('\t'), child.id, parentBranchId = parent.id))
        placed.add(child.id)
        if (renderChildrenOf(child, branches, childrenByParent, lines, childDepth + 1, visited)) {
            fixed = true
        }
    }

    // Strays: children linked via parentId but absent from children.
    // Append after declared entries — parent has no order information for them.
    val direct = childrenByParent[parent.id].orEmpty()
    for (stray in direct) {
        if (stray.id in placed) continue
        if (!acceptable(stray)) continue
        if (!visited.add(stray.id)) continue
        fixed = true
        Log.w(
            TAG,
            "reconstructNoteLines: appending stray child ${stray.id} to parent ${parent.id} " +
                "(parentId points here but id not in children). " +
                "strayContent='${stray.selfLine.take(40)}'"
        )
        lines.add(NoteLine(childPrefix + stray.selfLine.trimStart('\t'), stray.id, parentBranchId = parent.id))
        placed.add(stray.id)
        renderChildrenOf(stray, branches, childrenByParent, lines, childDepth + 1, visited)
    }

    return fixed
}

/**
 * Group notes by their parentId. Live children are always included.
 * If [includeDeletedBatchId] is non-null, also include DELETED children
 * whose `deletionBatchId` matches — used by reconstruction so deleted
 * parents can render the children they were deleted with.
 */
fun indexChildrenByParent(
    branches: Map<String, NoteBranch>,
    includeDeletedBatchId: String? = null,
): Map<String, List<NoteBranch>> {
    val result = mutableMapOf<String, MutableList<NoteBranch>>()
    for (branch in branches.values) {
        val parentId = branch.parentId ?: continue
        val include = isLive(branch.state) ||
            (includeDeletedBatchId != null &&
                branch.state == NoteState.DELETED &&
                branch.deletionBatchId == includeDeletedBatchId)
        if (!include) continue
        result.getOrPut(parentId) { mutableListOf() }.add(branch)
    }
    return result
}

/**
 * IDs of all non-deleted notes whose [NoteBranch.rootId] matches [noteId].
 * Pure function extracted from NoteStore for testability.
 */
fun descendantIdsOf(
    noteId: String,
    branches: Map<String, NoteBranch>,
    includeDeleted: Boolean = false
): Set<String> =
    branches.values
        .filter { it.rootId == noteId && (includeDeleted || isLive(it.state)) }
        .map { it.id }
        .toSet()
