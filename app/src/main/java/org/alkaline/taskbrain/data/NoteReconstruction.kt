package org.alkaline.taskbrain.data

import android.util.Log

/**
 * Pure functions for reconstructing note content from raw Firestore documents.
 * Extracted from NoteStore for testability.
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
    val notes: List<NoteBranch>,
    val notesNeedingFix: Set<String>,
)

/**
 * Rebuild all top-level notes with content reconstructed from their
 * parentId-linked descendants.
 */
fun rebuildAllNotes(branches: Map<String, NoteBranch>): RebuildResult {
    val childrenByParent = indexChildrenByParent(branches)
    val needsFix = mutableSetOf<String>()
    val notes = mutableListOf<NoteBranch>()
    for (note in branches.values) {
        if (note.parentId != null) continue
        val (reconstructed, fixed) = reconstructNoteContent(note, branches, childrenByParent)
        notes.add(reconstructed)
        if (fixed) needsFix.add(note.id)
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
    currentReconstructed: List<NoteBranch>,
    affectedRootIds: Set<String>,
    branches: Map<String, NoteBranch>
): RebuildResult {
    val childrenByParent = indexChildrenByParent(branches)
    var changed = false
    val newNotes = currentReconstructed.toMutableList()
    val needsFix = mutableSetOf<String>()

    for (rootId in affectedRootIds) {
        val rootNote = branches[rootId]
        if (rootNote == null || rootNote.parentId != null) {
            val idx = newNotes.indexOfFirst { it.id == rootId }
            if (idx >= 0) {
                newNotes.removeAt(idx)
                changed = true
            }
            continue
        }

        val (reconstructed, fixed) = reconstructNoteContent(rootNote, branches, childrenByParent)
        if (fixed) needsFix.add(rootId)
        val idx = newNotes.indexOfFirst { it.id == rootId }
        if (idx >= 0) {
            newNotes[idx] = reconstructed
            changed = true
        } else {
            newNotes.add(reconstructed)
            changed = true
        }
    }

    return RebuildResult(
        notes = if (changed) newNotes else currentReconstructed,
        notesNeedingFix = needsFix,
    )
}

/**
 * Reconstruct a note by walking the parentId tree.
 *
 * Ordering: each parent renders its [NoteBranch.children] entries in declared
 * order. Stray children (same parentId but absent from children)
 * are appended at the parent's child level after declared entries — the
 * parent has no ordering information for them. Orphan children entries
 * (IDs not in branches, deleted, or parented elsewhere) are dropped.
 *
 * Returns the per-line structure (content + noteId) and a flag indicating
 * whether any fix was applied (stray appended or orphan dropped). This is
 * the primitive the live editor uses via [NoteStore.getNoteLinesById];
 * [reconstructNoteContent] composes it into a joined-content NoteBranch.
 */
fun reconstructNoteLines(
    note: NoteBranch,
    branches: Map<String, NoteBranch>,
    childrenByParent: Map<String, List<NoteBranch>>,
): Pair<List<NoteLine>, Boolean> {
    val hasRealChildren = childrenByParent[note.id]?.isNotEmpty() == true
    if (note.children.isEmpty() && !hasRealChildren) {
        return listOf(NoteLine(note.selfLine, note.id)) to false
    }

    val lines = mutableListOf(NoteLine(note.selfLine, note.id))
    val visited = hashSetOf(note.id)
    val fixed = renderChildrenOf(
        parent = note,
        branches = branches,
        childrenByParent = childrenByParent,
        lines = lines,
        childDepth = 0,
        visited = visited,
    )

    if (lines.size == 1 && note.children.isNotEmpty()) {
        val diagnosis = note.children.joinToString(", ") { id ->
            val child = branches[id]
            when {
                id.isEmpty() -> "<empty-string>"
                child == null -> "$id=absent"
                !isLive(child.state) -> "$id=${child.state ?: "deleted"}"
                child.parentId != note.id ->
                    "$id=mis-parented(parentId=${child.parentId})"
                else -> "$id=ok?"
            }
        }
        Log.w(
            TAG,
            "reconstructNoteLines: note ${note.id} has ${note.children.size} " +
                "declared children but rendered zero — ${diagnosis}. " +
                "strays=${childrenByParent[note.id]?.size ?: 0}, " +
                "rootContent='${note.selfLine.take(40)}'"
        )
    }
    return lines to fixed
}

/**
 * Thin wrapper around [reconstructNoteLines] that joins the lines into a
 * single [NoteBranch.selfLine] string. Preserves reference identity when the join
 * produces the original content, so callers' change-detection (e.g.,
 * [rebuildAffectedNotes]' unaffected-by-reference check) continues to work.
 */
fun reconstructNoteContent(
    note: NoteBranch,
    branches: Map<String, NoteBranch>,
    childrenByParent: Map<String, List<NoteBranch>>,
): Pair<NoteBranch, Boolean> {
    val (lines, fixed) = reconstructNoteLines(note, branches, childrenByParent)
    val joined = lines.joinToString("\n") { it.content }
    val result = if (joined == note.selfLine) note else note.copy(selfLine = joined)
    return result to fixed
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
                    "data corruption (post-migration, every line must have a real noteId). " +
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
        lines.add(NoteLine(childPrefix + child.selfLine, child.id))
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
        lines.add(NoteLine(childPrefix + stray.selfLine, stray.id))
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
    for (note in branches.values) {
        val parentId = note.parentId ?: continue
        val include = isLive(note.state) ||
            (includeDeletedBatchId != null &&
                note.state == NoteState.DELETED &&
                note.deletionBatchId == includeDeletedBatchId)
        if (!include) continue
        result.getOrPut(parentId) { mutableListOf() }.add(note)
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
