package org.alkaline.taskbrain.ui.currentnote

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import java.util.Date
import org.junit.Test

/**
 * [directiveResultsStableSignature] is the self-echo guard for embedded {view}
 * directives. The Firestore echo of our own embedded-note write re-runs
 * computeDirectiveResults and yields a fresh ViewVal whose notes differ only in
 * volatile metadata (updatedAt) and depth-tab re-prefixing — churning
 * directiveResults identity and re-rendering (blinking) the embedded editors.
 *
 * Contract, pinned here:
 *  - a self-echo (same content, new updatedAt, re-prefixed tabs) → SAME signature
 *    (the previous directiveResults instance is retained; no re-render)
 *  - any real change the view renders (line content, added/removed note, collapse,
 *    error) → DIFFERENT signature (flows through — never a stale view)
 */
class DirectiveResultsStableSignatureTest {

    private fun note(id: String, lineContents: List<String>, updatedMillis: Long): Note {
        val text = lineContents.joinToString("\n")
        val lines = lineContents.mapIndexed { i, c -> NoteLine(content = c, branchId = "$id-b$i") }
        return NoteBranch(
            id = id,
            userId = "u",
            path = "inbox/x",
            selfLine = text,
            updatedAt = Timestamp(Date(updatedMillis)),
        ).toNote().copy(lines = lines)
    }

    private fun viewResult(notes: List<Note>, rendered: List<String>, collapsed: Boolean = true) =
        DirectiveResult.success(ViewVal(notes, rendered), collapsed)

    private fun noteResult(note: Note, collapsed: Boolean = true) =
        DirectiveResult.success(NoteVal(note), collapsed)

    private fun sig(vararg entries: Pair<String, DirectiveResult>) =
        directiveResultsStableSignature(mapOf(*entries))

    @Test
    fun `self-echo differing only by updatedAt and depth tabs is the same signature`() {
        // Optimistic: line has no depth tab, updatedAt = t1.
        val optimistic = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk", "call bob"), updatedMillis = 1000)),
                rendered = listOf("buy milk\ncall bob"),
            )
        )
        // Echo: SAME content, but the reconstruction re-prefixed a depth tab on a line
        // and the server stamped a new updatedAt. Nothing the view renders changed.
        val echo = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk", "\tcall bob"), updatedMillis = 9999)),
                rendered = listOf("buy milk\ncall bob"),
            )
        )
        assertEquals("self-echo must not churn the signature", optimistic, echo)
    }

    @Test
    fun `adding an alarm marker to a line changes the signature`() {
        val before = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk"), updatedMillis = 1000)),
                rendered = listOf("buy milk"),
            )
        )
        // The alarm-create the flicker repro exercised: a marker is added to the line.
        val after = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk ⏰abc123"), updatedMillis = 1000)),
                rendered = listOf("buy milk ⏰abc123"),
            )
        )
        assertNotEquals("a real content change must flow through", before, after)
    }

    @Test
    fun `toggling collapsed changes the signature`() {
        val collapsed = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk"), updatedMillis = 1000)),
                rendered = listOf("buy milk"),
                collapsed = true,
            )
        )
        val expanded = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk"), updatedMillis = 1000)),
                rendered = listOf("buy milk"),
                collapsed = false,
            )
        )
        assertNotEquals("expand/collapse must flow through", collapsed, expanded)
    }

    @Test
    fun `adding a note to the view changes the signature`() {
        val one = sig(
            "k" to viewResult(
                listOf(note("n1", listOf("buy milk"), updatedMillis = 1000)),
                rendered = listOf("buy milk"),
            )
        )
        val two = sig(
            "k" to viewResult(
                listOf(
                    note("n1", listOf("buy milk"), updatedMillis = 1000),
                    note("n2", listOf("new task"), updatedMillis = 1000),
                ),
                rendered = listOf("buy milk", "new task"),
            )
        )
        assertNotEquals("a note appearing in the view must flow through", one, two)
    }

    // A bare inline {note(...)} directive deserializes to a NoteVal, which also
    // serializes updatedAt — so it must be self-echo-stable too (the generalized
    // DslValue.stableSignature, not just the ViewVal special case).
    @Test
    fun `bare NoteVal self-echo differing only by updatedAt is the same signature`() {
        val optimistic = sig("k" to noteResult(note("n1", listOf("buy milk"), updatedMillis = 1000)))
        val echo = sig("k" to noteResult(note("n1", listOf("buy milk"), updatedMillis = 9999)))
        assertEquals("bare {note} self-echo must not churn the signature", optimistic, echo)
    }

    @Test
    fun `bare NoteVal content change changes the signature`() {
        val before = sig("k" to noteResult(note("n1", listOf("buy milk"), updatedMillis = 1000)))
        val after = sig("k" to noteResult(note("n1", listOf("buy oat milk"), updatedMillis = 1000)))
        assertNotEquals("a real {note} content change must flow through", before, after)
    }
}
