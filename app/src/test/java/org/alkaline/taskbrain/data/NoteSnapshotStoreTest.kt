package org.alkaline.taskbrain.data

import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Disk round-trip + eviction + invalidation for the cold-start snapshot cache.
 * Uses a real temp directory (the store's file logic is Context-free via
 * [NoteSnapshotStore.attachForTest]), so these exercise actual serialization
 * and file IO rather than mocks.
 */
class NoteSnapshotStoreTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private val user = "user_1"

    @Before
    fun setUp() = NoteSnapshotStore.attachForTest(tmp.newFolder("snapshots"))

    @After
    fun tearDown() = NoteSnapshotStore.detachForTest()

    private fun snapshot(
        noteId: String,
        lines: List<NoteLine> = listOf(NoteLine("Main line", noteId)),
        contained: List<String> = emptyList(),
        results: Map<String, DirectiveResult> = emptyMap(),
        dirty: Boolean = false,
    ) = NoteSnapshot(
        noteId = noteId,
        isDeleted = false,
        showCompleted = true,
        lines = lines,
        containedNoteIds = contained,
        directiveResults = results,
        dirty = dirty,
    )

    @Test
    fun `round-trips main note lines with branchIds and structural parents`() {
        // parentBranchId must round-trip so the cold-start bootstrap paints
        // correct indentation before the hydrate (NoteLine equality includes it).
        val lines = listOf(
            NoteLine("Parent", "note_1", parentBranchId = null),
            NoteLine("Child", "child_1", parentBranchId = "note_1"),
        )
        NoteSnapshotStore.write(user, snapshot("note_1", lines = lines))

        val read = NoteSnapshotStore.read(user, "note_1")!!
        assertEquals(lines, read.lines)
        assertEquals("note_1", read.lines[1].parentBranchId)
        assertTrue(read.showCompleted)
        assertFalse(read.dirty)
    }

    @Test
    fun `round-trips an embedded view result so the view can paint from disk`() {
        // Embedded note carries its per-line branchIds (a tab-indented child too),
        // so a cold-start inline-edit session can be built from the snapshot
        // without waiting for the Firestore hydrate to resolve line ids.
        val embeddedLines = listOf(
            NoteLine("Embedded note first line", "embed_1"),
            NoteLine("\tsub task", "embed_child_1"),
        )
        val embedded = NoteBranch(
            id = "embed_1",
            userId = user,
            path = "inbox/task",
            selfLine = "Embedded note first line",
        ).toNote().copy(
            lines = embeddedLines,
            text = embeddedLines.joinToString("\n") { it.content },
        )
        val view = ViewVal(listOf(embedded), listOf("Embedded rendered content"))
        val results = mapOf(
            DirectiveResult.hashDirective("{view(find())}") to DirectiveResult.success(view, collapsed = false),
        )

        NoteSnapshotStore.write(
            user,
            snapshot("note_1", contained = listOf("embed_1"), results = results),
        )

        val read = NoteSnapshotStore.read(user, "note_1")!!
        val hash = DirectiveResult.hashDirective("{view(find())}")
        val restored = read.directiveResults[hash]!!.toValue() as ViewVal
        assertEquals(1, restored.notes.size)
        assertEquals("Embedded note first line\n\tsub task", restored.notes[0].text)
        // The embedded note's per-line identity must survive the full disk
        // round-trip (ViewVal serialization + NoteSnapshotStore JSON), tabs and all.
        assertEquals(embeddedLines, restored.notes[0].lines)
        assertEquals(listOf("Embedded rendered content"), restored.renderedContents)
        assertEquals(listOf("embed_1"), read.containedNoteIds)
        // collapsed must survive so the view restores expanded/collapsed as saved.
        assertFalse(read.directiveResults[hash]!!.collapsed)
    }

    @Test
    fun `legacy embedded view result without lines restores null lines`() {
        // A snapshot written before embedded-note lines were serialized: the
        // note map has `content` but no `lines`. Deserialize must yield
        // Note.lines == null so the cold-start reader falls through to
        // loadNoteAwait instead of synthesizing a tree.
        val embedded = NoteBranch(
            id = "embed_1", userId = user, path = "inbox/task",
            selfLine = "Embedded note first line",
        ).toNote()
        val view = ViewVal(listOf(embedded), listOf("Embedded rendered content"))
        val results = mapOf(
            DirectiveResult.hashDirective("{view(find())}") to DirectiveResult.success(view, collapsed = false),
        )

        NoteSnapshotStore.write(user, snapshot("note_1", results = results))

        val read = NoteSnapshotStore.read(user, "note_1")!!
        val hash = DirectiveResult.hashDirective("{view(find())}")
        val restored = read.directiveResults[hash]!!.toValue() as ViewVal
        assertNull(restored.notes[0].lines)
    }

    @Test
    fun `read returns null for an absent note`() {
        assertNull(NoteSnapshotStore.read(user, "missing"))
    }

    @Test
    fun `snapshots are isolated per user`() {
        NoteSnapshotStore.write(user, snapshot("note_1", lines = listOf(NoteLine("A", "note_1"))))
        assertNull(NoteSnapshotStore.read("other_user", "note_1"))
    }

    @Test
    fun `eviction caps the per-user snapshot count`() {
        // 20 distinct notes; the store must bound to its 16-file cap.
        repeat(20) { i -> NoteSnapshotStore.write(user, snapshot("note_$i")) }
        val count = tmp.root.resolve("snapshots").resolve(user).listFiles()?.size ?: 0
        assertTrue("expected <= 16 snapshot files, got $count", count in 1..16)
    }

    @Test
    fun `invalidateContaining marks the main note snapshot dirty`() {
        NoteSnapshotStore.write(user, snapshot("note_1"))
        NoteSnapshotStore.invalidateContaining(user, setOf("note_1"))
        assertTrue(NoteSnapshotStore.read(user, "note_1")!!.dirty)
    }

    @Test
    fun `invalidateContaining marks a snapshot dirty when a contained note changes`() {
        NoteSnapshotStore.write(user, snapshot("note_1", contained = listOf("embed_1")))
        NoteSnapshotStore.invalidateContaining(user, setOf("embed_1"))
        assertTrue(NoteSnapshotStore.read(user, "note_1")!!.dirty)
    }

    @Test
    fun `invalidateContaining leaves unrelated snapshots clean`() {
        NoteSnapshotStore.write(user, snapshot("note_1", contained = listOf("embed_1")))
        NoteSnapshotStore.invalidateContaining(user, setOf("unrelated"))
        assertFalse(NoteSnapshotStore.read(user, "note_1")!!.dirty)
    }

    @Test
    fun `clearUser drops all snapshots for that user`() {
        NoteSnapshotStore.write(user, snapshot("note_1"))
        NoteSnapshotStore.write(user, snapshot("note_2"))
        NoteSnapshotStore.clearUser(user)
        assertNull(NoteSnapshotStore.read(user, "note_1"))
        assertNull(NoteSnapshotStore.read(user, "note_2"))
    }

    @Test
    fun `a corrupt snapshot file reads as null and is dropped`() {
        NoteSnapshotStore.write(user, snapshot("note_1"))
        tmp.root.resolve("snapshots").resolve(user).resolve("note_1.json")
            .writeText("{ not valid json")
        assertNull(NoteSnapshotStore.read(user, "note_1"))
    }

    // The first paint needs the collapse state and completed-occurrence rows, not just lines + directives.
    @Test
    fun `collapse settings and occurrence history round-trip and patch without a content write`() {
        val settings = mapOf(DEFAULT_DEVICE to mapOf("parent" to mapOf("future" to "collapsed"), DISPLAY_DEFAULT to mapOf("completed" to "expanded")))
        val occurrence = LineHistoryEntry("ping", 1_766_000_000_000L, "☑", "2026-12-25T11:41:21", null)
        NoteSnapshotStore.write(user, snapshot("n1").copy(displaySettings = settings, occurrences = listOf(occurrence)))
        val read = NoteSnapshotStore.read(user, "n1")!!
        assertEquals(settings, read.displaySettings)
        assertEquals(listOf(occurrence), read.occurrences)

        val newer = occurrence.copy(anchorMs = occurrence.anchorMs + 86_400_000L, resolvedAt = "2026-12-26T09:00:00")
        NoteSnapshotStore.patch(user, "n1") { it.copy(occurrences = listOf(newer)) }
        assertEquals(listOf(newer), NoteSnapshotStore.read(user, "n1")!!.occurrences)
        assertEquals(settings, NoteSnapshotStore.read(user, "n1")!!.displaySettings)
        // No snapshot, no file: a patch never creates one (only a loaded note writes a whole snapshot).
        NoteSnapshotStore.patch(user, "absent") { it.copy(occurrences = listOf(newer)) }
        assertNull(NoteSnapshotStore.read(user, "absent"))
    }

    // The open note's snapshot is rewritten by its ViewModel, not dirtied (our own save's echo).
    @Test
    fun `invalidation skips the open note but still dirties others embedding the change`() {
        NoteSnapshotStore.write(user, snapshot("open", contained = listOf("embedded")))
        NoteSnapshotStore.write(user, snapshot("other", contained = listOf("open")))
        NoteSnapshotStore.invalidateContaining(user, setOf("open", "embedded"), exceptNoteId = "open")
        assertFalse(NoteSnapshotStore.read(user, "open")!!.dirty)
        assertTrue(NoteSnapshotStore.read(user, "other")!!.dirty)
    }
}
