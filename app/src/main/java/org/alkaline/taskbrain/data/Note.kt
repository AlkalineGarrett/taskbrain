package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp

/**
 * The user-facing whole note. Reconstructed from a root [NoteBranch] plus
 * all of its descendants — what the user perceives as "a note" of one or
 * more lines.
 *
 * - [text] is the joined multi-line content (root branch's selfLine +
 *   every descendant's selfLine, joined with `\n`, with per-depth indents).
 *   Always populated.
 * - [lines] is the per-line projection (each line carries the branchId of
 *   the doc that backs it). `null` when the most recent reconstruction had
 *   to heal a structural issue (orphan ref dropped, stray child appended,
 *   cycle broken). Callers that need the heal-aware signal can also check
 *   [NoteStore.notesNeedingFix].
 *
 * Freshness: [text] advances optimistically via [NoteStore.updateNoteText]
 * (in-flight editor writes the save path applies before Firestore confirms).
 * [lines] lags — it is only recomputed by reconstruction, so for a brief
 * window after `updateNoteText` it reflects the previous structural layout.
 * Callers that need the post-edit lines should re-read via the editor's
 * own tracked lines, not via this field.
 *
 * IMPORTANT: Keep in sync with web Note.ts and docs/schema.md.
 */
data class Note(
    val id: String,
    val userId: String,
    val parentId: String?,
    val rootId: String?,
    val path: String,
    val text: String,
    val lines: List<NoteLine>?,
    val state: String?,
    /** Legacy completed preference, retained for first-open display-settings seeding. */
    val showCompleted: Boolean,
    val showActive: Boolean = true,
    val showFuture: Boolean = true,
    val showHidden: Boolean = true,
    val tags: List<String>,
    val onceCache: Map<String, Map<String, Any>>,
    val createdAt: Timestamp?,
    val updatedAt: Timestamp?,
    val deletionBatchId: String?,
    /**
     * Runtime-only marker (NEVER persisted / reconstructed — always false off the
     * data layer). True when this [Note] is a synthesized projection produced by a
     * DSL builtin — currently `hopper`, which returns a filtered subset of a real
     * note's lines. The view render path reads it to render the note READ-ONLY (a
     * save over the subset would soft-delete the filtered-out siblings), and Phase
     * 7's boundary-enforced editing will consult it per editor op. See `docs/hopper.md`.
     */
    val synthesized: Boolean = false,
)

/**
 * A line within a note tree at save time. [branchId] is always present —
 * a real Firestore document ID allocated when the line is created.
 * The save planner enforces this at runtime; the type system captures it
 * here so upstream paths can't silently produce nulls.
 */
fun Note.firstLine(): String = text.lineSequence().firstOrNull() ?: ""

/**
 * Project the subtree rooted at [branchId] within this note into a standalone
 * [Note], or null if [branchId] isn't a live line of this note's tree.
 *
 * The projection RE-ROOTS the subtree — its top line's [NoteLine.parentBranchId]
 * becomes null so it renders and edits as a note in its own right (depth 0) —
 * while the returned [Note] preserves the branch's REAL [Note.parentId] (its
 * parent in the full tree) and [Note.rootId] (the original root). The save path
 * reads those to graft the subtree back WITHOUT reparenting it to a root; see
 * `docs/hopper.md` and the `branch()` builtin.
 *
 * Pure over [Note.lines]: the subtree is the contiguous pre-order run of the
 * branch line plus every descendant (a line is in-subtree iff its parent is).
 * When [branchId] equals this note's own id it returns the whole note re-rooted
 * (so `branch(id: <root>)` ≡ `note(id: <root>)`).
 */
fun Note.extractSubtree(branchId: String): Note? {
    val lines = this.lines ?: return if (branchId == id) this else null
    val startIdx = lines.indexOfFirst { it.branchId == branchId }
    if (startIdx < 0) return null
    val realParent = lines[startIdx].parentBranchId
    // Collect the contiguous pre-order run: the branch line + every descendant.
    val subtreeIds = hashSetOf(branchId)
    val raw = ArrayList<NoteLine>()
    raw.add(lines[startIdx])
    for (i in startIdx + 1 until lines.size) {
        val line = lines[i]
        if (line.parentBranchId in subtreeIds) {
            raw.add(line)
            subtreeIds.add(line.branchId)
        } else break
    }
    // Re-root (top line's parent → null) AND re-tab: recompute each line's
    // leading-tab indent from its depth WITHIN the subtree, matching the
    // reconstruction convention (tabs = max(0, depth - 1); see
    // NoteReconstruction.renderChildrenOf). Without this the subtree would keep
    // its old, deeper indents and Note.text would disagree with the editor's
    // recomputed tab form — spuriously dirtying the session.
    val depthByBranch = HashMap<String, Int>()
    val sub = raw.mapIndexed { idx, line ->
        val depth = if (idx == 0) 0 else depthByBranch.getValue(line.parentBranchId!!) + 1
        depthByBranch[line.branchId] = depth
        line.copy(
            content = "\t".repeat(maxOf(0, depth - 1)) + line.content.trimStart('\t'),
            parentBranchId = if (idx == 0) null else line.parentBranchId,
        )
    }
    return copy(
        id = branchId,
        text = sub.joinToString("\n") { it.content },
        lines = sub,
        parentId = realParent,
        rootId = rootId ?: id,
    )
}
