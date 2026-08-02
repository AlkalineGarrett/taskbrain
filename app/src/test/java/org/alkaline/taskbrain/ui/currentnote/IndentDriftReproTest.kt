package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression: an `indent -> unindent` round-trip on the device note "scratch
 * testing" left `parentBranchId` disagreeing with the tab layout (oracle POINTER
 * drift, 2026-08-02). Two gap sources: (1) indent counted an EMPTY line as a
 * valid previous sibling, and (2) indent/unindent seeded depth from the pointer
 * chain (`tabDepthsFromStructure`) while mutating the text — a gap made the two
 * diverge and the reassigned pointers stopped matching the text.
 *
 * Exhaustively drives every indent/unindent sequence up to length 4 over a
 * structure with an empty line and a subtree, throwing oracle on, asserting none
 * drift.
 *
 * Cross-platform mirror: web/src/__tests__/editor/indentDriftRepro.test.ts.
 */
class IndentDriftReproTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    private fun build(): EditorController =
        controllerWith(
            "🧪scratch testing" to listOf("root"),
            "" to listOf("e"),
            "• Here is a line" to listOf("h"),
            "\t• Shallower" to listOf("s"),
            "\t• Deeper line" to listOf("d"),
        )

    private val OPS = listOf("indent", "unindent")
    private val TARGETS = listOf(1, 2, 3, 4) // empty, Here, Shallower, Deeper

    private fun sequences(depth: Int): List<List<Pair<Int, String>>> {
        if (depth == 0) return listOf(emptyList())
        val rests = sequences(depth - 1)
        val out = mutableListOf<List<Pair<Int, String>>>()
        for (rest in rests) for (t in TARGETS) for (op in OPS) out.add(listOf(t to op) + rest)
        return out
    }

    @Test
    fun `indent-unindent never drift parentBranchId from tabs`() {
        val failures = mutableListOf<String>()
        for (len in 1..4) {
            for (seq in sequences(len)) {
                val c = build()
                setStructuralParentOracle(true)
                try {
                    for ((target, op) in seq) {
                        c.state.focusedLineIndex = target
                        c.state.clearSelection()
                        if (op == "indent") c.state.indentInternal() else c.state.unindentInternal()
                    }
                } catch (e: Exception) {
                    val desc = seq.joinToString(" -> ") { (t, o) -> "$o($t)" }
                    failures.add("$desc :: ${e.message}")
                } finally {
                    setStructuralParentOracle(false)
                }
            }
        }
        assertEquals(emptyList<String>(), failures.take(5))
    }
}
