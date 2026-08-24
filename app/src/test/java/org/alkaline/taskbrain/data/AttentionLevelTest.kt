package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionLevelTest {

    @Test
    fun `levels are ordered least-to-most demanding`() {
        val expected = listOf(
            AttentionLevel.HIDDEN,
            AttentionLevel.DIMMED,
            AttentionLevel.NORMAL,
            AttentionLevel.DEVICE_TOP_N,
            AttentionLevel.DEVICE_BLEED,
            AttentionLevel.DEVICE_ALARM,
        )
        // Sorting by natural order (ordinal) must reproduce the declared order.
        assertEquals(expected, AttentionLevel.entries.shuffled().sorted())
        assertTrue(AttentionLevel.HIDDEN < AttentionLevel.NORMAL)
        assertTrue(AttentionLevel.DEVICE_ALARM > AttentionLevel.DEVICE_TOP_N)
    }

    @Test
    fun `the render-vs-device boundary is NORMAL`() {
        // render tier: <= NORMAL
        for (level in listOf(AttentionLevel.HIDDEN, AttentionLevel.DIMMED, AttentionLevel.NORMAL)) {
            assertTrue(level.serialized, level.isRenderTier)
            assertFalse(level.serialized, level.isDeviceTier)
        }
        // device tier: > NORMAL
        for (level in listOf(AttentionLevel.DEVICE_TOP_N, AttentionLevel.DEVICE_BLEED, AttentionLevel.DEVICE_ALARM)) {
            assertTrue(level.serialized, level.isDeviceTier)
            assertFalse(level.serialized, level.isRenderTier)
        }
    }

    @Test
    fun `serialized form round-trips for every level`() {
        for (level in AttentionLevel.entries) {
            assertEquals(level, AttentionLevel.fromSerialized(level.serialized))
        }
    }

    @Test
    fun `serialized strings are the canonical snake-case names`() {
        assertEquals("device_top_n", AttentionLevel.DEVICE_TOP_N.serialized)
        assertEquals("device_alarm", AttentionLevel.DEVICE_ALARM.serialized)
        assertEquals("normal", AttentionLevel.NORMAL.serialized)
    }

    @Test
    fun `fromSerialized is null for an unknown string`() {
        assertNull(AttentionLevel.fromSerialized("urgent"))
        assertNull(AttentionLevel.fromSerialized(""))
        assertNull(AttentionLevel.fromSerialized("NORMAL"))
    }
}
