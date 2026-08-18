package org.alkaline.taskbrain.data

/**
 * Guard against the recurring, non-deterministic "flatten" corruption: a note whose
 * whole tree collapses to the top level (every line reparented to the root, all
 * nesting lost). We can't yet root-cause it, so we detect it at the boundaries
 * (save / live editor op / load), refuse to persist it, and record a diagnostic.
 *
 * Trigger predicate (see docs + the plan): a "parent" is any line that has >= 1
 * child, i.e. any branchId referenced as some line's normalized parent (the ROOT
 * line counts — it is the note's first content line and has children). Fire when:
 *   distinctParents(before) >= 2  AND  distinctParents(after) <= 1
 * i.e. the note had real nesting (root + >=1 deeper parent) and is now flat.
 *
 * Worked example — `parent -> child -> grandchild` (only 3 lines): normalized
 * parents are `[null, parent, child]`, so distinctParents = {parent, child} = 2 and
 * it fires (both `parent` and `child` have a child). The minimal `[parent, child]`
 * (no grandchild) is {parent} = 1 and does NOT fire (already flat).
 *
 * Cross-platform mirror: web/src/data/flattenGuard.ts.
 */
object FlattenGuard {

    /**
     * Count of distinct lines that have >= 1 child. Operates on the normalized
     * parent-branchId per line (null for the root line / a line with no parent).
     */
    fun distinctParentCount(normalizedParents: List<String?>): Int =
        normalizedParents.filterNotNull().toSet().size

    /**
     * The core predicate on normalized parent lists. `before`/`after` are each the
     * per-line normalized parent branchId (null = root / parentless).
     */
    fun isFlatten(beforeParents: List<String?>, afterParents: List<String?>): Boolean =
        distinctParentCount(beforeParents) >= 2 && distinctParentCount(afterParents) <= 1

    /** Distinct parents implied by an edit-session children snapshot: docs that have >= 1 child. */
    fun parentCountFromChildrenBases(childrenBases: Map<String, List<String>>): Int =
        childrenBases.count { it.value.isNotEmpty() }

    // Notes the user has accepted as intentionally flat (dismissed the dialog with
    // anything but "close without save"). While accepted, the guard skips the note —
    // no dialog, and saves persist it — until it's re-nested or the editor leaves it.
    // In-memory + session-scoped: a fresh app run re-evaluates.
    private val accepted = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun acceptFlatten(noteId: String) { accepted.add(noteId) }
    fun clearAccepted(noteId: String) { accepted.remove(noteId) }
    fun isAccepted(noteId: String): Boolean = accepted.contains(noteId)

    /**
     * Detect a flatten directly from before/after normalized parent lists (the live
     * editor-op path — `EditorState.onParentsReassigned`). Returns null unless the op
     * collapsed a >= 2-parent structure to flat.
     */
    fun detectFromParents(
        before: List<String?>,
        after: List<String?>,
        noteId: String,
        context: FlattenContext,
        beforeDump: String? = null,
        afterDump: String? = null,
    ): FlattenDetection? {
        if (!isFlatten(before, after)) return null
        return FlattenDetection(
            noteId = noteId,
            context = context,
            beforeParentCount = distinctParentCount(before),
            afterParentCount = distinctParentCount(after),
            beforeDump = beforeDump ?: "  parents: ${before.filterNotNull().toSet()}",
            afterDump = afterDump ?: "  parents: ${after.filterNotNull().toSet()}",
        )
    }

    /**
     * Save-boundary detection, comparing per-doc children snapshots. `before` is the
     * edit session's pre-edit baseline ([childrenBases], immune to optimistic in-
     * memory writes); `after` is the save planner's FINAL merged structure
     * ([SavePlan.postSaveChildren]) — NOT the raw save payload, so a legitimate
     * partial save whose concurrent descendants are re-linked (stray merge) is not
     * mistaken for a flatten.
     */
    fun detectSaveByChildren(
        before: Map<String, List<String>>,
        after: Map<String, List<String>>,
        noteId: String,
        beforeDump: String? = null,
        afterDump: String? = null,
    ): FlattenDetection? {
        val beforeCount = parentCountFromChildrenBases(before)
        val afterCount = parentCountFromChildrenBases(after)
        if (beforeCount < 2 || afterCount > 1) return null
        return FlattenDetection(
            noteId = noteId,
            context = FlattenContext.SAVE,
            beforeParentCount = beforeCount,
            afterParentCount = afterCount,
            beforeDump = beforeDump ?: dumpChildren(before),
            afterDump = afterDump ?: dumpChildren(after),
        )
    }

    /** Per-line forensic dump: index, branchId, both parent encodings, content preview. */
    fun dumpNoteLines(lines: List<NoteLine>): String =
        lines.mapIndexed { i, l ->
            "  [$i] id=${l.branchId} pIdx=${l.parentIndex} pBid=${l.parentBranchId ?: "-"} " +
                "'${l.content.replace("\t", "\\t").take(60)}'"
        }.joinToString("\n").ifEmpty { "  (no lines)" }

    fun dumpChildren(children: Map<String, List<String>>): String =
        children.entries.filter { it.value.isNotEmpty() }
            .joinToString("\n") { (id, kids) -> "  $id -> ${kids.joinToString(",")}" }
            .ifEmpty { "  (no parents)" }
}

/** Where the guard fired. Persisted with each record; drives the dialog's options. */
enum class FlattenContext { SAVE, EDIT_OP, LOAD }

/**
 * One detected flatten. Carries enough to render the user dialog (context, note) and
 * the thorough diagnostic ([summary] / [detail]).
 */
data class FlattenDetection(
    val noteId: String,
    val context: FlattenContext,
    val beforeParentCount: Int,
    val afterParentCount: Int,
    /** Human-readable dump of the before structure (line/parent list or children snapshot). */
    val beforeDump: String,
    /** Human-readable dump of the after structure. */
    val afterDump: String,
) {
    /** One-line human description. */
    val summary: String
        get() = "flatten in ${context.name}: " +
            "$beforeParentCount parents → $afterParentCount " +
            "(note ${noteId.ifEmpty { "(unsaved)" }})"

    /** Full diagnostic: before/after structure dumps + parent counts + stack. */
    val detail: String
        get() = buildString {
            append("=== FLATTEN GUARD TRIGGERED ===\n")
            append("context: ${context.name}\n")
            append("noteId: ${noteId.ifEmpty { "(unsaved)" }}\n")
            append("distinctParents: before=$beforeParentCount after=$afterParentCount\n")
            append("thread: ${Thread.currentThread().name}\n")
            append("--- BEFORE ---\n")
            append(beforeDump).append('\n')
            append("--- AFTER (content | parentBranchId) ---\n")
            append(afterDump).append('\n')
            append("--- stack ---\n")
            Thread.currentThread().stackTrace.take(20).forEach { append("  at $it\n") }
            append("=== END FLATTEN GUARD ===")
        }
}

/**
 * Per-line normalized parent branchId, using the SAME normalization as
 * [structuralSignature] (`parentBranchId ?: parentIndex` resolution) so the save
 * payload (parentIndex-based) and reconstruction (parentBranchId-based) compare on
 * equal footing. null = the root line / a parentless line.
 */
internal fun List<NoteLine>.normalizedParents(): List<String?> =
    structuralSignature().map { it.second }

/**
 * Thrown by the save planner when a save would flatten a note. Carries the detection
 * so the save orchestration can surface the user dialog (Stage 2). Mirrors the
 * deleted ContentDropAbortException.
 */
class FlattenGuardAbortException(val detection: FlattenDetection) :
    IllegalStateException(detection.summary)
