package org.alkaline.taskbrain.ui.currentnote

/**
 * Phase 3 line-id stability torture-test helpers. Companion to the web
 * `web/src/__tests__/editor/idStabilityHelpers.ts`. The goal: given any
 * line-mutation op, take a snapshot of every line's branchIds before, run the
 * op, take a snapshot after, and assert which ids must be preserved, which
 * may be deleted, and which newly-allocated ids are acceptable.
 *
 * Every id is a real Firestore doc id from creation (see `BranchId`); there is
 * no sentinel/real distinction. A "newly allocated" id is simply one present in
 * the after-snapshot but not the before-snapshot.
 *
 * See docs/line-id-stability-catalog.md for the categorization of ops and
 * their id-preservation contracts.
 */

/**
 * Snapshot of every line's identity state at a moment in time.
 *  - [head] is `branchIds[0]` per line, or null for an empty branchIds list.
 *  - [all] is each line's full branchIds list, defensively copied.
 *  - [realIds] is every noteId reachable from any line.
 */
data class IdSnapshot(
    val head: List<String?>,
    val all: List<List<String>>,
    val realIds: Set<String>,
)

fun snapshotIds(state: EditorState): IdSnapshot {
    val head = state.lines.map { it.branchIds.firstOrNull() }
    val all = state.lines.map { it.branchIds.toList() }
    val realIds = all.flatten().toSet()
    return IdSnapshot(head, all, realIds)
}

fun realIdsRemoved(before: IdSnapshot, after: IdSnapshot): List<String> =
    before.realIds.filterNot { it in after.realIds }

fun realIdsAdded(before: IdSnapshot, after: IdSnapshot): List<String> =
    after.realIds.filterNot { it in before.realIds }

/** Newly-allocated ids: present after the op but not before. */
fun idsAdded(before: IdSnapshot, after: IdSnapshot): List<String> = realIdsAdded(before, after)

/**
 * Strict assertion for identity-preserving ops: every id present before must
 * still be present after, and no new ids can appear (preserving ops never
 * allocate).
 */
fun expectStrictlyPreserved(before: IdSnapshot, after: IdSnapshot, opName: String) {
    val removed = realIdsRemoved(before, after)
    val added = realIdsAdded(before, after)
    val problems = mutableListOf<String>()
    if (removed.isNotEmpty()) problems += "vanished ids: [${removed.joinToString(", ")}]"
    if (added.isNotEmpty()) problems += "unexpected new ids: [${added.joinToString(", ")}]"
    if (problems.isNotEmpty()) {
        throw AssertionError(
            "$opName: id set must be preserved exactly. ${problems.joinToString("; ")}"
        )
    }
}

/**
 * Assertion for ops with a controlled id-set delta. Use when the op is
 * expected to remove specific ids (e.g. an op that recreates a delete) or add
 * specific ids.
 *
 * Allocating ops mint random new ids that the test can't name in advance; pass
 * [allowNewIds] = true to accept any number of freshly-allocated ids.
 */
fun expectIdSetMatches(
    before: IdSnapshot,
    after: IdSnapshot,
    opName: String,
    expectedRemovedReals: Set<String> = emptySet(),
    expectedAddedReals: Set<String> = emptySet(),
    allowNewIds: Boolean = false,
) {
    val problems = mutableListOf<String>()
    val unexpectedRemoved = realIdsRemoved(before, after).filterNot { it in expectedRemovedReals }
    val unexpectedAdded = if (allowNewIds) emptyList()
        else realIdsAdded(before, after).filterNot { it in expectedAddedReals }
    if (unexpectedRemoved.isNotEmpty()) {
        problems += "unexpectedly removed ids: [${unexpectedRemoved.joinToString(", ")}]"
    }
    if (unexpectedAdded.isNotEmpty()) {
        problems += "unexpectedly added ids: [${unexpectedAdded.joinToString(", ")}]"
    }
    for (id in expectedRemovedReals) {
        if (id in after.realIds) problems += "expected id [$id] to be removed but it survived"
    }
    for (id in expectedAddedReals) {
        if (id !in after.realIds) problems += "expected id [$id] to be added but it's absent"
    }
    if (problems.isNotEmpty()) {
        throw AssertionError("$opName: id-set diverged. ${problems.joinToString("; ")}")
    }
}

data class HeadMove(val fromIndex: Int, val toIndex: Int)

/**
 * Specific head-id assertion for re-ordering ops: the line that *was* at
 * `fromIndex` must now be at `toIndex` with its head id unchanged. Verify a
 * list of (fromIndex, toIndex) mappings for multi-line moves.
 */
fun expectHeadIdMoved(
    before: IdSnapshot,
    after: IdSnapshot,
    mapping: List<HeadMove>,
    opName: String,
) {
    for ((fromIndex, toIndex) in mapping) {
        val expected = before.head.getOrNull(fromIndex)
        val actual = after.head.getOrNull(toIndex)
        if (expected != actual) {
            throw AssertionError(
                "$opName: head id moved from index $fromIndex (was $expected) " +
                    "should now be at index $toIndex but is $actual"
            )
        }
    }
}

/** Convenience: build a state + controller from (text, branchIds) entries. */
fun controllerWith(vararg entries: Pair<String, List<String>>): EditorController {
    val state = EditorState()
    state.initFromNoteLines(entries.toList())
    return EditorController(state)
}

/**
 * Like [controllerWith], but the fixture expresses outline depth as leading tabs
 * (the pre-flip authoring convention). Derives each line's `parentBranchId` from
 * those tabs and strips them, so the resulting state matches runtime: tab-free
 * text + structural pointers. Use for structural-parent tests where the fixture
 * shape (tabs) is the concise way to express the tree.
 *
 * Cross-platform mirror: web `controllerWithTabs` in idStabilityHelpers.ts.
 */
fun controllerWithTabs(vararg entries: Pair<String, List<String>>): EditorController {
    val state = EditorState()
    // Build LineStates carrying the tab-bearing text just long enough to derive
    // positional parents from tab depth, then seed the (tab-free) editor.
    val tabLines = entries.map { (text, ids) -> LineState(text, text.length, ids) }
    val tabParents = deriveParentsFromDepths(tabLines, tabLines.map { tabDepth(it.text) })
    state.initFromNoteLines(
        entries.map { (text, ids) -> text.trimStart('\t') to ids },
        preserveCursor = false,
        parentBranchIds = tabParents,
    )
    return EditorController(state)
}

/** Phase 6: each line's structural parent head, in line order. */
fun parents(c: EditorController): List<String?> = c.state.lines.map { it.parentBranchId }
