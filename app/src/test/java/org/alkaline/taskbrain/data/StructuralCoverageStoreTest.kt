package org.alkaline.taskbrain.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6 coverage store: counts EXECUTIONS of each parentBranchId path (not
 * failures), enumerates every known path (zeros included) so the soak can see
 * what has not been exercised, and tracks distinct notes per path. Persistence
 * is a no-op here (no SharedPreferences attached), matching the in-memory path.
 *
 * Cross-platform mirror: web/src/__tests__/data/StructuralCoverageStore.test.ts —
 * keep KNOWN_PATHS and report semantics in sync.
 */
class StructuralCoverageStoreTest {

    @Before
    fun setUp() = StructuralCoverageStore.clear()

    @After
    fun tearDown() = StructuralCoverageStore.clear()

    @Test
    fun `starts with zero paths exercised`() {
        assertEquals(0, StructuralCoverageStore.exercisedCount)
    }

    @Test
    fun `counts executions and increments the exercised count`() {
        StructuralCoverageStore.record("indent")
        StructuralCoverageStore.record("indent")
        StructuralCoverageStore.record("merge")
        assertEquals(2, StructuralCoverageStore.exercisedCount)
        val report = StructuralCoverageStore.formatForClipboard()
        assertTrue(report.contains("indent"))
        assertTrue(report.contains("2/${StructuralCoverageStore.KNOWN_PATHS.size} paths exercised"))
    }

    @Test
    fun `lists unexercised paths with a marker (the whole point)`() {
        StructuralCoverageStore.record("indent")
        val report = StructuralCoverageStore.formatForClipboard()
        for (p in StructuralCoverageStore.KNOWN_PATHS) assertTrue(report.contains(p.label))
        val splitLine = report.lines().first { it.contains("split") }
        val indentLine = report.lines().first { it.contains("indent") }
        assertTrue(splitLine.contains("!"))
        assertFalse(indentLine.contains("!"))
    }

    @Test
    fun `tracks distinct notes for check paths`() {
        StructuralCoverageStore.record("stored-check", "note-a")
        StructuralCoverageStore.record("stored-check", "note-b")
        StructuralCoverageStore.record("stored-check", "note-a") // dup — not double-counted
        val line = StructuralCoverageStore.formatForClipboard().lines().first { it.contains("stored-check") }
        assertTrue(line.contains("x3")) // three executions
        assertTrue(line.contains("notes=2")) // two distinct notes
    }

    @Test
    fun `ignores unknown labels rather than inventing a path`() {
        StructuralCoverageStore.record("not-a-real-path")
        assertEquals(0, StructuralCoverageStore.exercisedCount)
    }

    @Test
    fun `clear resets the counts`() {
        StructuralCoverageStore.record("paste")
        StructuralCoverageStore.clear()
        assertEquals(0, StructuralCoverageStore.exercisedCount)
    }

    @Test
    fun `known paths mirror web minus the agent-rewrite path`() {
        val labels = StructuralCoverageStore.KNOWN_PATHS.map { it.label }
        assertFalse("Android has no agent-rewrite path", labels.contains("agent-rewrite"))
        // The load-bearing ops are all present.
        for (expected in listOf("indent", "unindent", "move", "recycle", "split", "merge", "stored-check")) {
            assertTrue(expected, labels.contains(expected))
        }
    }
}
