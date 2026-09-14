package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.*
import org.junit.Test
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.applyTaskAttention

class BandCollapseTest {
    @Test fun renderedAncestryCrossesNestedEmbedsAndStopsAtBranchViewRoot() {
        val state = EditorState()
        state.initFromTabbedText("B\nparent\n\tchild")
        val root = state.lines[0].effectiveId
        val parent = state.lines[1].effectiveId
        state.lines[0].parentBranchId = "outside-view"
        state.lines[1].parentBranchId = root
        state.lines[2].parentBranchId = parent
        assertEquals(listOf(parent, root, "A-view", "A", "N-view", "N"), bandAncestors(state.lines, 2, root, listOf("A-view", "A", "N-view", "N")))
    }
    @Test fun activeNeverCollapsesButCollapsedParentOwnsItsDescendants() {
        val texts = listOf("Title", "☐ Active", "☐ Hidden {.prominence: \"hidden\"}", "\t☐ Child")
        val base = CompletedLineUtils.computeCompletedDisplay(emptySet(), emptySet(), texts, false)
        val result = applyTaskAttention(base, texts, texts.map { TaskAttention.compile(it, "UTC") }, 0, { _, _ -> true })
        assertEquals(setOf(2, 3), result.effectiveHidden)
    }
}
