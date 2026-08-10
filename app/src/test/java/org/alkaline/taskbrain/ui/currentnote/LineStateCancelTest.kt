package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.LinePrefixes
import org.junit.Assert.assertEquals
import org.junit.Test

class LineStateCancelTest {

    @Test
    fun `toggleCheckboxState reactivates a cancelled task to unchecked (D3)`() {
        val line = LineState("⊘ text")
        line.toggleCheckboxState()
        assertEquals("☐ text", line.text)
    }

    @Test
    fun `toggleCheckbox on a cancelled line yields unchecked, not a double prefix`() {
        val line = LineState("⊘ text")
        line.toggleCheckbox()
        assertEquals("☐ text", line.text)
    }

    @Test
    fun `toggleBullet on a cancelled line yields a bullet, not a double prefix`() {
        val line = LineState("⊘ text")
        line.toggleBullet()
        assertEquals("• text", line.text)
    }

    @Test
    fun `setCancelled marks unchecked and checked task lines cancelled`() {
        val unchecked = LineState("☐ a")
        unchecked.setCancelled()
        assertEquals("⊘ a", unchecked.text)

        val checked = LineState("☑ b")
        checked.setCancelled()
        assertEquals("⊘ b", checked.text)
    }

    @Test
    fun `setCancelled is a no-op on non-task lines`() {
        val plain = LineState("plain")
        plain.setCancelled()
        assertEquals("plain", plain.text)

        val bullet = LineState("• b")
        bullet.setCancelled()
        assertEquals("• b", bullet.text)
    }

    @Test
    fun `setCheckedState overrides a cancelled state (D2)`() {
        val line = LineState("⊘ text")
        line.setCheckedState(true)
        assertEquals("☑ text", line.text)
        line.setCheckedState(false)
        assertEquals("☐ text", line.text)
    }

    @Test
    fun `preserves indentation tabs when changing state`() {
        val line = LineState("\t\t${LinePrefixes.CHECKBOX_UNCHECKED}deep")
        line.setCancelled()
        assertEquals("\t\t${LinePrefixes.CHECKBOX_CANCELLED}deep", line.text)
    }
}
