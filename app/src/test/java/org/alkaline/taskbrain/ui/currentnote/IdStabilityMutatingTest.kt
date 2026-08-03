package org.alkaline.taskbrain.ui.currentnote

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import io.mockk.mockk
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.DeletionSource
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 3 torture tests for **identity-MUTATING** ops (Category C in
 * docs/line-id-stability-catalog.md). These are the high-risk paths: backspace-
 * merge, save round-trip planning, and the inline-edit content-matching path.
 *
 * Also folds in the "historical incidents" regression suite — Kotlin doesn't
 * benefit from splitting them across files.
 *
 * Mirrors web's:
 *   - `web/src/__tests__/editor/IdStabilityMutating.test.ts`
 *   - `web/src/__tests__/editor/IdStabilityHistoricalIncidents.test.ts`
 *
 * NOTE on platform divergence: Android's [NoteRepository.matchLinesToIds]
 * delegates to [reconcileLineBranchIds], which lacks the explicit Phase 3
 * **positional** fallback that web has (see `LineReconciliation.kt:33`).
 * The bug still reproduces in practice via Phase 2 similarity matching:
 * once Phase 1 (exact) consumes its matches, similarity adds a candidate
 * for any (old, new) pair sharing at least one character — so a single
 * unmatched-but-substantially-rewritten line still inherits the old line's
 * id. The KNOWN BUG tests below document this current observable behavior;
 * Step 4 will replace both paths with structural sentinels.
 */
class IdStabilityMutatingTest {

    @Before
    fun setUp() {
        // NoteStore is a singleton; clear pending cuts so a prior test class
        // can't leak content-matched reclaims into our paste tests.
        NoteStore.clearPendingCutsForTest()
    }

    /** Build a minimal NoteRepository whose only legal call is [matchLinesToIds]. */
    private fun repo(): NoteRepository {
        val firestore = mockk<FirebaseFirestore>(relaxed = true)
        val auth = mockk<FirebaseAuth>(relaxed = true)
        return NoteRepository(firestore, auth)
    }

    // ==================== backspace-merge ====================

    @Test
    fun `merging two content lines preserves survivor id and tracks merged-out id`() {
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "first" to listOf("first_id"),
            "second" to listOf("second_id"),
        )
        // Cursor at start of "second" → backspace merges into "first".
        c.state.focusedLineIndex = 2
        c.state.lines[2].updateFull("second", 0)
        val before = snapshotIds(c.state)
        c.deleteBackward(c.state.lines[2].effectiveId)
        val after = snapshotIds(c.state)

        // Survivor is "firstsecond" at index 1; its head is first_id.
        assertEquals(2, c.state.lines.size)
        assertEquals("firstsecond", c.state.lines[1].text)
        assertEquals("first_id", c.state.lines[1].branchIds[0])

        // second_id is no longer in any head, but should be tracked for
        // soft-delete and not silently lost.
        val survivorTrailing = c.state.lines[1].branchIds.drop(1)
        val pending = c.consumePendingSoftDeletes()
        val inHistory = "second_id" in survivorTrailing
        val inPending = "second_id" in pending.keys
        assertTrue(
            "second_id should be in survivor trailing or pendingSoftDeletes",
            inHistory || inPending,
        )

        // The full set of real ids must still be reachable somewhere.
        val allAccountedFor = after.realIds + pending.keys
        for (id in before.realIds) {
            assertTrue("real id $id is unaccounted for", id in allAccountedFor)
        }

        // first_id is the survivor — not in pendingSoftDeletes.
        assertTrue(after.realIds.contains("first_id"))
    }

    @Test
    fun `merging content into an empty line - empty line is deleted, content keeps its id`() {
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "" to listOf("empty_id"),
            "content" to listOf("content_id"),
        )
        c.state.focusedLineIndex = 2
        c.state.lines[2].updateFull("content", 0)
        c.deleteBackward(c.state.lines[2].effectiveId)

        assertEquals(2, c.state.lines.size)
        assertEquals("content", c.state.lines[1].text)
        assertEquals("content_id", c.state.lines[1].branchIds[0])
        // empty_id should be in pendingSoftDeletes
        val pending = c.consumePendingSoftDeletes()
        assertTrue("empty_id missing from pendingSoftDeletes", pending.containsKey("empty_id"))
        assertEquals(DeletionSource.BACKSPACE_MERGE, pending["empty_id"])
    }

    // ==================== matchLinesToIds first-line forced override ====================

    @Test
    fun `matchLinesToIds always assigns parentId to line 0, even if editorNoteIds provides a different real id`() {
        // Step 4 D7 fix: Android now matches web — the first-line forced
        // override is applied AFTER Phase 0, so a foreign id on line 0 is
        // silently dropped and parentId wins. A foreign id on line 0
        // would otherwise swap the inline-edited note's own root content
        // to a different doc on the next save. See catalog Section C
        // "first-line forced override" and Step 4 D7.
        val existing = listOf(NoteLine("Old root", "parent_real"))
        val result = repo().matchLinesToIds(
            "parent_real",
            existing,
            listOf("New root"),
            listOf("foreign_id_from_another_tree"),
        )
        assertEquals("parent_real", result[0].branchId)
        assertNotEquals("foreign_id_from_another_tree", result[0].branchId)
    }

    @Test
    fun `matchLinesToIds enforces parentId on line 0 even when existingLines is empty`() {
        // The existingLines-empty branch has its own line-0 logic; verify
        // the fix covers it too.
        val result = repo().matchLinesToIds(
            "parent_real",
            existingLines = emptyList(),
            newLinesContent = listOf("First line content"),
            editorBranchIds = listOf("foreign_id_from_another_tree"),
        )
        assertEquals("parent_real", result[0].branchId)
    }

    @Test
    fun `Phase 0 preserves a foreign real id on a non-root line if not in target tree`() {
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tExisting child", "existing_child_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tPasted from elsewhere"),
            listOf(null, "pasted_real_id_from_other_tree"),
        )
        assertEquals("root_id", result[0].branchId)
        // Foreign real id NOT in target tree → Phase 0 preserves it.
        assertEquals("pasted_real_id_from_other_tree", result[1].branchId)
    }

    @Test
    fun `Phase 0 SKIPS foreign id when it already exists in target tree (similarity fallback inherits old id)`() {
        // KNOWN COLLISION SCENARIO from the audit: an "orphan" with the same
        // id exists in the target tree. Phase 0 condition fails. Android
        // falls through to reconcile, where Phase 2 similarity matching
        // (LCS-based, threshold > 0.0) finds the only unmatched old line as
        // the only candidate and binds it — recreating the same swap web's
        // Phase 3 positional fallback produces. The OBSERVABLE outcome
        // matches web's. Step 4's fix replaces both paths with structural
        // sentinels.
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tOrphan with same id", "shared_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tDifferent content from another tree"),
            listOf(null, "shared_id"), // editor passed the SAME id that's already in the tree
        )
        assertEquals("root_id", result[0].branchId)
        // Documented current behavior: similarity binds the only candidate.
        // After Step 4, flip this to assert a fresh sentinel.
        assertEquals("shared_id", result[1].branchId)
    }

    // ==================== matchLinesToIds KNOWN BUG (Phase 2 similarity matches when it shouldn't) ====================
    //
    // Web has Phase 3 positional fallback; Android achieves the same wrong
    // outcome via Phase 2 similarity matching when only one candidate
    // remains. The catalog notes "BOTH PLATFORMS HAVE THE KNOWN BUG" — these
    // tests document the current behavior so Step 4 has a clear list of
    // assertions to flip when structural sentinels replace content matching.

    @Test
    fun `KNOWN BUG - heavy edit on a unique remaining old line inherits its id via similarity`() {
        // Mirror of the web "KNOWN BUG positional fallback" headline case.
        // After Phase 1 binds 'Buy milk', the only unconsumed old line is
        // 'Buy bread'. The only unmatched new line is "call the dentist".
        // Similarity matching adds a candidate as long as the strings share
        // any character (they do — letters, spaces) and proportion > 0.0,
        // so the unique candidate wins and 'bread_id' transfers.
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tBuy milk", "milk_id"),
            NoteLine("\tBuy bread", "bread_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tBuy milk", "\tCompletely different — call the dentist"),
            null,
        )
        assertEquals("root_id", result[0].branchId)
        // Phase 1 exact match: result[1] = 'milk_id'.
        assertEquals("milk_id", result[1].branchId)
        // Phase 2 similarity binds 'bread_id' as the unique remaining
        // candidate, even though semantically it's "call the dentist".
        // KNOWN BUG ASSERT: flip to a sentinel match once Step 4 lands.
        assertEquals("bread_id", result[2].branchId)
    }

    @Test
    fun `KNOWN BUG - heavy content edit on the only-substantially-changed line still inherits via similarity`() {
        // Minimal repro: one line edited to be unrecognizable, no exact
        // match. Similarity catches it as the only candidate; the original
        // id is inherited.
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tThe original phrasing here", "orig_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tCompletely unrelated content with no overlap"),
            null,
        )
        assertEquals("root_id", result[0].branchId)
        // Similarity may bind orig_id or (if proportion = 0 because the two
        // strings share no characters) fall through to a fresh sentinel.
        // Both outcomes are accepted — the assertion documents what is
        // observed.
        val resolved = result[1].branchId
        assertTrue(
            "expected orig_id (similarity) or sentinel, got $resolved",
            resolved == "orig_id" || BranchIdSentinel.isSentinel(resolved),
        )
    }

    // ==================== matchLinesToIds correct behavior ====================

    @Test
    fun `new line appended at the end gets a fresh sentinel`() {
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tExisting", "existing_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tExisting", "\tNew"),
            null,
        )
        assertEquals("root_id", result[0].branchId)
        assertEquals("existing_id", result[1].branchId)
        // result[2] is past existingLines → fresh sentinel.
        assertTrue(BranchIdSentinel.isSentinel(result[2].branchId))
        assertEquals("typed", BranchIdSentinel.originOf(result[2].branchId))
    }

    @Test
    fun `reorder by exact content preserves all real ids`() {
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tA", "a_id"),
            NoteLine("\tB", "b_id"),
            NoteLine("\tC", "c_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tC", "\tA", "\tB"),
            null,
        )
        assertEquals("root_id", result[0].branchId)
        assertEquals("c_id", result[1].branchId)
        assertEquals("a_id", result[2].branchId)
        assertEquals("b_id", result[3].branchId)
    }

    @Test
    fun `duplicate-content existing lines - each new copy consumes one old id (no aliasing)`() {
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tSame", "same1_id"),
            NoteLine("\tSame", "same2_id"),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tSame", "\tSame"),
            null,
        )
        assertEquals("root_id", result[0].branchId)
        assertEquals("same1_id", result[1].branchId)
        assertEquals("same2_id", result[2].branchId)
    }

    @Test
    fun `sentinel-tagged new line does not alias an existing sibling with matching content`() {
        // Cross-check against NoteRepositoryTest's :330 invariant: a new line
        // with a sentinel must NOT inherit an existing sibling's real id just
        // because the content matches — that would silently merge two
        // distinct lines into one Firestore doc.
        val existing = listOf(
            NoteLine("Root", "root_id"),
            NoteLine("\tDuplicate", "dup_id"),
        )
        val editorNoteIds = listOf<String?>(
            null,
            null,
            BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED),
        )
        val result = repo().matchLinesToIds(
            "root_id",
            existing,
            listOf("Root", "\tDuplicate", "\tDuplicate"),
            editorNoteIds,
        )
        assertEquals("root_id", result[0].branchId)
        assertEquals("dup_id", result[1].branchId)
        // The KEY assertion: result[2] is a sentinel, NOT dup_id.
        assertNotEquals("dup_id", result[2].branchId)
        assertTrue(BranchIdSentinel.isSentinel(result[2].branchId))
    }

    // ==================== Save round-trip via initFromNoteLines (echo path) ====================

    @Test
    fun `reorder via initFromNoteLines preserves all real ids`() {
        // Android lacks updateFromText; the echo-apply path uses
        // initFromNoteLines(preserveCursor=true). Same contract: content
        // unchanged → ids unchanged.
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "A" to listOf("a_id"),
            "B" to listOf("b_id"),
            "C" to listOf("c_id"),
        )
        val before = snapshotIds(c.state)
        c.state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_id"),
                "C" to listOf("c_id"),
                "A" to listOf("a_id"),
                "B" to listOf("b_id"),
            ),
            preserveCursor = true,
        )
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "initFromNoteLines reorder")
    }

    @Test
    fun `no-op initFromNoteLines is fully preserving`() {
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "child" to listOf("child_id"),
        )
        val before = snapshotIds(c.state)
        c.state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_id"),
                "child" to listOf("child_id"),
            ),
            preserveCursor = true,
        )
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "initFromNoteLines no-op")
    }

    // ==================== regression: feedback_save_after_switch_gate ====================

    @Test
    fun `resolveBranchIds matches duplicate ids by longest-content-wins, not by position`() {
        // Two lines start with the same id (e.g., one was just split from the
        // other; both transitorily claim the original noteId). resolveBranchIds
        // must use id-based matching with longest-content-wins arbitration.
        // Pre-fix would have used positional fallback.
        val contentLines = listOf("shortcut", "much longer content that wins")
        val lineBranchIds = listOf(listOf("shared_real_id"), listOf("shared_real_id"))
        val result = resolveBranchIds(contentLines, lineBranchIds)
        // Longer content wins the real id.
        assertEquals("shared_real_id", result[1].branchId)
        // Loser gets a fresh `split` sentinel — not a positional reassignment.
        assertTrue(BranchIdSentinel.isSentinel(result[0].branchId))
    }

    @Test
    fun `resolveBranchIds with one empty id list - loser gets fresh sentinel, not positional`() {
        // Even if lineBranchIds[i] is empty on one line, no positional fallback
        // is used: that line just gets a fresh sentinel.
        val result = resolveBranchIds(
            listOf("a", "b", "c"),
            listOf(listOf("real_a"), emptyList(), listOf("real_c")),
        )
        assertEquals("real_a", result[0].branchId)
        assertEquals("real_c", result[2].branchId)
        // Middle line had no id; resolveBranchIds gives it a `split` sentinel.
        assertTrue(BranchIdSentinel.isSentinel(result[1].branchId))
    }

    @Test
    fun `resolveBranchIds passes through a sentinel id verbatim, not by array index`() {
        // Pre-save state: line at index 1 has a sentinel; line at index 0 has
        // the real id. The post-save apply must use the sentinel id as the
        // key, so even if more lines are inserted before applyResult runs,
        // the mapping still goes to the correct line.
        val sentinelId = BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)
        val contentLines = listOf("parent line", "new line")
        val lineBranchIds = listOf(listOf("parent_real"), listOf(sentinelId))
        val result = resolveBranchIds(contentLines, lineBranchIds)
        assertEquals(sentinelId, result[1].branchId)
    }

    // ==================== regression: project_inline_edit_stale_content ====================

    @Test
    fun `initFromNoteLines preserves head ids on every line`() {
        // The fix for IME orphaning was to update content **in place** via
        // initFromNoteLines on the EXISTING EditorState rather than
        // constructing a new one. This test verifies initFromNoteLines
        // preserves the head id contract.
        val state = EditorState()
        state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_real"),
                "child A" to listOf("child_a_real"),
                "child B" to listOf("child_b_real"),
            )
        )
        assertEquals("parent_real", state.lines[0].branchIds[0])
        assertEquals("child_a_real", state.lines[1].branchIds[0])
        assertEquals("child_b_real", state.lines[2].branchIds[0])
    }

    @Test
    fun `initFromNoteLines with preserveCursor keeps cursor on the right line by noteId`() {
        // The fix preserves cursor by noteId (stable across reorders), not by
        // index (would jump if lines were inserted/deleted in the reload).
        val state = EditorState()
        state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_real"),
                "a" to listOf("a_real"),
                "b" to listOf("b_real"),
            )
        )
        state.focusedLineIndex = 2
        state.lines[2].updateFull("b", 1) // cursor inside "b"

        // External change inserts a new sibling between parent and a;
        // the focused line ('b') moves from index 2 to index 3.
        state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_real"),
                "new sibling" to listOf("new_sib_real"),
                "a" to listOf("a_real"),
                "b" to listOf("b_real"),
            ),
            preserveCursor = true,
        )
        // Cursor follows 'b' by noteId, not by old index 2.
        assertEquals(3, state.focusedLineIndex)
        assertEquals("b_real", state.lines[3].branchIds[0])
    }

    @Test
    fun `inline-edit reload path preserves all real ids when content has not changed`() {
        // The load roundtrip the inline-edit reload uses. Any id loss here
        // would manifest as a "disappearing line" symptom from the incident.
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "child A" to listOf("a_id"),
            "child B" to listOf("b_id"),
        )
        val before = snapshotIds(c.state)
        // Simulate an external echo arriving with identical content.
        c.state.initFromNoteLines(
            listOf(
                "parent" to listOf("parent_id"),
                "child A" to listOf("a_id"),
                "child B" to listOf("b_id"),
            ),
            preserveCursor = true,
        )
        val after = snapshotIds(c.state)
        expectStrictlyPreserved(before, after, "inline-edit external-echo reload")
    }

    // ==================== Android-specific: cross-save paste reclaim ====================

    @Test
    fun `Android-specific - paste sentinel-only line goes through NoteStore_tryReclaim path`() {
        // Android's EditorController.paste tries NoteStore.tryReclaim on
        // every pasted line whose head is a sentinel (web does not have this
        // code path). Without NoteStore being mocked, tryReclaim returns null
        // and the sentinel survives — verifying that the path is invoked
        // without crashing and that null reclaim leaves the sentinel in
        // place is the unit-test surface. Cross-save reclaim is fully
        // exercised in the androidTest suite (CutPasteAcrossSaveTest etc.).
        val c = controllerWith(
            "parent" to listOf("parent_id"),
            "existing" to listOf("existing_id"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("existing", "existing".length)
        c.paste("\nfresh content")
        // Pasted line head must be a sentinel (no NoteStore reclaim available).
        val pastedHead = c.state.lines[2].branchIds[0]
        assertTrue(
            "expected sentinel after paste with no reclaim, got $pastedHead",
            BranchIdSentinel.isSentinel(pastedHead),
        )
        // And it must not alias the existing sibling's id.
        assertFalse(pastedHead == "existing_id")
    }
}
