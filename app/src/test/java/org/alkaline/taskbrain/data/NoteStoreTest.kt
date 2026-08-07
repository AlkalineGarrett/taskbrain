package org.alkaline.taskbrain.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoteStoreTest {

    @Before
    fun resetSingleton() {
        NoteStore.clear()
        NoteStore.clearPendingCutsForTest()
    }

    @Test
    fun `enqueueSave runs operations sequentially in submission order`() = runTest(StandardTestDispatcher()) {
        val order = mutableListOf<String>()
        val firstReleased = CompletableDeferred<Unit>()

        val firstJob = async {
            NoteStore.enqueueSave {
                order.add("first-start")
                firstReleased.await()
                order.add("first-end")
                "A"
            }
        }

        val secondJob = async {
            NoteStore.enqueueSave {
                order.add("second-start")
                order.add("second-end")
                "B"
            }
        }

        // Let both coroutines reach their first suspension point. Only the
        // first should have entered the critical section.
        advanceUntilIdle()
        assertEquals(listOf("first-start"), order)

        firstReleased.complete(Unit)
        assertEquals("A", firstJob.await())
        assertEquals("B", secondJob.await())
        assertEquals(
            listOf("first-start", "first-end", "second-start", "second-end"),
            order,
        )
    }

    @Test
    fun `enqueueSave continues queue after a failed operation`() = runTest {
        var caught: Throwable? = null
        try {
            NoteStore.enqueueSave<Unit> { throw RuntimeException("boom") }
        } catch (e: RuntimeException) {
            caught = e
        }
        assertTrue("expected throw to surface", caught is RuntimeException)
        assertEquals("boom", caught?.message)

        // Queue must still accept and run subsequent operations.
        val result = NoteStore.enqueueSave { "ok" }
        assertEquals("ok", result)
    }

    // ── Phase 5: cut buffer ────────────────────────────────────────────

    @Test
    fun `recordCut and tryReclaim match by content`() {
        NoteStore.recordCut("line-1", "Buy milk")
        assertEquals("line-1", NoteStore.tryReclaim("Buy milk"))
    }

    @Test
    fun `tryReclaim is one-shot — second match falls through`() {
        NoteStore.recordCut("line-1", "Buy milk")
        assertEquals("line-1", NoteStore.tryReclaim("Buy milk"))
        org.junit.Assert.assertNull(NoteStore.tryReclaim("Buy milk"))
    }

    @Test
    fun `tryReclaim returns null on miss without consuming buffered entries`() {
        NoteStore.recordCut("line-1", "apples")
        org.junit.Assert.assertNull(NoteStore.tryReclaim("oranges"))
        assertEquals("line-1", NoteStore.tryReclaim("apples"))
    }

    @Test
    fun `clearPendingCut drops a single entry`() {
        NoteStore.recordCut("a", "alpha")
        NoteStore.clearPendingCut("a")
        org.junit.Assert.assertNull(NoteStore.tryReclaim("alpha"))
    }

    // ── getNoteLinesById: null-on-partial ──────────────────────────────

    @Test
    fun `getNoteLinesById returns lines for a fully-loaded tree`() {
        val root = NoteBranch(id = "root", selfLine = "Root", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "Child 1", parentId = "root", rootId = "root")
        val c2 = NoteBranch(id = "c2", selfLine = "Child 2", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1, c2))

        val lines = NoteStore.getNote("root")?.lines
        assertEquals(
            listOf(
                NoteLine("Root", "root", parentBranchId = null),
                NoteLine("Child 1", "c1", parentBranchId = "root"),
                NoteLine("Child 2", "c2", parentBranchId = "root"),
            ),
            lines,
        )
        assertTrue("root" !in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `getNoteLinesById returns null when a declared child is missing from branches`() {
        val root = NoteBranch(id = "root", selfLine = "Root", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "Child 1", parentId = "root", rootId = "root")
        // c2 declared but never delivered — mid-pull race or orphan id.
        NoteStore.applyDeltaForTest(listOf(root, c1))

        org.junit.Assert.assertNull(NoteStore.getNote("root")?.lines)
        assertTrue("root" in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `reconstructLinesFromCache returns healed lines from memory even when getNote lines is null`() {
        // The orphan-view-note case: getNote().lines is nulled on heal, forcing a
        // Firestore fallback. reconstructLinesFromCache serves the healed lines
        // (orphan dropped) from the in-memory branches instead — no network.
        val root = NoteBranch(id = "root", selfLine = "Root", children = listOf("c1", "missing"))
        val c1 = NoteBranch(id = "c1", selfLine = "Child 1", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1)) // 'missing' orphan never delivered

        org.junit.Assert.assertNull(NoteStore.getNote("root")?.lines) // null-on-fix
        assertEquals(
            listOf(
                NoteLine("Root", "root", parentBranchId = null),
                NoteLine("Child 1", "c1", parentBranchId = "root"),
            ),
            NoteStore.reconstructLinesFromCache("root"),
        )
    }

    @Test
    fun `reconstructLinesFromCache returns null for a note absent from the store`() {
        org.junit.Assert.assertNull(NoteStore.reconstructLinesFromCache("nope"))
    }

    @Test
    fun `getNoteLinesById returns null when a stray child is appended`() {
        val root = NoteBranch(id = "root", selfLine = "Root", children = emptyList())
        val stray = NoteBranch(id = "s", selfLine = "Stray", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, stray))

        org.junit.Assert.assertNull(NoteStore.getNote("root")?.lines)
        assertTrue("root" in NoteStore.notesNeedingFix.value)
    }

    @Test
    fun `getNoteLinesById returns null when the note is missing entirely`() {
        org.junit.Assert.assertNull(NoteStore.getNote("absent")?.lines)
        assertTrue("absent" !in NoteStore.notesNeedingFix.value)
    }

    // ── Content-shape asymmetry: branch.selfLine vs reconstructed ─────
    //
    // The root cause of the 581c5a1 regression was conflating two different
    // projections of the same note:
    //
    //   getBranch(id).selfLine      → FIRST LINE ONLY (Firestore-stored field)
    //   getNote(id).selfLine        → FULL multi-line reconstructed content
    //   getNoteLinesById(id)        → list of all reconstructed lines
    //
    // Any code that compares "the note's content" against the editor's full
    // text must use the multi-line reconstruction, NOT the raw branch field.
    // These tests pin that contract so a future change can't silently
    // re-introduce the asymmetry.

    @Test
    fun `getBranch selfLine is first line only (Firestore field semantics)`() {
        val root = NoteBranch(id = "root", selfLine = "First line only", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "second line", parentId = "root", rootId = "root")
        val c2 = NoteBranch(id = "c2", selfLine = "third line", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1, c2))

        val raw = NoteStore.getBranch("root")
        assertEquals(
            "Branch's `selfLine` field is the Firestore-stored first line only — " +
                "do NOT use it as the full-content comparison anchor for editor sync",
            "First line only",
            raw?.selfLine,
        )
    }

    @Test
    fun `getNote selfLine is the full reconstructed multi-line content`() {
        val root = NoteBranch(id = "root", selfLine = "First line only", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "second line", parentId = "root", rootId = "root")
        val c2 = NoteBranch(id = "c2", selfLine = "third line", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1, c2))

        val reconstructed = NoteStore.getNote("root")
        assertEquals(
            "Reconstructed note's `selfLine` is the full joined-lines content — " +
                "use this (or getNoteLinesById joined) as the editor-sync comparison anchor",
            "First line only\nsecond line\nthird line",
            reconstructed?.text,
        )
    }

    @Test
    fun `getBranch and getNote diverge on selfLine for multi-line notes`() {
        // Pin the divergence explicitly — if these ever return the same
        // thing, either (a) one accessor's semantics changed and downstream
        // code that depended on the difference is now broken, or (b) the
        // test setup got simplified to a single-line note that masks the
        // distinction. Either way, the divergence is load-bearing.
        val root = NoteBranch(id = "root", selfLine = "alpha", children = listOf("c1"))
        val c1 = NoteBranch(id = "c1", selfLine = "beta", parentId = "root", rootId = "root")
        NoteStore.applyDeltaForTest(listOf(root, c1))

        val raw = NoteStore.getBranch("root")?.selfLine
        val reconstructed = NoteStore.getNote("root")?.text
        org.junit.Assert.assertNotEquals(
            "raw.selfLine (Firestore field) and reconstructed.selfLine (full tree) " +
                "MUST differ for multi-line notes — see post-mortem for commit 581c5a1",
            raw,
            reconstructed,
        )
    }

    // ── pushSavedLines: optimistic post-save; no Firestore-echo round-trip ──

    /** Seed Root → child P → grandchildren Task1/Task2. */
    private fun seedRootPTasks() {
        NoteStore.applyDeltaForTest(listOf(
            NoteBranch(id = "root", selfLine = "Root", children = listOf("p")),
            NoteBranch(id = "p", selfLine = "☐ P", parentId = "root", rootId = "root", children = listOf("t1", "t2")),
            NoteBranch(id = "t1", selfLine = "☐ Task1", parentId = "p", rootId = "root"),
            NoteBranch(id = "t2", selfLine = "☐ Task2", parentId = "p", rootId = "root"),
        ))
        // Sanity: reconstruction puts direct child P at 0 tabs, grandchildren at 1.
        assertEquals("Root\n☐ P\n\t☐ Task1\n\t☐ Task2", NoteStore.getNote("root")!!.text)
    }

    @Test
    fun `pushSavedLines root backing replaces reconstructed lines immediately`() {
        seedRootPTasks()
        val saved = listOf(
            NoteLine("Root", "root", parentBranchId = null),
            NoteLine("☐ P", "p", parentBranchId = "root"),
            NoteLine("\t☑ Task1", "t1", parentBranchId = "p"),
            NoteLine("\t☐ Task2", "t2", parentBranchId = "p"),
        )
        NoteStore.pushSavedLines("root", saved)
        assertEquals(saved, NoteStore.getNote("root")!!.lines)
        assertEquals("Root\n☐ P\n\t☑ Task1\n\t☐ Task2", NoteStore.getNote("root")!!.text)
    }

    @Test
    fun `pushSavedLines child backing splices the re-rooted subtree into its root`() {
        seedRootPTasks()
        // A branch() hopper session saves the subtree rooted at P (re-rooted: P at
        // 0 tabs, its children at 0 tabs in the subtree). pushSavedLines folds it
        // back under Root with grandchildren re-indented to 1 tab.
        val subtree = listOf(
            NoteLine("☐ P", "p", parentBranchId = null),
            NoteLine("☑ Task1", "t1", parentBranchId = "p"),
            NoteLine("☐ Task2", "t2", parentBranchId = "p"),
        )
        NoteStore.pushSavedLines("p", subtree)
        assertEquals("Root\n☐ P\n\t☑ Task1\n\t☐ Task2", NoteStore.getNote("root")!!.text)
        assertEquals(listOf("root", "p", "t1", "t2"), NoteStore.getNote("root")!!.lines!!.map { it.branchId })
        // P's real parent (root) is restored on the top spliced line.
        assertEquals("root", NoteStore.getNote("root")!!.lines!![1].parentBranchId)
        // And reading the subtree back reflects the checked state.
        assertEquals("☐ P\n☑ Task1\n☐ Task2", NoteStore.getSubtreeNote("p")!!.text)
    }

    @Test
    fun `pushSavedLines is a no-op when the backing root is not reconstructed`() {
        NoteStore.pushSavedLines("missing", listOf(NoteLine("x", "missing", parentBranchId = null)))
        org.junit.Assert.assertNull(NoteStore.getNote("missing"))
    }

    // ── applyLocalWrite: optimistic create / soft-delete / undelete ──

    @Test
    fun `applyLocalWrite makes a just-created root appear immediately`() {
        NoteStore.applyLocalWrite(listOf(NoteBranch(id = "new1", selfLine = "Fresh", updatedAt = null)))
        assertEquals("Fresh", NoteStore.getNote("new1")?.text)
        assertTrue(NoteStore.notes.value.any { it.id == "new1" })
    }

    @Test
    fun `applyLocalWrite reconstructs a multi-branch create optimistically`() {
        NoteStore.applyLocalWrite(listOf(
            NoteBranch(id = "r", selfLine = "Root", children = listOf("c1"), updatedAt = null),
            NoteBranch(id = "c1", selfLine = "Child", parentId = "r", rootId = "r", updatedAt = null),
        ))
        assertEquals("Root\nChild", NoteStore.getNote("r")?.text)
    }

    @Test
    fun `applyLocalWrite state flip reflects immediately and echo replaces by id`() {
        NoteStore.applyLocalWrite(listOf(NoteBranch(id = "n", selfLine = "X", updatedAt = null)))
        org.junit.Assert.assertNull(NoteStore.getNote("n")?.state)
        // optimistic soft-delete
        NoteStore.applyLocalWrite(listOf(NoteBranch(id = "n", selfLine = "X", state = NoteState.DELETED, updatedAt = null)))
        assertEquals(NoteState.DELETED, NoteStore.getNote("n")?.state)
        // echo re-delivers with a server updatedAt — idempotent, ONE entry
        NoteStore.applyLocalWrite(listOf(
            NoteBranch(id = "n", selfLine = "X", state = NoteState.DELETED, updatedAt = com.google.firebase.Timestamp(1_700_000_000, 0)),
        ))
        assertEquals(1, NoteStore.notes.value.count { it.id == "n" })
        // optimistic undelete
        NoteStore.applyLocalWrite(listOf(NoteBranch(id = "n", selfLine = "X", updatedAt = null)))
        org.junit.Assert.assertNull(NoteStore.getNote("n")?.state)
    }
}
