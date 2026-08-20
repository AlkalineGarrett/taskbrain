package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Copying a multi-line selection strips the block's COMMON indentation: the
 * shallowest selected line drops to level 0 while relative nesting is preserved,
 * so pasting into an external system lands at that context's indentation instead
 * of carrying the note's absolute depth.
 *
 * Depth here is the DISPLAY level (`structuralIndentLevels`): the note's first
 * line is the root at level 0 and its direct children render flush-left, so a
 * top-level item is already level 0 and only deeper sub-trees carry indentation
 * worth stripping.
 *
 * Cross-platform mirror: web/src/__tests__/editor/EditorController.test.ts
 * ("EditorController copy").
 */
class CopyCommonIndentTest {

    private fun copyOf(c: EditorController): String {
        val slot = slot<AnnotatedString>()
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        every { clipboard.setText(capture(slot)) } just Runs
        c.copySelection(clipboard)
        return slot.captured.text
    }

    @Test
    fun `strips common indentation of a deep sub-block to root`() {
        val c = controllerWithTabs(
            "Title" to listOf("root"),          // line 0 (root, display 0)
            "\tsection" to listOf("s"),          // display 0
            "\t\titem" to listOf("i"),           // display 1
            "\t\t\tsub" to listOf("sub"),        // display 2
        )
        c.state.selectLineRange(2..3)
        // item (display 1) + sub (display 2), common indent 1 stripped →
        // item at root, sub one level under it. Old code produced "\titem\n\t\tsub".
        assertEquals("item\n\tsub", copyOf(c))
    }

    @Test
    fun `preserves relative nesting of a sibling-rooted block`() {
        val c = controllerWithTabs(
            "Title" to listOf("root"),
            "\ta" to listOf("a"),                // display 0
            "\t\ta1" to listOf("a1"),            // display 1
            "\tb" to listOf("b"),                // display 0
            "\t\tb1" to listOf("b1"),            // display 1
        )
        c.state.selectLineRange(1..4)
        // Common indent 0 (the two siblings are already at display 0), so nesting
        // is emitted as-is.
        assertEquals("a\n\ta1\nb\n\tb1", copyOf(c))
    }

    @Test
    fun `leaves an already-flush block unchanged`() {
        val c = controllerWithTabs(
            "Title" to listOf("root"),
            "\tx" to listOf("x"),                // display 0
            "\ty" to listOf("y"),                // display 0
        )
        c.state.selectLineRange(1..2)
        assertEquals("x\ny", copyOf(c))
    }
}
