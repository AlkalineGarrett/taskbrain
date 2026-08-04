package org.alkaline.taskbrain.data

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QueryDocumentSnapshot
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.WriteBatch
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.alkaline.taskbrain.ui.currentnote.setStructuralParentOracle

class NoteRepositoryTest {

    private lateinit var mockFirestore: FirebaseFirestore
    private lateinit var mockAuth: FirebaseAuth
    private lateinit var mockCollection: CollectionReference
    private lateinit var repository: NoteRepository

    @Before
    fun setUp() {
        mockFirestore = mockk(relaxed = true)
        mockAuth = mockk(relaxed = true)
        mockCollection = mockk(relaxed = true)

        every { mockAuth.currentUser } returns mockk { every { uid } returns USER_ID }
        every { mockFirestore.collection("notes") } returns mockCollection

        // Default: no descendants
        mockEmptyTreeQuery()
        mockkObject(NoteStore)
        every { NoteStore.getDescendantBranchIds(any()) } returns emptySet()
        every { NoteStore.getAllDescendantIds(any()) } returns emptySet()
        every { NoteStore.getLiveDescendantsByParent(any()) } returns emptyMap()
        every { NoteStore.getNote(any()) } returns null
        every { NoteStore.getBranch(any()) } returns null
        every { NoteStore.raiseWarning(any()) } just Runs
        every { NoteStore.getPendingCuts() } returns emptyMap()
        every { NoteStore.clearPendingCut(any()) } just Runs
        // Save/delete ops require NoteStore to be loaded; default to loaded for
        // tests that aren't exercising the load guard. Tests for the guard
        // itself override this.
        every { NoteStore.isLoaded() } returns true

        // Mirror isLoaded → true: real impl would await a SharedFlow that
        // tests can't drive. Tests exercising the Firestore-bypass path
        // override this to false.
        coEvery { NoteStore.awaitNoteLoaded(any(), any()) } returns true
        coEvery { NoteStore.ensureLoaded() } just Runs

        repository = NoteRepository(mockFirestore, mockAuth)
    }

    @After
    fun tearDown() {
        // mockkObject persists until unmockked — without this, the stubs above
        // leak into NoteStoreTest (which uses the real singleton) and
        // clearPendingCut/etc. silently no-op.
        unmockkObject(NoteStore)
        // Phase 6 flip (F1) global scaffolding — reset so it can't leak across tests.
        unmockkObject(StructuralMismatchStore)
        unmockkObject(StructuralCoverageStore)
        StructuralWriteWhitelist.clear()
        StructuralWriteWhitelist.setEnabled(false)
        setStructuralParentOracle(false)
    }

    private fun signOut() {
        every { mockAuth.currentUser } returns null
    }

    private fun mockDocument(noteId: String, note: NoteBranch?): DocumentReference {
        val ref = mockk<DocumentReference>()
        val snapshot = mockk<DocumentSnapshot>()
        every { mockCollection.document(noteId) } returns ref
        every { ref.get() } returns Tasks.forResult(snapshot)
        every { snapshot.exists() } returns (note != null)
        every { snapshot.toObject(NoteBranch::class.java) } returns note
        every { snapshot.get("containedNotes") } returns (note?.children ?: emptyList<String>())
        // String field accessors used by undeleteNote's authoritative read.
        every { snapshot.getString("deletionBatchId") } returns note?.deletionBatchId
        every { snapshot.getString("state") } returns note?.state
        return ref
    }

    /** Mock the rootId tree query to return empty (no tree-format descendants). */
    private fun mockEmptyTreeQuery() {
        val emptySnapshot = mockk<QuerySnapshot> {
            every { documents } returns emptyList()
            every { isEmpty } returns true
            every { iterator() } returns mutableListOf<QueryDocumentSnapshot>().iterator()
        }

        val rootQuery = mockk<Query> {
            every { whereEqualTo("userId", any()) } returns mockk<Query> {
                every { get() } returns Tasks.forResult(emptySnapshot)
            }
        }
        every { mockCollection.whereEqualTo("rootNoteId", any()) } returns rootQuery
    }

    /** Mock batch operations. */
    private fun mockBatch(): WriteBatch {
        val batch = mockk<WriteBatch>(relaxed = true) {
            every { commit() } returns Tasks.forResult(null)
        }
        every { mockFirestore.batch() } returns batch
        return batch
    }

    // region Auth Tests

    @Test
    fun `all methods should fail when user is not signed in`() = runTest {
        signOut()

        val results = listOf(
            repository.loadNote("note_1"),
            repository.saveNote("note_1", listOf(NoteLine("Content", "note_1")), extraOpsBuilder = null, childrenBases = null),
            repository.loadUserNotes(),
            repository.createNote(),
            repository.createMultiLineNote("Line 1\nLine 2")
        )

        results.forEach { result ->
            assertTrue(result.isFailure)
            assertEquals("User not signed in", result.exceptionOrNull()?.message)
        }
    }

    // endregion

    // region Load Tests

    @Test
    fun `loadNote prefers NoteStore when loaded and has the note`() = runTest {
        val storeNote = NoteBranch(
            id = "note_1",
            selfLine = "Cached parent",
            children = emptyList(),
            showCompleted = false,
        )
        every { NoteStore.getBranch("note_1") } returns storeNote
        every { NoteStore.getNote("note_1") } returns storeNote.toNote().copy(
            lines = listOf(
                NoteLine("Cached parent", "note_1"),
                NoteLine("Cached child", "child_1"),
            )
        )

        val result = repository.loadNote("note_1").getOrThrow()

        assertEquals(2, result.lines.size)
        assertEquals("Cached parent", result.lines[0].content)
        assertEquals("Cached child", result.lines[1].content)
        assertFalse(result.isDeleted)
        assertFalse(result.showCompleted)
        // No Firestore document fetch should have been issued
        verify(exactly = 0) { mockCollection.document("note_1") }
    }

    @Test
    fun `loadNote falls back to Firestore when NoteStore not loaded`() = runTest {
        every { NoteStore.isLoaded() } returns false
        mockDocument("note_1", NoteBranch(selfLine = "From Firestore", children = emptyList()))

        val lines = repository.loadNote("note_1").getOrThrow().lines

        assertEquals(1, lines.size)
        assertEquals("From Firestore", lines[0].content)
    }

    @Test
    fun `loadNote falls back to Firestore when NoteStore loaded but missing the note`() = runTest {
        every { NoteStore.getBranch("note_1") } returns null
        mockDocument("note_1", NoteBranch(selfLine = "From Firestore", children = emptyList()))

        val lines = repository.loadNote("note_1").getOrThrow().lines

        assertEquals(1, lines.size)
        assertEquals("From Firestore", lines[0].content)
    }

    @Test
    fun `loadNote returns empty line when document does not exist`() = runTest {
        mockDocument("note_1", null)

        val lines = repository.loadNote("note_1").getOrThrow().lines

        assertEquals(listOf(NoteLine("", "note_1")), lines)
    }

    @Test
    fun `loadNote does not add trailing empty line when note is single empty line`() = runTest {
        mockDocument("note_1", NoteBranch(selfLine = "", children = emptyList()))

        val lines = repository.loadNote("note_1").getOrThrow().lines

        assertEquals(1, lines.size)
        assertEquals("", lines[0].content)
        assertEquals("note_1", lines[0].branchId)
    }

    @Test
    fun `loadNote returns just parent content when no children`() = runTest {
        mockDocument("note_1", NoteBranch(selfLine = "Parent content", children = emptyList()))

        val lines = repository.loadNote("note_1").getOrThrow().lines

        assertEquals(1, lines.size)
        assertEquals("Parent content", lines[0].content)
        assertEquals("note_1", lines[0].branchId)
    }

    @Test
    fun `loadUserNotes filters out children and deleted notes`() = runTest {
        val mockQuery = mockk<Query>()
        val docs = listOf(
            mockk<QueryDocumentSnapshot> {
                every { id } returns "note_1"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(id = "note_1")
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "note_2"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(id = "note_2", state = "deleted")
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "note_3"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(id = "note_3", parentId = "parent")
            }
        )
        every { mockCollection.whereEqualTo("userId", USER_ID) } returns mockQuery
        every { mockQuery.get() } returns Tasks.forResult(mockk {
            every { iterator() } returns docs.toMutableList().iterator()
        })

        val notes = repository.loadUserNotes().getOrThrow()

        assertEquals(1, notes.size)
        assertEquals("note_1", notes[0].id)
    }

    @Test
    fun `loadNotesWithFullContent reconstructs content from descendants`() = runTest {
        val mockQuery = mockk<Query>()
        val docs = listOf(
            mockk<QueryDocumentSnapshot> {
                every { id } returns "parent_note"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "parent_note",
                    selfLine = "First line",
                    children = listOf("child_1", "child_2")
                )
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "child_1"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "child_1",
                    selfLine = "Second line",
                    parentId = "parent_note",
                    rootId = "parent_note"
                )
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "child_2"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "child_2",
                    selfLine = "Third line",
                    parentId = "parent_note",
                    rootId = "parent_note"
                )
            }
        )
        every { mockCollection.whereEqualTo("userId", USER_ID) } returns mockQuery
        every { mockQuery.get() } returns Tasks.forResult(mockk {
            every { iterator() } returns docs.toMutableList().iterator()
        })

        val notes = repository.loadNotesWithFullContent().getOrThrow()

        assertEquals(1, notes.size)
        assertEquals("parent_note", notes[0].id)
        assertEquals("First line\nSecond line\nThird line", notes[0].text)
    }

    @Test
    fun `loadNotesWithFullContent returns notes without children as-is`() = runTest {
        val mockQuery = mockk<Query>()
        val docs = listOf(
            mockk<QueryDocumentSnapshot> {
                every { id } returns "simple_note"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "simple_note",
                    selfLine = "Single line content",
                    children = emptyList()
                )
            }
        )
        every { mockCollection.whereEqualTo("userId", USER_ID) } returns mockQuery
        every { mockQuery.get() } returns Tasks.forResult(mockk {
            every { iterator() } returns docs.toMutableList().iterator()
        })

        val notes = repository.loadNotesWithFullContent().getOrThrow()

        assertEquals(1, notes.size)
        assertEquals("simple_note", notes[0].id)
        assertEquals("Single line content", notes[0].text)
    }

    // endregion

    // region Save Tests

    @Test
    fun `saveNote saves parent content`() = runTest {
        mockDocument("note_1", null)
        val batch = mockBatch()

        val result = repository.saveNote("note_1", listOf(NoteLine("Content", "note_1")), extraOpsBuilder = null, childrenBases = null)

        assertTrue(result.isSuccess)
        verify { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote creates new child notes and returns their IDs`() = runTest {
        mockDocument("note_1", null)
        val childRef = mockk<DocumentReference> { every { id } returns "new_child" }
        every { mockCollection.document() } returns childRef
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tNew child", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED))),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals("new_child", result.createdBranchIds[1])
    }

    @Test
    fun `saveNote does not alias sentinel to an existing line with identical content`() = runTest {
        // A sentinel marks a brand-new line (typed/pasted/split). Even when its
        // content happens to match an existing sibling under the same parent,
        // the save must allocate a FRESH doc — never alias to the existing id.
        // Identity is preserved through proper line tracking, not through
        // content matching at save time. (Cut/paste identity preservation is
        // handled separately via the cut-delete state in Phase 8.)
        mockDocument("note_1", NoteBranch(id = "note_1", children = listOf("c1")))
        mockDocument("c1", null)
        val existingChild = NoteBranch(id = "c1", selfLine = "• Item A", parentId = "note_1", rootId = "note_1")
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1")
        every { NoteStore.getBranch("c1") } returns existingChild
        every { NoteStore.getLiveDescendantsByParent("note_1") } returns
            mapOf("note_1" to ArrayDeque(listOf(existingChild)))
        val freshRef = mockk<DocumentReference> { every { id } returns "fresh_id" }
        every { mockCollection.document() } returns freshRef
        mockBatch()

        val sentinel = BranchIdSentinel.new(BranchIdSentinel.Origin.PASTE)
        val assigned = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("• Item A", sentinel)),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals("sentinel allocates a fresh doc, never aliases to c1", "fresh_id", assigned.createdBranchIds[1])
        // No null id was ever present, so no user-facing warning is raised.
        verify(exactly = 0) { NoteStore.raiseWarning(any()) }
    }

    @Test
    fun `saveNote strips sentinel branchIds and allocates fresh docs`() = runTest {
        // Sentinels are placeholders from creation paths (paste, split, etc.).
        // The save must treat them as "allocate fresh", not try to use them
        // as real Firestore doc ids.
        mockDocument("note_1", null)
        val childRef = mockk<DocumentReference> { every { id } returns "fresh_id" }
        every { mockCollection.document() } returns childRef
        val batch = mockBatch()

        val sentinel = BranchIdSentinel.new(BranchIdSentinel.Origin.PASTE)
        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tPasted line", sentinel)),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals("fresh Firestore id replaces the sentinel", "fresh_id", result.createdBranchIds[1])

        // Sentinel lines must be written via the CREATE path (non-merge) with
        // userId; otherwise Firestore rejects as PERMISSION_DENIED.
        val createdPayload = slot<Map<String, Any?>>()
        verify { batch.set(childRef, capture(createdPayload)) }
        assertEquals(USER_ID, createdPayload.captured["userId"])
        assertEquals("Pasted line", createdPayload.captured["content"])
        verify(exactly = 0) { batch.set(childRef, any(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote updates existing child notes`() = runTest {
        mockDocument("note_1", NoteBranch(children = listOf("child_1")))
        mockDocument("child_1", null)
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tUpdated", "child_1")),
            extraOpsBuilder = null, childrenBases = null,
        )

        assertTrue(result.isSuccess)
    }

    @Test
    fun `saveNote soft-deletes removed children`() = runTest {
        mockDocument("note_1", NoteBranch(children = listOf("old_child")))
        mockDocument("old_child", null)
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent only", "note_1")),
            extraOpsBuilder = null, childrenBases = null,
        )

        assertTrue(result.isSuccess)
    }

    @Test
    fun `saveNote persists trailing empty lines as docs`() = runTest {
        mockDocument("note_1", null)
        val refs = listOf("child_1", "trailing").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\tChild content", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals(2, result.createdBranchIds.size)
        assertEquals("child_1", result.createdBranchIds[1])
        assertEquals("trailing", result.createdBranchIds[2])
    }

    @Test
    fun `saveNote persists multiple trailing empty lines as docs`() = runTest {
        mockDocument("note_1", null)
        val refs = listOf("child_1", "t1", "t2", "t3").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\tChild", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED))
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals(4, result.createdBranchIds.size)
        assertEquals("child_1", result.createdBranchIds[1])
        assertEquals("t1", result.createdBranchIds[2])
        assertEquals("t2", result.createdBranchIds[3])
        assertEquals("t3", result.createdBranchIds[4])
    }

    @Test
    fun `saveNote preserves empty lines in the middle`() = runTest {
        mockDocument("note_1", null)
        // One ref per new line (mid-spacer + child + trailing).
        val refs = listOf("middle", "child_1", "trailing").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\t", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("\tChild", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals(3, result.createdBranchIds.size)
        assertEquals("middle", result.createdBranchIds[1])
        assertEquals("child_1", result.createdBranchIds[2])
        assertEquals("trailing", result.createdBranchIds[3])
    }

    @Test
    fun `saveNote treats whitespace-only lines as content`() = runTest {
        mockDocument("note_1", null)
        val childRef = mockk<DocumentReference> { every { id } returns "new_child" }
        every { mockCollection.document() } returns childRef
        mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\t   ", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED))  // Tab + whitespace — whitespace is content
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals("new_child", result.createdBranchIds[1])
    }

    // region Save diff/skip Tests
    //
    // Verifies saveNote elides merge writes for lines whose
    // computed payload matches the in-memory NoteStore copy.

    /**
     * Wires both the Firestore doc-ref mocks and the NoteStore lookups the
     * save path consults: [rootNote] is returned for the root id and each
     * child id resolves to its [NoteBranch] in NoteStore. Pass the same shape the
     * production save would see in steady state.
     */
    private fun setupStore(rootNote: NoteBranch, vararg children: NoteBranch) {
        mockDocument(rootNote.id, rootNote)
        children.forEach { mockDocument(it.id, null) }
        every { NoteStore.getDescendantBranchIds(rootNote.id) } returns children.map { it.id }.toSet()
        every { NoteStore.getBranch(rootNote.id) } returns rootNote
        children.forEach { child ->
            every { NoteStore.getBranch(child.id) } returns child
        }
    }

    @Test
    fun `saveNote skips all merge writes when nothing changed`() = runTest {
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("c1"))
        val unchangedChild = NoteBranch(
            id = "c1",
            selfLine = "Untouched",
            parentId = "note_1",
            rootId = "note_1",
        )
        setupStore(rootNote, unchangedChild)
        val batch = mockBatch()

        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tUntouched", "c1")),
            extraOpsBuilder = null, childrenBases = null,
        )

        assertTrue(result.isSuccess)
        verify(exactly = 0) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes only the changed child when one of many is edited`() = runTest {
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("c1", "c2", "c3"))
        val c1 = NoteBranch(id = "c1", selfLine = "First", parentId = "note_1", rootId = "note_1")
        val c2 = NoteBranch(id = "c2", selfLine = "Second", parentId = "note_1", rootId = "note_1")
        val c3 = NoteBranch(id = "c3", selfLine = "Third", parentId = "note_1", rootId = "note_1")
        setupStore(rootNote, c1, c2, c3)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\tFirst", "c1"),
                NoteLine("\tSecond EDITED", "c2"),
                NoteLine("\tThird", "c3"),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        // Root: children still [c1,c2,c3] → skip. c1, c3: unchanged →
        // skip. c2: content differs → exactly one merge write.
        verify(exactly = 1) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes root when content changes but skips unchanged child`() = runTest {
        val rootNote = NoteBranch(id = "note_1", selfLine = "Old parent", children = listOf("c1"))
        val c1 = NoteBranch(id = "c1", selfLine = "Untouched", parentId = "note_1", rootId = "note_1")
        setupStore(rootNote, c1)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(NoteLine("New parent", "note_1"), NoteLine("\tUntouched", "c1")),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        verify(exactly = 1) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes root when children order changes`() = runTest {
        // Reordering siblings flips the parent's children — root must
        // write even when neither child's content changed.
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("a", "b"))
        val a = NoteBranch(id = "a", selfLine = "A", parentId = "note_1", rootId = "note_1")
        val b = NoteBranch(id = "b", selfLine = "B", parentId = "note_1", rootId = "note_1")
        setupStore(rootNote, a, b)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\tB", "b"),
                NoteLine("\tA", "a"),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        // Root: children flipped → write. a, b: unchanged → skip.
        verify(exactly = 1) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes parent and child when child is reparented`() = runTest {
        // Indenting B under A flips the root's children (drops B), A's
        // children (gains B), and B's parentId. All three must
        // write; nothing else exists to skip.
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("a", "b"))
        val a = NoteBranch(id = "a", selfLine = "A", parentId = "note_1", rootId = "note_1")
        val b = NoteBranch(id = "b", selfLine = "B", parentId = "note_1", rootId = "note_1")
        setupStore(rootNote, a, b)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Parent", "note_1"),
                NoteLine("\tA", "a"),
                NoteLine("\t\tB", "b"),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        verify(exactly = 3) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes child whose existing state is non-null`() = runTest {
        // A child whose existing doc carries state (e.g., a soft-deleted line
        // being restored) must always be written so the merge can reset state
        // to null. Without this guard the doc would stay marked deleted.
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("c1"))
        val deletedChild = NoteBranch(
            id = "c1", selfLine = "Same", parentId = "note_1", rootId = "note_1",
            state = "deleted",
        )
        setupStore(rootNote, deletedChild)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tSame", "c1")),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        verify(exactly = 1) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote writes child whose existing parentId differs`() = runTest {
        // Existing doc claims a different parent than the editor places it
        // under — must write to reconcile.
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("c1"))
        val orphan = NoteBranch(
            id = "c1", selfLine = "Same", parentId = "stranger", rootId = "note_1",
        )
        setupStore(rootNote, orphan)
        val batch = mockBatch()

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1"), NoteLine("\tSame", "c1")),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        verify(exactly = 1) { batch.set(any(), any<Map<String, Any?>>(), any<SetOptions>()) }
    }

    @Test
    fun `saveNote soft-deletes removed child without clearing parent refs`() = runTest {
        // The deleted-section view distinguishes deleted parent notes (no
        // parentId) from removed child lines (parentId set). Clearing
        // those fields here would make the child indistinguishable from a
        // top-level deletion and surface it incorrectly.
        val rootNote = NoteBranch(id = "note_1", selfLine = "Parent", children = listOf("c1"))
        val child = NoteBranch(
            id = "c1", selfLine = "Doomed", parentId = "note_1", rootId = "note_1",
        )
        setupStore(rootNote, child)
        val batch = mockBatch()
        val childRef = mockCollection.document("c1")

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Parent", "note_1")),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        val deletePayload = slot<Map<String, Any?>>()
        verify { batch.set(childRef, capture(deletePayload), any<SetOptions>()) }
        assertEquals("deleted", deletePayload.captured["state"])
        assertFalse(
            "parentNoteId must not be cleared on soft-delete",
            deletePayload.captured.containsKey("parentNoteId"),
        )
        assertFalse(
            "rootNoteId must not be cleared on soft-delete",
            deletePayload.captured.containsKey("rootNoteId"),
        )
    }

    // endregion

    // endregion

    // region 3-way children merge (Phase 4)

    @Test
    fun `saveNote integrates concurrent root-level addition into children`() = runTest {
        // Editor saw [c1] (localBase). Other client added c2 since. We add c3.
        // Save lands [c1, c3, c2] — local then remote-only at end.
        val root = NoteBranch(id = "note_1", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "first", parentId = "note_1", rootId = "note_1")
        val c2 = NoteBranch(id = "c2", selfLine = "concurrent", parentId = "note_1", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("c2") } returns c2
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1", "c2")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        mockDocument("c2", c2)
        val newRef = mockk<DocumentReference> { every { id } returns "c3" }
        every { mockCollection.document() } returns newRef
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("parent", "note_1"),
                NoteLine("\tfirst", "c1"),
                NoteLine("\tour-add", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1")),
        ).getOrThrow()

        val rootWrite = captured.first { it["content"] == "parent" }
        // c2 (remote add) anchors after c1; c3 (local add) stays after it → [c1, c2, c3].
        assertEquals(listOf("c1", "c2", "c3"), rootWrite["containedNotes"])
        assertEquals(listOf("c1"), rootWrite["containedNotesBase"])
    }

    @Test
    fun `saveNote does not soft-delete a concurrently-added subtree`() = runTest {
        // Other client added c2 + c2a since localBase=[c1]. Our save must not
        // soft-delete them just because they aren't in our trackedLines.
        val root = NoteBranch(id = "note_1", children = listOf("c1", "c2"))
        val c1 = NoteBranch(id = "c1", selfLine = "first", parentId = "note_1", rootId = "note_1")
        val c2 = NoteBranch(
            id = "c2", selfLine = "concurrent root",
            parentId = "note_1", rootId = "note_1",
            children = listOf("c2a"),
        )
        val c2a = NoteBranch(
            id = "c2a", selfLine = "concurrent child",
            parentId = "c2", rootId = "note_1",
        )
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("c2") } returns c2
        every { NoteStore.getBranch("c2a") } returns c2a
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1", "c2", "c2a")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        mockDocument("c2", c2)
        mockDocument("c2a", c2a)
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(NoteLine("parent", "note_1"), NoteLine("\tfirst", "c1")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1")),
        ).getOrThrow()

        val deletedContents = captured.filter { it["state"] == "deleted" }
        // Soft-delete writes don't carry "content"; they only carry state +
        // updatedAt. There should be ZERO of them.
        assertEquals("expected no soft-deletes, got: $deletedContents", 0, deletedContents.size)
    }

    @Test
    fun `saveNote respects a concurrent remote removal`() = runTest {
        // Editor saw [c1, c2]. Other client removed c1 (remote = [c2]).
        // Our save lands [c2] — remote removal honored even though local
        // still passed c1 in trackedLines.
        val root = NoteBranch(id = "note_1", children = listOf("c2"))
        val c2 = NoteBranch(id = "c2", selfLine = "kept", parentId = "note_1", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c2") } returns c2
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c2")
        mockDocument("note_1", root)
        mockDocument("c2", c2)
        val newRef = mockk<DocumentReference> { every { id } returns "stale_c1" }
        every { mockCollection.document() } returns newRef
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("parent", "note_1"),
                NoteLine("\tc1-stale", "c1"),
                NoteLine("\tkept", "c2"),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1", "c2")),
        ).getOrThrow()

        val rootWrite = captured.first { it["content"] == "parent" }
        assertEquals(listOf("c2"), rootWrite["containedNotes"])
    }

    @Test
    fun `saveNote merges concurrent additions to a deeply-nested descendant`() = runTest {
        // Tree at session start: note_1 → c1 → [g1]. Other client added g2
        // under c1 (remote c1.children = [g1, g2]). User adds g3 locally.
        // childrenBases anchors c1 at [g1], so c1's write should merge to
        // [g1, g3, g2] — not just overwrite to [g1, g3] as the legacy path did.
        val root = NoteBranch(id = "note_1", children = listOf("c1"))
        val c1 = NoteBranch(
            id = "c1", selfLine = "mid", parentId = "note_1", rootId = "note_1",
            children = listOf("g1", "g2"),
        )
        val g1 = NoteBranch(id = "g1", selfLine = "g1", parentId = "c1", rootId = "note_1")
        val g2 = NoteBranch(id = "g2", selfLine = "g2-concurrent", parentId = "c1", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("g1") } returns g1
        every { NoteStore.getBranch("g2") } returns g2
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1", "g1", "g2")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        mockDocument("g1", g1)
        mockDocument("g2", g2)
        val newRef = mockk<DocumentReference> { every { id } returns "g3" }
        every { mockCollection.document() } returns newRef
        val batch = mockBatch()
        val capturedRefs = mutableListOf<DocumentReference>()
        val capturedData = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(capturedRefs), capture(capturedData), any<SetOptions>()) } returns batch
        every { batch.set(capture(capturedRefs), capture(capturedData)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("parent", "note_1"),
                NoteLine("\tmid", "c1"),
                NoteLine("\t\tg1", "g1"),
                NoteLine("\t\tour-add", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1"), "c1" to listOf("g1")),
        ).getOrThrow()

        val c1WriteIdx = capturedData.indexOfFirst { it["content"] == "mid" }
        assertTrue("expected c1 write", c1WriteIdx >= 0)
        // g2 (remote add) anchors after g1; g3 (local add) stays after it → [g1, g2, g3]
        assertEquals(listOf("g1", "g2", "g3"), capturedData[c1WriteIdx]["containedNotes"])
        // c1's base is stamped on its merge write.
        assertEquals(listOf("g1"), capturedData[c1WriteIdx]["containedNotesBase"])
    }

    @Test
    fun `saveNote does not soft-delete a subtree concurrently added under a descendant`() = runTest {
        // descendantBase for c1 = [g1]. Remote added g2 (with grandchild g2a)
        // under c1. Without per-descendant survivor extension, the save would
        // soft-delete g2 + g2a since they aren't in our trackedLines.
        val root = NoteBranch(id = "note_1", children = listOf("c1"))
        val c1 = NoteBranch(
            id = "c1", selfLine = "mid", parentId = "note_1", rootId = "note_1",
            children = listOf("g1", "g2"),
        )
        val g1 = NoteBranch(id = "g1", selfLine = "g1", parentId = "c1", rootId = "note_1")
        val g2 = NoteBranch(
            id = "g2", selfLine = "g2-concurrent",
            parentId = "c1", rootId = "note_1",
            children = listOf("g2a"),
        )
        val g2a = NoteBranch(id = "g2a", selfLine = "g2a-concurrent", parentId = "g2", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("g1") } returns g1
        every { NoteStore.getBranch("g2") } returns g2
        every { NoteStore.getBranch("g2a") } returns g2a
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1", "g1", "g2", "g2a")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        mockDocument("g1", g1)
        mockDocument("g2", g2)
        mockDocument("g2a", g2a)
        val batch = mockBatch()
        val capturedData = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(capturedData), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(capturedData)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("parent", "note_1"),
                NoteLine("\tmid", "c1"),
                NoteLine("\t\tg1", "g1"),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1"), "c1" to listOf("g1")),
        ).getOrThrow()

        // Soft-delete writes carry state="deleted". Neither g2 nor g2a should
        // be among them.
        val deletePayloads = capturedData.filter { it["state"] == "deleted" }
        // The captured data contains only payloads, not refs, so we can't
        // directly tie payloads to ids — but the test mocks make these notes
        // the only candidates for soft-delete, and there should be zero such
        // writes since both are concurrent additions.
        assertEquals("expected no soft-deletes, got: $deletePayloads", 0, deletePayloads.size)
    }

    @Test
    fun `saveNote writes through with no merge for descendants added during this session`() = runTest {
        // c1 was created during the session, so childrenBases doesn't have
        // it. Its children write should be the local list with no merge
        // and no childrenBase stamp — same as the legacy descendant path.
        val root = NoteBranch(id = "note_1", children = listOf("c1"))
        val c1 = NoteBranch(
            id = "c1", selfLine = "mid", parentId = "note_1", rootId = "note_1",
            children = emptyList(),
        )
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        val newRef = mockk<DocumentReference> { every { id } returns "g1" }
        every { mockCollection.document() } returns newRef
        val batch = mockBatch()
        val capturedData = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(capturedData), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(capturedData)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("parent", "note_1"),
                NoteLine("\tmid", "c1"),
                NoteLine("\t\tnew-grandchild", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null,
            // c1 NOT in childrenBases (only the root) — no anchor for it.
            childrenBases = mapOf("note_1" to listOf("c1")),
        ).getOrThrow()

        val c1Write = capturedData.first { it["content"] == "mid" }
        assertEquals(listOf("g1"), c1Write["containedNotes"])
        // No base recorded → no childrenBase stamped on this write.
        assertFalse(
            "expected childrenBase to be absent, got: $c1Write",
            c1Write.containsKey("containedNotesBase"),
        )
    }

    // endregion

    // region Multi-note atomic batched save (Phase 2)

    @Test
    fun `saveNotes returns empty result for empty input without committing`() = runTest {
        val batch = mockBatch()

        val result = repository.saveNotes(emptyList()).getOrThrow()

        assertTrue(result.isEmpty())
        verify(exactly = 0) { batch.commit() }
    }

    @Test
    fun `saveNotes combines writes from multiple notes into a single batch commit`() = runTest {
        val r1 = NoteBranch(id = "r1", selfLine = "Old r1", children = listOf("c1"))
        val c1 = NoteBranch(id = "c1", selfLine = "a", parentId = "r1", rootId = "r1")
        val r2 = NoteBranch(id = "r2", selfLine = "Old r2", children = listOf("c2"))
        val c2 = NoteBranch(id = "c2", selfLine = "b", parentId = "r2", rootId = "r2")
        every { NoteStore.getBranch("r1") } returns r1
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("r2") } returns r2
        every { NoteStore.getBranch("c2") } returns c2
        every { NoteStore.getNote("r1") } returns r1.toNote()
        every { NoteStore.getNote("r2") } returns r2.toNote()
        every { NoteStore.getDescendantBranchIds("r1") } returns setOf("c1")
        every { NoteStore.getDescendantBranchIds("r2") } returns setOf("c2")
        mockDocument("r1", r1)
        mockDocument("r2", r2)
        mockDocument("c1", c1)
        mockDocument("c2", c2)
        val batch = mockBatch()

        val result = repository.saveNotes(
            listOf(
                NoteRepository.SaveItem("r1", listOf(NoteLine("New r1", "r1"), NoteLine("\ta", "c1")), null),
                NoteRepository.SaveItem("r2", listOf(NoteLine("New r2", "r2"), NoteLine("\tb", "c2")), null),
            ),
        ).getOrThrow()

        assertEquals(2, result.size)
        assertTrue(result.containsKey("r1"))
        assertTrue(result.containsKey("r2"))
        // One commit covers both notes' rewrites.
        verify(exactly = 1) { batch.commit() }
    }

    @Test
    fun `saveNotes rolls back all notes when one item trips the content-drop guard`() = runTest {
        // r1 has 4 declared children, save sends only 1 → trips guard.
        // r2 is benign. The whole batch must abort before commit.
        val r1 = NoteBranch(id = "r1", selfLine = "Old r1", children = listOf("a", "b", "c", "d"))
        val a = NoteBranch(id = "a", selfLine = "A", parentId = "r1", rootId = "r1")
        val b = NoteBranch(id = "b", selfLine = "B", parentId = "r1", rootId = "r1")
        val c = NoteBranch(id = "c", selfLine = "C", parentId = "r1", rootId = "r1")
        val d = NoteBranch(id = "d", selfLine = "D", parentId = "r1", rootId = "r1")
        val r2 = NoteBranch(id = "r2", selfLine = "Old r2", children = emptyList())
        every { NoteStore.getBranch("r1") } returns r1
        every { NoteStore.getNote("r1") } returns r1.toNote()
        every { NoteStore.getBranch("r2") } returns r2
        every { NoteStore.getNote("r2") } returns r2.toNote()
        every { NoteStore.getDescendantBranchIds("r1") } returns setOf("a", "b", "c", "d")
        every { NoteStore.getDescendantBranchIds("r2") } returns emptySet()
        every { NoteStore.getBranch("a") } returns a
        every { NoteStore.getBranch("b") } returns b
        every { NoteStore.getBranch("c") } returns c
        every { NoteStore.getBranch("d") } returns d
        mockDocument("r1", r1)
        mockDocument("r2", r2)
        mockDocument("a", a)
        mockDocument("b", b)
        mockDocument("c", c)
        mockDocument("d", d)
        val batch = mockBatch()

        val result = repository.saveNotes(
            listOf(
                NoteRepository.SaveItem("r1", listOf(NoteLine("r1", "r1"), NoteLine("\tA", "a")), null),
                NoteRepository.SaveItem("r2", listOf(NoteLine("New r2", "r2")), null),
            ),
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ContentDropAbortException)
        verify(exactly = 0) { batch.commit() }
    }

    @Test
    fun `saveNote does not trip content-drop guard when a majority of children are in the cut buffer`() = runTest {
        // Repro of a real save failure: the user cut 3 of a note's 5 top-level
        // children (parked in the session cut buffer, pending paste). They aren't
        // survivors, but pendingCuts protects them from soft-delete, so the real
        // toDelete is EMPTY. The guard was measuring `children - survivors` (= 3,
        // a majority) instead of the real deletion set, aborting a save that
        // deletes nothing.
        val root = NoteBranch(id = "note_1", selfLine = "root", children = listOf("s1", "s2", "c1", "c2", "c3"))
        val kids = listOf("s1", "s2", "c1", "c2", "c3").map {
            NoteBranch(id = it, selfLine = it, parentId = "note_1", rootId = "note_1")
        }
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getNote("note_1") } returns root.toNote()
        kids.forEach { every { NoteStore.getBranch(it.id) } returns it }
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("s1", "s2", "c1", "c2", "c3")
        every { NoteStore.getPendingCuts() } returns mapOf("c1" to "c1", "c2" to "c2", "c3" to "c3")
        mockDocument("note_1", root)
        kids.forEach { mockDocument(it.id, it) }
        mockBatch()

        // Editor now holds only the root + the two uncut survivors.
        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("root", "note_1"), NoteLine("\ts1", "s1"), NoteLine("\ts2", "s2")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("s1", "s2", "c1", "c2", "c3")),
        )

        assertTrue("save should succeed, got: ${result.exceptionOrNull()}", result.isSuccess)
    }

    // endregion

    // region Cross-note move via cut-delete (Phase 5)

    @Test
    fun `saveNote skips soft-delete for a line in the cut buffer`() = runTest {
        // Editor cut c1 from note_1; pendingCuts has c1. note_1's save no
        // longer references c1. Without Phase 5 c1 would be soft-deleted —
        // and the destination's revive would race the delete.
        val root = NoteBranch(id = "note_1", children = listOf("c1"))
        val c1 = NoteBranch(id = "c1", selfLine = "cut me", parentId = "note_1", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root.toNote()
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1")
        every { NoteStore.getPendingCuts() } returns mapOf("c1" to "cut me")
        mockDocument("note_1", root)
        mockDocument("c1", c1)
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(NoteLine("parent", "note_1")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("c1")),
        ).getOrThrow()

        // No soft-delete for c1.
        val softDeletes = captured.filter { it["state"] == "deleted" }
        assertEquals("expected no soft-deletes, got: $softDeletes", 0, softDeletes.size)
        // But a cut-delete write IS appended (no destination is reviving c1).
        val cutDeletes = captured.filter { it["state"] == "cut-delete" }
        assertEquals(1, cutDeletes.size)
    }

    @Test
    fun `saveNotes does not write cut-delete when a destination revives the line`() = runTest {
        // c1 cut from note_1, then pasted into note_2 in the same session.
        // Both notes save in the atomic batch: source drops c1 (without
        // soft-delete), dest includes c1 in trackedLines (revives state=null).
        // buildCutDeleteOps sees c1 in note_2's survivingBranchIds → no cut-delete.
        val root1 = NoteBranch(id = "note_1", children = listOf("c1"))
        val root2 = NoteBranch(id = "note_2", children = emptyList())
        val c1 = NoteBranch(id = "c1", selfLine = "moved", parentId = "note_1", rootId = "note_1")
        every { NoteStore.getNote("note_1") } returns root1.toNote()
        every { NoteStore.getBranch("note_1") } returns root1
        every { NoteStore.getNote("note_2") } returns root2.toNote()
        every { NoteStore.getBranch("note_2") } returns root2
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("c1")
        every { NoteStore.getDescendantBranchIds("note_2") } returns emptySet()
        every { NoteStore.getPendingCuts() } returns mapOf("c1" to "moved")
        mockDocument("note_1", root1)
        mockDocument("note_2", root2)
        mockDocument("c1", c1)
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch

        repository.saveNotes(
            listOf(
                NoteRepository.SaveItem("note_1", listOf(NoteLine("note 1", "note_1")),
                    childrenBases = mapOf("note_1" to listOf("c1"))),
                NoteRepository.SaveItem("note_2", listOf(
                    NoteLine("note 2", "note_2"),
                    NoteLine("\tmoved", "c1"),
                ), childrenBases = mapOf("note_2" to emptyList())),
            ),
        ).getOrThrow()

        // c1 should be revived (state=null, parent=note_2). No cut-delete write.
        // c1's revive write is identified by parentId=note_2 (only c1
        // gets that — root notes don't carry parentId in the merge map).
        val cutDelete = captured.find { it["state"] == "cut-delete" }
        assertNull("expected no cut-delete write, got: $cutDelete", cutDelete)
        val revive = captured.find { it["parentNoteId"] == "note_2" }
        assertNotNull("expected revive write reparenting c1 to note_2", revive)
        assertEquals(null, revive!!["state"])
        assertEquals("moved", revive["content"])

        // Phase 3 D4 verification: only one note should claim c1 in
        // children. Source (note_1) drops c1 via 3-way merge (base had
        // c1, local now doesn't, remote still does → result excludes c1).
        // Destination (note_2) adds c1. Anything else would be the
        // duplicate-id-in-children bug the catalog agent flagged.
        val note1Write = captured.find { it["content"] == "note 1" }
        val note2Write = captured.find { it["content"] == "note 2" }
        assertNotNull("expected note_1 write", note1Write)
        assertNotNull("expected note_2 write", note2Write)
        @Suppress("UNCHECKED_CAST")
        val note1Contained = note1Write!!["containedNotes"] as? List<String>
        @Suppress("UNCHECKED_CAST")
        val note2Contained = note2Write!!["containedNotes"] as? List<String>
        if (note1Contained != null) {
            assertFalse(
                "note_1.children must drop c1; got $note1Contained",
                note1Contained.contains("c1"),
            )
        }
        assertNotNull("note_2 write must include containedNotes", note2Contained)
        assertTrue(
            "note_2.children must include c1; got $note2Contained",
            note2Contained!!.contains("c1"),
        )
    }

    // endregion

    // region restoreCutDeletedNotes (Phase 6)

    @Test
    fun `restoreCutDeletedNotes flips state=null per id`() = runTest {
        val c1 = NoteBranch(id = "c1", selfLine = "a", state = "cut-delete", parentId = "r", rootId = "r")
        val c2 = NoteBranch(id = "c2", selfLine = "b", state = "cut-delete", parentId = "r", rootId = "r")
        every { NoteStore.getBranch("c1") } returns c1
        every { NoteStore.getBranch("c2") } returns c2
        mockDocument("c1", c1)
        mockDocument("c2", c2)
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch

        repository.restoreCutDeletedNotes(listOf("c1", "c2")).getOrThrow()

        assertEquals(2, captured.size)
        assertTrue(captured.all { it["state"] == null })
    }

    @Test
    fun `restoreCutDeletedNotes skips ids absent from NoteStore`() = runTest {
        // E.g., a hard delete raced our Restore click — skip the phantom.
        every { NoteStore.getBranch(any()) } returns null
        val batch = mockBatch()

        repository.restoreCutDeletedNotes(listOf("ghost-1", "ghost-2")).getOrThrow()

        verify(exactly = 0) { batch.commit() }
    }

    @Test
    fun `restoreCutDeletedNotes is a no-op for empty input`() = runTest {
        val batch = mockBatch()
        repository.restoreCutDeletedNotes(emptyList()).getOrThrow()
        verify(exactly = 0) { batch.commit() }
    }

    // endregion

    // region Create Tests

    @Test
    fun `createNote returns new note ID`() = runTest {
        val newRef = mockk<DocumentReference> { every { id } returns "new_note_id" }
        every { mockCollection.add(any<Map<String, Any?>>()) } returns Tasks.forResult(newRef)

        val noteId = repository.createNote().getOrThrow()

        assertEquals("new_note_id", noteId)
    }

    @Test
    fun `createMultiLineNote creates parent with children`() = runTest {
        val refs = listOf("parent_id", "child_1", "child_2").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        val batch = mockBatch()

        val parentId = repository.createMultiLineNote("Line 1\nLine 2\nLine 3").getOrThrow()

        assertEquals("parent_id", parentId)
        verify(exactly = 3) { batch.set(any(), any<Map<String, Any?>>()) }
    }

    @Test
    fun `createMultiLineNote allocates a doc for blank lines`() = runTest {
        val refs = listOf("parent_id", "blank_id", "child_id").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        val batch = mockBatch()

        repository.createMultiLineNote("Line 1\n\nLine 3").getOrThrow()

        // parent + blank-line doc + Line 3 child
        verify(exactly = 3) { batch.set(any(), any<Map<String, Any?>>()) }
    }

    @Test
    fun `createMultiLineNote treats whitespace-only lines as content, not spacers`() = runTest {
        val refs = listOf("parent_id", "child_1", "child_2").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        every { mockCollection.document() } returnsMany refs
        val batch = mockBatch()

        repository.createMultiLineNote("Line 1\n   \nLine 3").getOrThrow()

        verify(exactly = 3) { batch.set(any(), any<Map<String, Any?>>()) }
    }

    // endregion

    // region Tree-Format Load Tests

    /**
     * Helper to mock the rootId tree query to return actual descendants.
     * Call AFTER mockEmptyTreeQuery to override the default.
     */
    private fun mockTreeQuery(rootId: String, descendants: List<Pair<String, NoteBranch>>) {
        val docSnapshots = descendants.map { (id, note) ->
            mockk<QueryDocumentSnapshot> {
                every { this@mockk.id } returns id
                every { toObject(NoteBranch::class.java) } returns note
            }
        }
        val querySnapshot = mockk<QuerySnapshot> {
            every { documents } returns docSnapshots.map { it as DocumentSnapshot }
            every { isEmpty } returns docSnapshots.isEmpty()
            every { iterator() } returns docSnapshots.toMutableList().iterator()
        }
        val rootQuery = mockk<Query> {
            every { whereEqualTo("userId", any()) } returns mockk<Query> {
                every { get() } returns Tasks.forResult(querySnapshot)
            }
        }
        every { mockCollection.whereEqualTo("rootNoteId", rootId) } returns rootQuery
    }

    @Test
    fun `loadNote loads flat children via tree query - new format`() = runTest {
        mockDocument("root", NoteBranch(
            id = "root",
            selfLine = "Root",
            children = listOf("c1", "c2")
        ))
        mockTreeQuery("root", listOf(
            "c1" to NoteBranch(id = "c1", selfLine = "Child 1", children = emptyList(), parentId = "root", rootId = "root"),
            "c2" to NoteBranch(id = "c2", selfLine = "Child 2", children = emptyList(), parentId = "root", rootId = "root"),
        ))

        val lines = repository.loadNote("root").getOrThrow().lines

        // No more auto-appended trailing empty — the persisted shape is what
        // comes back.
        assertEquals(3, lines.size)
        assertEquals(NoteLine("Root", "root"), lines[0])
        assertEquals(NoteLine("Child 1", "c1"), lines[1])
        assertEquals(NoteLine("Child 2", "c2"), lines[2])
    }

    @Test
    fun `loadNote loads nested tree - new format`() = runTest {
        mockDocument("root", NoteBranch(
            id = "root",
            selfLine = "Root",
            children = listOf("a")
        ))
        mockTreeQuery("root", listOf(
            "a" to NoteBranch(id = "a", selfLine = "A", children = listOf("b"), parentId = "root", rootId = "root"),
            "b" to NoteBranch(id = "b", selfLine = "B", children = emptyList(), parentId = "a", rootId = "root"),
        ))

        val lines = repository.loadNote("root").getOrThrow().lines

        assertEquals(3, lines.size)
        assertEquals(NoteLine("Root", "root"), lines[0])
        assertEquals(NoteLine("A", "a"), lines[1])
        assertEquals(NoteLine("\tB", "b"), lines[2])
    }

    @Test
    fun `loadNote filters deleted descendants in tree query`() = runTest {
        mockDocument("root", NoteBranch(
            id = "root",
            selfLine = "Root",
            children = listOf("c1", "c2")
        ))
        mockTreeQuery("root", listOf(
            "c1" to NoteBranch(id = "c1", selfLine = "Alive", children = emptyList(), parentId = "root", rootId = "root"),
            "c2" to NoteBranch(id = "c2", selfLine = "Dead", children = emptyList(), parentId = "root", rootId = "root", state = "deleted"),
        ))

        val lines = repository.loadNote("root").getOrThrow().lines

        assertEquals(2, lines.size)
        assertEquals(NoteLine("Root", "root"), lines[0])
        assertEquals(NoteLine("Alive", "c1"), lines[1])
    }

    @Test
    fun `loadNote drops orphan refs and appends strays`() = runTest {
        // Partial-sync / corrupted-data scenario: root's children names a
        // child that the descendants query didn't return, and a different child
        // is linked by parentId but missing from children.
        mockDocument("root", NoteBranch(
            id = "root",
            selfLine = "Root",
            children = listOf("c1", "missing")
        ))
        mockTreeQuery("root", listOf(
            "c1" to NoteBranch(id = "c1", selfLine = "Declared", parentId = "root", rootId = "root"),
            "s" to NoteBranch(id = "s", selfLine = "Stray", parentId = "root", rootId = "root"),
        ))

        val lines = repository.loadNote("root").getOrThrow().lines

        assertEquals(listOf("Root", "Declared", "Stray"), lines.map { it.content })
    }

    @Test
    fun `loadNotesWithFullContent reconstructs content from tree descendants - new format`() = runTest {
        val mockQuery = mockk<Query>()
        val docs = listOf(
            mockk<QueryDocumentSnapshot> {
                every { id } returns "root"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "root",
                    selfLine = "Root",
                    children = listOf("a")
                )
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "a"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "a",
                    selfLine = "A",
                    children = listOf("b"),
                    parentId = "root",
                    rootId = "root"
                )
            },
            mockk<QueryDocumentSnapshot> {
                every { id } returns "b"
                every { toObject(NoteBranch::class.java) } returns NoteBranch(
                    id = "b",
                    selfLine = "B",
                    children = emptyList(),
                    parentId = "a",
                    rootId = "root"
                )
            }
        )
        every { mockCollection.whereEqualTo("userId", USER_ID) } returns mockQuery
        every { mockQuery.get() } returns Tasks.forResult(mockk {
            every { iterator() } returns docs.toMutableList().iterator()
        })

        val notes = repository.loadNotesWithFullContent().getOrThrow()

        assertEquals(1, notes.size)
        assertEquals("root", notes[0].id)
        assertEquals("Root\nA\n\tB", notes[0].text)
    }

    // endregion

    // region Nested Save Tests

    @Test
    fun `saveNote saves nested tree structure`() = runTest {
        mockDocument("root", null)
        val refs = listOf("child_a", "child_b").map { id ->
            mockk<DocumentReference> { every { this@mockk.id } returns id }
        }
        var refIndex = 0
        every { mockCollection.document() } answers { refs[refIndex++] }
        mockBatch()

        val result = repository.saveNote(
            "root",
            listOf(
                NoteLine("Root", "root"),
                NoteLine("\tA", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
                NoteLine("\t\tB", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)),
            ),
            extraOpsBuilder = null, childrenBases = null,
        ).getOrThrow()

        assertEquals("child_a", result.createdBranchIds[1])
        assertEquals("child_b", result.createdBranchIds[2])
    }

    @Test
    fun `saveNote returns empty map for empty lines`() = runTest {
        val result = repository.saveNote("note_1", emptyList(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals(emptyMap<Int, String>(), result.createdBranchIds)
        assertEquals(emptyMap<String, List<String>>(), result.postSaveChildren)
    }

    @Test
    fun `saveNote uses multiple batches for many children`() = runTest {
        mockDocument("root", null)
        // Create 501 child lines (exceeds 500-op batch limit when combined with root write)
        val childRefs = (1..501).map { i ->
            mockk<DocumentReference> { every { id } returns "child_$i" }
        }
        var refIndex = 0
        every { mockCollection.document() } answers { childRefs[refIndex++] }
        val batch = mockBatch()

        val lines = mutableListOf(NoteLine("Root", "root"))
        for (i in 1..501) {
            lines.add(NoteLine("\tChild $i", BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)))
        }

        val result = repository.saveNote("root", lines, extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals(501, result.createdBranchIds.size)
        // Should commit multiple batches (502 ops: 1 root + 501 children)
        verify(atLeast = 2) { batch.commit() }
    }

    // endregion

    // region Delete/Restore Tests

    @Test
    fun `softDeleteNote deletes root and descendants`() = runTest {
        val root = NoteBranch(id = "note_1")
        val c1 = NoteBranch(id = "child_1")
        val c2 = NoteBranch(id = "child_2")
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("child_1", "child_2")
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("child_1") } returns c1
        every { NoteStore.getBranch("child_2") } returns c2
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch

        repository.softDeleteNote("note_1").getOrThrow()

        // root + 2 children
        assertEquals(3, captured.size)
        assertTrue(captured.all { it["state"] == "deleted" })
    }

    @Test
    fun `softDeleteNote deletes only root when no descendants`() = runTest {
        val root = NoteBranch(id = "note_1")
        every { NoteStore.getDescendantBranchIds("note_1") } returns emptySet()
        every { NoteStore.getBranch("note_1") } returns root
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch

        repository.softDeleteNote("note_1").getOrThrow()

        assertEquals(1, captured.size)
        assertEquals("deleted", captured[0]["state"])
    }

    @Test
    fun `undeleteNote restores root and descendants`() = runTest {
        val root = NoteBranch(id = "note_1", state = "deleted")
        val c1 = NoteBranch(id = "child_1", state = "deleted")
        val c2 = NoteBranch(id = "child_2", state = "deleted")
        every { NoteStore.getAllDescendantIds("note_1") } returns setOf("child_1", "child_2")
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("child_1") } returns c1
        every { NoteStore.getBranch("child_2") } returns c2
        // The Firestore-authoritative root read used by undeleteNote.
        // No batchId here ⇒ legacy/null path: restore all descendants.
        mockDocument("note_1", root)
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch

        repository.undeleteNote("note_1").getOrThrow()

        assertEquals(3, captured.size)
        assertTrue(captured.all { it["state"] == null })
    }

    /**
     * Mock the descendants query used by the new race-resilient undelete:
     * `whereEqualTo("userId", X).whereEqualTo("rootNoteId", Y).whereEqualTo("deletionBatchId", Z).get()`
     * Returns a snapshot containing exactly [matchingIds].
     */
    private fun mockBatchedDescendantsQuery(matchingIds: List<String>) {
        val docs = matchingIds.map { id ->
            mockk<QueryDocumentSnapshot> { every { this@mockk.id } returns id }
        }
        val snap = mockk<QuerySnapshot> {
            every { documents } returns docs
            every { size() } returns docs.size
            every { iterator() } returns docs.toMutableList().iterator()
        }
        val byBatch = mockk<Query> { every { get() } returns Tasks.forResult(snap) }
        val byRoot = mockk<Query> { every { whereEqualTo("deletionBatchId", any()) } returns byBatch }
        val byUser = mockk<Query> { every { whereEqualTo("rootNoteId", any()) } returns byRoot }
        every { mockCollection.whereEqualTo("userId", any()) } returns byUser
    }

    @Test
    fun `undeleteNote scopes restore by batchId — older-deleted descendants stay deleted`() = runTest {
        // Per-line `deletionBatchId` design: undelete should only restore
        // descendants whose batchId matches the root's. A child deleted in
        // an earlier operation (different batchId) is NOT a member of this
        // restore batch and must stay deleted.
        val root = NoteBranch(id = "note_1", state = "deleted", deletionBatchId = "whole-note_X")
        // Firestore-authoritative root read (one extra read per restore;
        // intentional — see comment in NoteRepository.undeleteNote).
        mockDocument("note_1", root)
        // Firestore-authoritative descendant query — returns only same-batch.
        mockBatchedDescendantsQuery(matchingIds = listOf("same_batch"))

        val rootRef = mockCollection.document("note_1")
        val olderRef = mockk<DocumentReference>().also { every { mockCollection.document("earlier") } returns it }
        val sameRef = mockk<DocumentReference>().also { every { mockCollection.document("same_batch") } returns it }
        // buildStateChangeOps' presence guard reads NoteStore — supply
        // the same-batch entry so its op isn't silently dropped.
        every { NoteStore.getBranch("note_1") } returns root
        every { NoteStore.getBranch("same_batch") } returns NoteBranch(
            id = "same_batch", state = "deleted", deletionBatchId = "whole-note_X",
        )
        val batch = mockBatch()
        val capturedRefs = mutableListOf<DocumentReference>()
        every { batch.set(capture(capturedRefs), any<Map<String, Any?>>(), any<SetOptions>()) } returns batch

        repository.undeleteNote("note_1").getOrThrow()

        assertEquals("expected exactly 2 writes (root + same-batch); got ${capturedRefs.size}", 2, capturedRefs.size)
        assertTrue("root should be restored", capturedRefs.contains(rootRef))
        assertTrue("same-batch descendant should be restored", capturedRefs.contains(sameRef))
        assertFalse("older-batch descendant must NOT be restored", capturedRefs.contains(olderRef))
    }

    @Test
    fun `undeleteNote uses Firestore root state, not stale NoteStore — race resilience`() = runTest {
        // Pre-fix bug: undeleteNote read rootBatchId from NoteStore. If the
        // Firestore listener hadn't delivered the softDelete snapshot yet,
        // NoteStore showed root as still LIVE with batchId=null. undelete
        // then fell into the legacy "restore everything" fallback and
        // resurrected older-deleted descendants. Reading the root from
        // Firestore directly closes the race.
        //
        // Setup: NoteStore is STALE (root LIVE, same_batch LIVE).
        // Firestore has the just-committed truth (root + same_batch
        // DELETED with `whole-note_X`). `earlier` was deleted earlier with
        // a different batch.
        val staleRoot = NoteBranch(id = "note_1", state = null, deletionBatchId = null)
        val firestoreRoot = NoteBranch(id = "note_1", state = "deleted", deletionBatchId = "whole-note_X")
        every { NoteStore.getBranch("note_1") } returns staleRoot
        every { NoteStore.getBranch("earlier") } returns NoteBranch(
            id = "earlier", state = "deleted", deletionBatchId = "selection-delete_Y",
        )
        every { NoteStore.getBranch("same_batch") } returns NoteBranch(
            id = "same_batch", state = null, deletionBatchId = null, // stale
        )
        // The Firestore reads return the AUTHORITATIVE post-softDelete state.
        mockDocument("note_1", firestoreRoot)
        mockBatchedDescendantsQuery(matchingIds = listOf("same_batch"))
        val rootRef = mockCollection.document("note_1")
        val olderRef = mockk<DocumentReference>().also { every { mockCollection.document("earlier") } returns it }
        val sameRef = mockk<DocumentReference>().also { every { mockCollection.document("same_batch") } returns it }
        val batch = mockBatch()
        val capturedRefs = mutableListOf<DocumentReference>()
        every { batch.set(capture(capturedRefs), any<Map<String, Any?>>(), any<SetOptions>()) } returns batch

        repository.undeleteNote("note_1").getOrThrow()

        // With the fix, the older-batch descendant stays deleted even
        // though NoteStore's view of root looked LIVE. The Firestore-truth
        // of root.batchId scopes the restore correctly.
        assertTrue("root must be restored", capturedRefs.contains(rootRef))
        assertTrue("same-batch descendant should be restored", capturedRefs.contains(sameRef))
        assertFalse(
            "older-batch descendant must NOT be restored even when NoteStore is stale",
            capturedRefs.contains(olderRef),
        )
    }

    // endregion

    // region NoteStore-loaded invariant guard

    @Test
    fun `saveNote fails with NoteStoreNotLoadedException when NoteStore not loaded`() = runTest {
        every { NoteStore.isLoaded() } returns false
        val result = repository.saveNote(
            "note_1",
            listOf(NoteLine("Hello", "note_1")),
            extraOpsBuilder = null, childrenBases = null,
        )
        val ex = result.exceptionOrNull()
        assertTrue(ex is NoteStore.NoteStoreNotLoadedException)
        assertEquals("saveNote", (ex as NoteStore.NoteStoreNotLoadedException).operation)
        assertEquals("note_1", ex.noteId)
    }

    @Test
    fun `softDeleteNote fails with NoteStoreNotLoadedException when NoteStore not loaded`() = runTest {
        every { NoteStore.isLoaded() } returns false
        val result = repository.softDeleteNote("note_1")
        val ex = result.exceptionOrNull()
        assertTrue(ex is NoteStore.NoteStoreNotLoadedException)
        assertEquals("softDeleteNote", (ex as NoteStore.NoteStoreNotLoadedException).operation)
    }

    @Test
    fun `undeleteNote fails with NoteStoreNotLoadedException when NoteStore not loaded`() = runTest {
        every { NoteStore.isLoaded() } returns false
        val result = repository.undeleteNote("note_1")
        val ex = result.exceptionOrNull()
        assertTrue(ex is NoteStore.NoteStoreNotLoadedException)
        assertEquals("undeleteNote", (ex as NoteStore.NoteStoreNotLoadedException).operation)
    }

    @Test
    fun `saveNoteFromText fails with NoteStoreNotLoadedException when NoteStore not loaded`() = runTest {
        every { NoteStore.isLoaded() } returns false
        val result = repository.saveNoteFromText("note_1", "Hello")
        val ex = result.exceptionOrNull()
        assertTrue(ex is NoteStore.NoteStoreNotLoadedException)
        assertEquals("saveNoteFromText", (ex as NoteStore.NoteStoreNotLoadedException).operation)
    }

    @Test
    fun `NoteStoreNotLoadedException carries a stack trace pointing at NoteRepository`() = runTest {
        every { NoteStore.isLoaded() } returns false
        val ex = repository.softDeleteNote("note_1").exceptionOrNull()
        assertNotNull(ex)
        val stack = ex!!.stackTraceToString()
        assertTrue(
            "Expected stack to mention NoteRepository, got: $stack",
            stack.contains("NoteRepository"),
        )
    }

    // endregion

    // region Phase 6 flip (F1) — save-boundary structural-parent cross-check
    //
    // planSave cross-checks the pointer-derived parent (threaded onto NoteLine as
    // a positional parentIndex) against the tab derivation on every threaded save,
    // and — for whitelisted canary notes — WRITES parents from the pointer instead
    // of tabs. The shadow always runs; the whitelist only picks the write source.
    // Mirror of web NoteRepository.test.ts "Phase 6 flip (F1) save-boundary".

    /** Root, A (top-level), B indented under A. tabs and pointers AGREE (B→A=1). */
    private fun consistentLines() = listOf(
        NoteLine("Root", "note_1", parentIndex = 0),
        NoteLine("A", "a1", parentIndex = 0),
        NoteLine("\tB", "b1", parentIndex = 1),
    )

    /** Same text ('\tB' → tab parent A/index 1) but the pointer says root (0). */
    private fun divergentLines() = listOf(
        NoteLine("Root", "note_1", parentIndex = 0),
        NoteLine("A", "a1", parentIndex = 0),
        NoteLine("\tB", "b1", parentIndex = 0),
    )

    private fun captureSaveData(): MutableList<Map<String, Any?>> {
        val batch = mockBatch()
        val captured = mutableListOf<Map<String, Any?>>()
        every { batch.set(any(), capture(captured), any<SetOptions>()) } returns batch
        every { batch.set(any(), capture(captured)) } returns batch
        return captured
    }

    private fun parentIdWrittenFor(captured: List<Map<String, Any?>>, content: String): Any? =
        captured.firstOrNull { it["content"] == content }?.get("parentNoteId")

    @Test
    fun `F1 non-whitelisted consistent pointers writes tab parent and records nothing`() = runTest {
        mockkObject(StructuralMismatchStore)
        every { StructuralMismatchStore.record(any(), any(), any()) } just Runs
        val captured = captureSaveData()

        repository.saveNote("note_1", consistentLines(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals("a1", parentIdWrittenFor(captured, "B"))
        verify(exactly = 0) { StructuralMismatchStore.record(any(), any(), any()) }
    }

    @Test
    fun `F1 whitelisted consistent pointers writes identical parent`() = runTest {
        StructuralWriteWhitelist.setEnabled(true)
        StructuralWriteWhitelist.add("note_1")
        val captured = captureSaveData()

        repository.saveNote("note_1", consistentLines(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals("a1", parentIdWrittenFor(captured, "B"))
    }

    @Test
    fun `F1 whitelisted divergent WRITES from the pointer not the tab parent`() = runTest {
        StructuralWriteWhitelist.setEnabled(true)
        StructuralWriteWhitelist.add("note_1")
        mockkObject(StructuralMismatchStore)
        every { StructuralMismatchStore.record(any(), any(), any()) } just Runs
        val captured = captureSaveData()

        repository.saveNote("note_1", divergentLines(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals("note_1", parentIdWrittenFor(captured, "B")) // pointer, not 'a1'
        verify { StructuralMismatchStore.record("note_1", any(), MismatchSource.SAVE_BOUNDARY) }
    }

    @Test
    fun `F1 non-whitelisted divergent still RECORDS but writes the tab parent`() = runTest {
        mockkObject(StructuralMismatchStore)
        every { StructuralMismatchStore.record(any(), any(), any()) } just Runs
        val captured = captureSaveData()

        repository.saveNote("note_1", divergentLines(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertEquals("a1", parentIdWrittenFor(captured, "B")) // tabs — not whitelisted
        verify { StructuralMismatchStore.record("note_1", any(), MismatchSource.SAVE_BOUNDARY) }
    }

    @Test
    fun `F1 throwing oracle enabled a divergence aborts the save`() = runTest {
        setStructuralParentOracle(true)
        mockBatch()

        val result = repository.saveNote("note_1", divergentLines(), extraOpsBuilder = null, childrenBases = null)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("save-boundary") == true)
    }

    @Test
    fun `F1 records coverage shapes on a canary write`() = runTest {
        StructuralWriteWhitelist.setEnabled(true)
        StructuralWriteWhitelist.add("note_1")
        mockkObject(StructuralCoverageStore)
        val labels = mutableListOf<String>()
        every { StructuralCoverageStore.record(capture(labels), any()) } just Runs
        captureSaveData()

        // Root, A (top), B under A, C under B — C is a grandchild (nested).
        repository.saveNote("note_1", listOf(
            NoteLine("Root", "note_1", parentIndex = 0),
            NoteLine("A", "a1", parentIndex = 0),
            NoteLine("\tB", "b1", parentIndex = 1),
            NoteLine("\t\tC", "c1", parentIndex = 2),
        ), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        assertTrue(labels.contains("f1-canary-save"))
        assertTrue(labels.contains("f1-nested"))
    }

    @Test
    fun `F1 does not record coverage for a non-whitelisted note`() = runTest {
        mockkObject(StructuralCoverageStore)
        every { StructuralCoverageStore.record(any(), any()) } just Runs
        captureSaveData()

        repository.saveNote("note_1", consistentLines(), extraOpsBuilder = null, childrenBases = null).getOrThrow()

        verify(exactly = 0) { StructuralCoverageStore.record(any(), any()) }
    }

    @Test
    fun `F1 non-editor lines with no parentIndex skip the pointer path entirely`() = runTest {
        mockkObject(StructuralMismatchStore)
        every { StructuralMismatchStore.record(any(), any(), any()) } just Runs
        val captured = captureSaveData()

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Root", "note_1"), NoteLine("A", "a1"), NoteLine("\tB", "b1")),
            extraOpsBuilder = null,
            childrenBases = null,
        ).getOrThrow()

        assertEquals("a1", parentIdWrittenFor(captured, "B"))
        verify(exactly = 0) { StructuralMismatchStore.record(any(), any(), any()) }
    }

    // endregion

    // region Concurrent stray survival + self-heal (was a data-loss bug — pre-existing, not F1)
    //
    // A stale-remote merge clobbered client A's line X out of its parent's
    // `children` list, leaving X a stray (parentId still points into the tree).
    // Reconstruction keeps X (parentId-authoritative) and flags "needs fix"; the
    // next "Fix" save used to soft-delete X (children-list survival) AND leave the
    // note still needing a fix. The fix makes survival parentId-authoritative and
    // re-links the stray so the note self-heals. Mirror of web NoteRepository.test.

    private fun wireBranch(b: NoteBranch): DocumentReference {
        val ref = mockk<DocumentReference>()
        every { ref.id } returns b.id
        every { mockCollection.document(b.id) } returns ref
        every { NoteStore.getBranch(b.id) } returns b
        return ref
    }

    /** Root note_1 children [a1,b1,y1]; x1 is a stray (parentId=note_1, dropped
     *  from the parent's children by a stale-merge clobber). */
    private fun wireClobberedTree() {
        listOf(
            NoteBranch(id = "note_1", selfLine = "Root", children = listOf("a1", "b1", "y1")),
            NoteBranch(id = "a1", selfLine = "A", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "b1", selfLine = "B", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "y1", selfLine = "Y", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "x1", selfLine = "X", parentId = "note_1", rootId = "note_1"),
        ).forEach { wireBranch(it) }
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("a1", "b1", "y1", "x1")
    }

    @Test
    fun `concurrent stray survives and is not re-linked by a non-originator save`() = runTest {
        wireClobberedTree()
        val batch = mockBatch()
        val refs = mutableListOf<DocumentReference>()
        val data = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(refs), capture(data), any<SetOptions>()) } returns batch
        every { batch.set(capture(refs), capture(data)) } returns batch

        // Client B (the "winner", never had X): local lines [Root, A, B, Y].
        repository.saveNote(
            "note_1",
            listOf(NoteLine("Root", "note_1"), NoteLine("A", "a1"), NoteLine("B", "b1"), NoteLine("Y", "y1")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("a1", "b1")),
        ).getOrThrow()

        // X survives (not soft-deleted)…
        val xDeleted = refs.indices.any { refs[it].id == "x1" && data[it]["state"] == NoteState.DELETED }
        assertFalse("stray X must not be soft-deleted", xDeleted)
        // …and is left orphaned — no write re-links it (its parent's children come
        // out unchanged). The originator heals it.
        @Suppress("UNCHECKED_CAST")
        val relinked = data.any { (it["containedNotes"] as? List<String>)?.contains("x1") == true }
        assertFalse("non-originator must not re-link the stray", relinked)
    }

    @Test
    fun `the ORIGINATOR save re-links the stray in its editor position`() = runTest {
        wireClobberedTree()
        val batch = mockBatch()
        val refs = mutableListOf<DocumentReference>()
        val data = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(refs), capture(data), any<SetOptions>()) } returns batch
        every { batch.set(capture(refs), capture(data)) } returns batch

        // Originator still holds X in its editor between A and B.
        repository.saveNote(
            "note_1",
            listOf(
                NoteLine("Root", "note_1"),
                NoteLine("A", "a1"),
                NoteLine("X", "x1"), // X in position
                NoteLine("B", "b1"),
            ),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("a1", "b1")),
        ).getOrThrow()

        // Normal merge places X between a1 and b1 and anchors the peer's y1.
        val rootIdx = refs.indexOfFirst { it.id == "note_1" }
        assertEquals(listOf("a1", "x1", "b1", "y1"), data[rootIdx]["containedNotes"])
    }

    @Test
    fun `ORIGINATOR re-links its own line even when its base already had it`() = runTest {
        // The originator had already SAVED X (base includes X); a peer's stale write
        // then clobbered X out of the note's children. The 3-way merge would read
        // "base has X, remote doesn't ⇒ deleted" and drop it, making the heal a
        // no-op. X's doc is a live stray, so it must be kept and re-linked.
        listOf(
            NoteBranch(id = "note_1", selfLine = "Root", children = listOf("a1", "y1")), // X clobbered out
            NoteBranch(id = "a1", selfLine = "A", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "y1", selfLine = "Y", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "x1", selfLine = "X", parentId = "note_1", rootId = "note_1"), // live stray
        ).forEach { wireBranch(it) }
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("a1", "y1", "x1")

        val batch = mockBatch()
        val refs = mutableListOf<DocumentReference>()
        val data = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(refs), capture(data), any<SetOptions>()) } returns batch
        every { batch.set(capture(refs), capture(data)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Root", "note_1"), NoteLine("A", "a1"), NoteLine("X", "x1")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("a1", "x1")), // base HAS x1
        ).getOrThrow()

        val rootIdx = refs.indexOfFirst { it.id == "note_1" }
        assertEquals(listOf("a1", "y1", "x1"), data[rootIdx]["containedNotes"])
    }

    @Test
    fun `genuine user deletion is still soft-deleted`() = runTest {
        // D was present at session start (in base + children); the user removed it.
        listOf(
            NoteBranch(id = "note_1", selfLine = "Root", children = listOf("a1", "d1")),
            NoteBranch(id = "a1", selfLine = "A", parentId = "note_1", rootId = "note_1"),
            NoteBranch(id = "d1", selfLine = "D", parentId = "note_1", rootId = "note_1"),
        ).forEach { wireBranch(it) }
        every { NoteStore.getDescendantBranchIds("note_1") } returns setOf("a1", "d1")

        val batch = mockBatch()
        val refs = mutableListOf<DocumentReference>()
        val data = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(refs), capture(data), any<SetOptions>()) } returns batch
        every { batch.set(capture(refs), capture(data)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Root", "note_1"), NoteLine("A", "a1")),
            extraOpsBuilder = null,
            childrenBases = mapOf("note_1" to listOf("a1", "d1")),
        ).getOrThrow()

        val dDeleted = refs.indices.any { refs[it].id == "d1" && data[it]["state"] == NoteState.DELETED }
        assertTrue("user-deleted D must still be soft-deleted", dDeleted)
    }

    @Test
    fun `stamps userId when a real-id line has no existing doc (pre-allocated)`() = runTest {
        // copy-reference on an unsaved line pre-allocates a real id (newNoteRef().id)
        // WITHOUT creating the doc. On save the line looks "existing" (real id) so it
        // takes the update path with no userId — but the doc doesn't exist, so the
        // merge CREATES it, and prod rules deny a create with no userId.
        wireBranch(NoteBranch(id = "note_1", selfLine = "Root")) // root exists
        // Child's doc ref is addressable, but its doc does NOT exist (getBranch → null
        // via the default setUp stub), simulating the pre-allocated-but-unsaved id.
        every { mockCollection.document("preAllocatedRealId") } returns
            mockk<DocumentReference> { every { id } returns "preAllocatedRealId" }

        val batch = mockBatch()
        val refs = mutableListOf<DocumentReference>()
        val data = mutableListOf<Map<String, Any?>>()
        every { batch.set(capture(refs), capture(data), any<SetOptions>()) } returns batch
        every { batch.set(capture(refs), capture(data)) } returns batch

        repository.saveNote(
            "note_1",
            listOf(NoteLine("Root", "note_1"), NoteLine("\tChild", "preAllocatedRealId")),
            extraOpsBuilder = null,
            childrenBases = null,
        ).getOrThrow()

        val childIdx = refs.indexOfFirst { it.id == "preAllocatedRealId" }
        assertTrue("expected a write for the pre-allocated child", childIdx >= 0)
        assertEquals(USER_ID, data[childIdx]["userId"])
        assertNotNull(data[childIdx]["createdAt"])
    }

    // endregion

    companion object {
        private const val USER_ID = "test_user_id"
    }
}
