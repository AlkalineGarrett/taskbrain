package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6 SAFETY INVARIANT: during dual-write, tabs are the authoritative
 * representation -- `planSave` and render both read them, and `parentBranchId` is
 * scaffolding. The whole "a drift is a signal, not data loss" claim rests on that
 * scaffolding being **inert**: no user-visible behavior, and nothing that reaches
 * Firestore, may depend on the value of `parentBranchId`.
 *
 * These tests enforce it by corrupting every pointer and asserting the observable
 * result (line text, i.e. the tabs that get saved) is identical to a clean run.
 * Two corruption shapes, because they push the one consumer opposite ways:
 *   - all-distinct  -> no two lines look like siblings
 *   - all-identical -> every line looks like a sibling of every other
 *
 * Cross-platform mirror: web/src/__tests__/editor/structuralScaffoldingInertness.test.ts.
 */
class StructuralScaffoldingInertnessTest {

    private fun corruptDistinct(c: EditorController) =
        c.state.lines.forEachIndexed { i, l -> l.parentBranchId = "__drift_${i}__" }

    private fun corruptIdentical(c: EditorController) =
        c.state.lines.forEach { it.parentBranchId = "__drift_same__" }

    private fun textsAfter(
        build: () -> EditorController,
        op: (EditorController) -> Unit,
        corrupt: ((EditorController) -> Unit)? = null,
    ): List<String> {
        val c = build()
        corrupt?.invoke(c)
        op(c)
        return c.state.lines.map { it.text }
    }

    private fun expectInert(
        name: String,
        build: () -> EditorController,
        op: (EditorController) -> Unit,
    ) {
        val clean = textsAfter(build, op)
        assertEquals(
            "$name: distinct-pointer corruption changed saved text",
            clean,
            textsAfter(build, op, ::corruptDistinct),
        )
        assertEquals(
            "$name: identical-pointer corruption changed saved text",
            clean,
            textsAfter(build, op, ::corruptIdentical),
        )
    }

    @Test
    fun `indent under a real previous sibling is inert`() = expectInert(
        "indent with sibling",
        {
            controllerWith(
                "Root" to listOf("root"),
                "A" to listOf("a"),
                "B" to listOf("b"),
            )
        },
        { c ->
            c.state.focusedLineIndex = 2
            c.state.clearSelection()
            c.state.indentInternal()
        },
    )

    @Test
    fun `first-child indent stays a no-op under corruption`() = expectInert(
        "first-child indent",
        {
            controllerWith(
                "Root" to listOf("root"),
                "A" to listOf("a"),
            )
        },
        { c ->
            c.state.focusedLineIndex = 1
            c.state.clearSelection()
            c.state.indentInternal()
        },
    )

    @Test
    fun `unindent is inert`() = expectInert(
        "unindent",
        {
            controllerWith(
                "Root" to listOf("root"),
                "A" to listOf("a"),
                "\tB" to listOf("b"),
            )
        },
        { c ->
            c.state.focusedLineIndex = 2
            c.state.clearSelection()
            c.state.unindentInternal()
        },
    )

    @Test
    fun `move down is inert`() = expectInert(
        "moveDown",
        {
            controllerWith(
                "Root" to listOf("root"),
                "A" to listOf("a"),
                "\tA1" to listOf("a1"),
                "B" to listOf("b"),
            )
        },
        { c ->
            c.state.focusedLineIndex = 2
            c.state.clearSelection()
            c.moveDown()
        },
    )

    @Test
    fun `split is inert`() = expectInert(
        "splitLine",
        {
            controllerWith(
                "Root" to listOf("root"),
                "Parent" to listOf("p"),
                "\tC" to listOf("c"),
            )
        },
        { c ->
            c.state.focusedLineIndex = 1
            c.state.lines[1].moveCursor(2)
            c.splitLine(c.state.lines[1].effectiveId)
        },
    )

    @Test
    fun `merge to previous line is inert`() = expectInert(
        "mergeToPreviousLine",
        {
            controllerWith(
                "Root" to listOf("root"),
                "P" to listOf("p"),
                "\tC" to listOf("c"),
            )
        },
        { c -> c.mergeToPreviousLine(1) },
    )

    @Test
    fun `sort completed to bottom is inert`() = expectInert(
        "sortCompletedToBottom",
        {
            controllerWith(
                "parent" to listOf("p"),
                "a" to listOf("a"),
                "☑ b" to listOf("b"),
                "c" to listOf("c"),
            )
        },
        { c -> c.sortCompletedToBottom() },
    )
}
