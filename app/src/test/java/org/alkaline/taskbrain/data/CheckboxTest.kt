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
    fun `isClosedLine matches both terminal states but not open ones`() {
        assertTrue(isClosedLine("☑ done"))
        assertTrue(isClosedLine("⊘ cancelled"))
        assertFalse(isClosedLine("☐ todo"))
        assertFalse(isClosedLine("plain"))
    }

    @Test
    fun `predicates tolerate leading depth tabs`() {
        assertTrue(isCancelledLine("\t\t⊘ deep"))
        assertTrue(isClosedLine("\t☑ x"))
    }
}
