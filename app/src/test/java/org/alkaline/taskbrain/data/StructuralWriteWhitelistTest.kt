package org.alkaline.taskbrain.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 flip (F1): pins the hardcoded canary set + enablement gating.
 * Mirror of web src/__tests__/data/structuralWriteWhitelist.test.ts.
 */
class StructuralWriteWhitelistTest {

    private val hardcoded = "z37Ie8C9jVAnikk2KY99"

    @After
    fun tearDown() {
        StructuralWriteWhitelist.clear()
        StructuralWriteWhitelist.setEnabled(false)
    }

    @Test
    fun `gates everything on enabled`() {
        StructuralWriteWhitelist.setEnabled(false)
        assertFalse(StructuralWriteWhitelist.has(hardcoded))
    }

    @Test
    fun `treats a hardcoded id as a canary when enabled`() {
        StructuralWriteWhitelist.setEnabled(true)
        assertTrue(StructuralWriteWhitelist.has(hardcoded))
    }

    @Test
    fun `hardcoded canaries survive clear and appear in list`() {
        StructuralWriteWhitelist.setEnabled(true)
        StructuralWriteWhitelist.clear()
        assertTrue(StructuralWriteWhitelist.has(hardcoded))
        assertTrue(StructuralWriteWhitelist.list().contains(hardcoded))
        assertEquals(5, StructuralWriteWhitelist.list().size)
    }

    @Test
    fun `UI-added ids union with the hardcoded set and are removable`() {
        StructuralWriteWhitelist.setEnabled(true)
        StructuralWriteWhitelist.add("extra-note")
        assertTrue(StructuralWriteWhitelist.has("extra-note"))
        assertTrue(StructuralWriteWhitelist.list().contains("extra-note"))
        StructuralWriteWhitelist.remove("extra-note")
        assertFalse(StructuralWriteWhitelist.has("extra-note"))
        assertTrue(StructuralWriteWhitelist.has(hardcoded))
    }
}
