package org.alkaline.taskbrain.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckboxTest {

    @Test
    fun `isCheckedLine only matches checked`() {
        assertTrue(isCheckedLine("☑ done"))
        assertFalse(isCheckedLine("☐ todo"))
        assertFalse(isCheckedLine("⊘ cancelled"))
        assertFalse(isCheckedLine("plain"))
    }

    @Test
    fun `isCancelledLine only matches cancelled`() {
        assertTrue(isCancelledLine("⊘ cancelled"))
        assertFalse(isCancelledLine("☑ done"))
        assertFalse(isCancelledLine("☐ todo"))
        assertFalse(isCancelledLine("plain"))
    }

    @Test
    fun `isImpliedLine only matches implied-complete, distinct from cancelled and checked`() {
        assertTrue(isImpliedLine("▣ implied"))
        assertFalse(isImpliedLine("⊘ cancelled"))
        assertFalse(isImpliedLine("☑ done"))
        assertFalse(isImpliedLine("☐ todo"))
        // implied is NOT cancelled — the cancelled-specific strikethrough must not apply to it
        assertFalse(isCancelledLine("▣ implied"))
    }

    @Test
    fun `isClosedLine matches all three terminal states but not open ones`() {
        assertTrue(isClosedLine("☑ done"))
        assertTrue(isClosedLine("⊘ cancelled"))
        assertTrue(isClosedLine("▣ implied"))
        assertFalse(isClosedLine("☐ todo"))
        assertFalse(isClosedLine("plain"))
    }

    @Test
    fun `predicates tolerate leading depth tabs`() {
        assertTrue(isCancelledLine("\t\t⊘ deep"))
        assertTrue(isImpliedLine("\t\t▣ deep"))
        assertTrue(isClosedLine("\t☑ x"))
    }
}
