package org.alkaline.taskbrain.ui.currentnote

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.time.LocalDateTime
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.DirectiveResultRepository
import org.alkaline.taskbrain.dsl.directives.onceAwareKey
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The cold-start bootstrap contract: while the note store isn't loaded (so
 * `find()`-based directives can't execute), [NoteDirectiveManager.computeDirectiveResults]
 * must serve a persisted `{view}` result primed from the on-disk snapshot — this
 * is what paints the embedded view before the ~1.4s hydrate. Without a primed
 * result, a view directive resolves to nothing (the pre-existing behavior).
 */
class NoteDirectiveManagerBootstrapTest {

    private val viewSource = "{view(find())}"
    private var now = LocalDateTime.of(2026, 1, 1, 9, 0)
    private lateinit var manager: NoteDirectiveManager

    @Before
    fun setUp() {
        mockkStatic(LocalDateTime::class)
        every { LocalDateTime.now() } answers { now }
        mockkObject(NoteStore)
        // Store not loaded: notes empty (so computeDirectiveResults takes the
        // notes == null branch) and no current note.
        every { NoteStore.notes } returns MutableStateFlow(emptyList<Note>())
        every { NoteStore.getNote(any()) } returns null

        manager = NoteDirectiveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = mockk(relaxed = true),
            directiveResultRepository = mockk<DirectiveResultRepository>(relaxed = true),
            noteOperationsProvider = null,
            getCurrentNoteId = { "note_1" },
        )
    }

    @After
    fun tearDown() {
        unmockkObject(NoteStore)
        unmockkStatic(LocalDateTime::class)
    }

    private fun viewResult(): DirectiveResult {
        val embedded = NoteBranch(
            id = "embed_1",
            userId = "u",
            path = "inbox/task",
            selfLine = "Embedded first line",
        ).toNote()
        return DirectiveResult.success(ViewVal(listOf(embedded), listOf("Embedded rendered")))
    }

    @Test
    fun `serves a primed view result while the store is not loaded`() {
        manager.primeBootstrapResults(
            "note_1",
            mapOf(DirectiveResult.hashDirective(viewSource) to viewResult()),
        )

        val results = manager.computeDirectiveResults(viewSource, "note_1")

        val view = results[DirectiveResult.hashDirective(viewSource)]?.toValue() as? ViewVal
        assertTrue("expected the primed view to be served, got $results", view != null)
        assertEquals("Embedded first line", view!!.notes.single().text)
    }

    @Test
    fun `without a primed result a view directive resolves to nothing pre-hydrate`() {
        val results = manager.computeDirectiveResults(viewSource, "note_1")
        assertNull(results[DirectiveResult.hashDirective(viewSource)])
    }

    @Test
    fun `priming another note does not leak into this note`() {
        manager.primeBootstrapResults(
            "other_note",
            mapOf(DirectiveResult.hashDirective(viewSource) to viewResult()),
        )

        val results = manager.computeDirectiveResults(viewSource, "note_1")
        assertNull(results[DirectiveResult.hashDirective(viewSource)])
    }

    @Test
    fun `once directive stays cached across re-computes before persistence`() {
        // Store loaded (notes non-empty) so directives actually execute. The note's
        // persisted onceCache is empty — the computed value is only STAGED
        // (pendingOnceCacheEntries) until a save flushes it. A re-render before that
        // save must reuse the staged value, NOT recompute — otherwise {once{datetime}}
        // changes on every edit (the reported bug).
        val src = "{once{datetime}}"
        val note = NoteBranch(id = "note_1", userId = "u", selfLine = src).toNote()
        every { NoteStore.notes } returns MutableStateFlow(listOf(note))
        every { NoteStore.getNote("note_1") } returns note

        // Own manager with a no-op noteOperations provider so directive execution
        // doesn't reach FirebaseAuth (once{datetime} needs no note operations).
        val mgr = NoteDirectiveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = mockk(relaxed = true),
            directiveResultRepository = mockk<DirectiveResultRepository>(relaxed = true),
            noteOperationsProvider = { null },
            getCurrentNoteId = { "note_1" },
        )

        val key = onceAwareKey(src, "note_1")
        val v1 = mgr.computeDirectiveResults(src, "note_1", listOf("note_1"))[key]?.toValue()
        assertTrue("sanity: once{datetime} should resolve to a value", v1 != null)

        now = now.plusDays(1)
        val v2 = mgr.computeDirectiveResults(src, "note_1", listOf("note_1"))[key]?.toValue()

        assertEquals("once{} must reuse its staged value, not recompute", v1, v2)
    }

    @Test
    fun `once cache is per-note so main and embedded do not thrash`() {
        // The main note and an embedded note both have {once{datetime}}. Interleaving
        // their computes (as happens every render — main + each embedded view) must NOT
        // make either recompute: the staged once value is per-note. A single shared slot
        // would overwrite the other's stage each time → both recompute constantly.
        val src = "{once{datetime}}"
        val mainNote = NoteBranch(id = "main_n", userId = "u", selfLine = src).toNote()
        val embedNote = NoteBranch(id = "embed_n", userId = "u", selfLine = src).toNote()
        every { NoteStore.notes } returns MutableStateFlow(listOf(mainNote, embedNote))
        every { NoteStore.getNote("main_n") } returns mainNote
        every { NoteStore.getNote("embed_n") } returns embedNote

        val mgr = NoteDirectiveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = mockk(relaxed = true),
            directiveResultRepository = mockk<DirectiveResultRepository>(relaxed = true),
            noteOperationsProvider = { null },
            getCurrentNoteId = { "main_n" },
        )
        val mainKey = onceAwareKey(src, "main_n")
        val embedKey = onceAwareKey(src, "embed_n")

        // Interleave: main, embed (would overwrite main's single-slot stage).
        val m1 = mgr.computeDirectiveResults(src, "main_n", listOf("main_n"))[mainKey]?.toValue()
        now = now.plusDays(1)
        val e1 = mgr.computeDirectiveResults(src, "embed_n", listOf("embed_n"))[embedKey]?.toValue()
        now = now.plusDays(1)
        val m2 = mgr.computeDirectiveResults(src, "main_n", listOf("main_n"))[mainKey]?.toValue()
        val e2 = mgr.computeDirectiveResults(src, "embed_n", listOf("embed_n"))[embedKey]?.toValue()

        org.junit.Assert.assertNotEquals("Each note captures its own clock value", m1, e1)
        assertEquals("main once{} stable despite interleaved embedded computes", m1, m2)
        assertEquals("embedded once{} stable despite interleaved main computes", e1, e2)
    }
}
