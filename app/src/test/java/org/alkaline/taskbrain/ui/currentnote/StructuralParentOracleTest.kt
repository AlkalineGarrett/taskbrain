package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 dual-write oracle — proves the consistency check has teeth before it
 * guards the site-by-site structural conversion. Positive: a freshly-loaded
 * (seeded) note is consistent. Negative: a construction site that leaves
 * `parentBranchId` at its default is caught, both directly and via
 * `notifyChange` when the oracle is enabled.
 *
 * Cross-platform mirror: web/src/__tests__/editor/structuralParentOracle.test.ts.
 */
class StructuralParentOracleTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    @Test
    fun `passes on a freshly-seeded note (init derives parentBranchId from tabs)`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "\tA1" to listOf("a1"),
        )
        // Should not throw.
        assertParentBranchIdsConsistent(c.state.lines)
    }

    @Test
    fun `catches a line added without its structural parent set`() {
        val c = controllerWith("Root" to listOf("root"))
        // Unconverted-mutation stand-in: a flush line whose parent should be
        // "root" but is left at the null default.
        c.state.lines.add(LineState("B", branchIds = listOf("b")))
        val ex = assertThrows(IllegalStateException::class.java) {
            assertParentBranchIdsConsistent(c.state.lines)
        }
        assertTrue(ex.message!!.contains("structural-parent-oracle"))
    }

    @Test
    fun `fires from notifyChange only when enabled`() {
        val c = controllerWith("Root" to listOf("root"))
        c.state.lines.add(LineState("B", branchIds = listOf("b"))) // drift present

        // Off by default: the production path is untouched.
        c.state.notifyChange()

        // On: the drift is surfaced loudly.
        setStructuralParentOracle(true)
        assertThrows(IllegalStateException::class.java) {
            c.state.notifyChange()
        }
    }
}
