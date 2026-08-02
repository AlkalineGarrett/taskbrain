package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression: moving a child up past a blank line (device note "scratch
 * testing", 2026-08-02) drifted `parentBranchId` from the tab layout. Move
 * seeded depth from the pointer chain then permuted it; across a gap that
 * diverges from the text. Now it re-derives from the destination text.
 *
 * Cross-platform mirror: web/src/__tests__/editor/moveDriftRepro.test.ts.
 */
class MoveDriftReproTest {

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

    // Each step moves the line at index `i` up (dir -1) or down (dir +1).
    private val STEPS: List<Pair<Int, Int>> =
        (1..4).flatMap { i -> listOf(i to -1, i to 1) }

    private fun sequences(depth: Int): List<List<Pair<Int, Int>>> {
        if (depth == 0) return listOf(emptyList())
        val rests = sequences(depth - 1)
        val out = mutableListOf<List<Pair<Int, Int>>>()
        for (rest in rests) for (s in STEPS) out.add(listOf(s) + rest)
        return out
    }

    @Test
    fun `move never drifts parentBranchId from tabs`() {
        val failures = mutableListOf<String>()
        for (len in 1..3) {
            for (seq in sequences(len)) {
                val c = build()
                setStructuralParentOracle(true)
                try {
                    for ((i, dir) in seq) {
                        val target = if (dir < 0) i - 1 else i + 1
                        if (target < 1 || target >= c.state.lines.size) continue
                        c.state.moveLinesInternal(i..i, target)
                    }
                } catch (e: Exception) {
                    val desc = seq.joinToString(" -> ") { (i, d) -> (if (d < 0) "up" else "dn") + "($i)" }
                    failures.add("$desc :: ${e.message}")
                } finally {
                    setStructuralParentOracle(false)
                }
            }
        }
        assertEquals(emptyList<String>(), failures.take(5))
    }
}
