package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AttentionScheduleTest {

    private val anchor = 1000L
    // top_n triggers 200ms before due (at 800), alarm at due (1000).
    private val stages = listOf(
        Stage(AttentionLevel.DEVICE_TOP_N, offsetMs = -200),
        Stage(AttentionLevel.DEVICE_ALARM, offsetMs = 0),
    )

    @Test
    fun `escalate is NORMAL before any stage fires`() {
        assertEquals(AttentionLevel.NORMAL, escalatedLevel(nowMs = 700, anchorMs = anchor, stages = stages))
    }

    @Test
    fun `escalate rises as trigger times pass`() {
        assertEquals(AttentionLevel.DEVICE_TOP_N, escalatedLevel(850, anchor, stages))
        assertEquals(AttentionLevel.DEVICE_ALARM, escalatedLevel(1000, anchor, stages))
        assertEquals(AttentionLevel.DEVICE_ALARM, escalatedLevel(5000, anchor, stages))
    }

    @Test
    fun `escalate takes the highest reached stage regardless of order`() {
        val reversed = stages.reversed()
        assertEquals(AttentionLevel.DEVICE_ALARM, escalatedLevel(1000, anchor, reversed))
    }

    @Test
    fun `a task with no stages is NORMAL (due, no reminder)`() {
        assertEquals(AttentionLevel.NORMAL, escalatedLevel(9999, anchor, emptyList()))
    }

    @Test
    fun `a below-normal stage never lowers the level (rising-only)`() {
        val dimmed = listOf(Stage(AttentionLevel.DIMMED, offsetMs = -500))
        assertEquals(AttentionLevel.NORMAL, escalatedLevel(1000, anchor, dimmed))
    }

    @Test
    fun `levelAt gate forces HIDDEN before start_after`() {
        // At 850 escalate alone would be DEVICE_TOP_N, but the gate wins.
        assertEquals(AttentionLevel.HIDDEN, levelAt(850, anchor, stages, startAfterMs = 900, resolved = false))
        // Past the gate, escalate resumes.
        assertEquals(AttentionLevel.DEVICE_TOP_N, levelAt(950, anchor, stages, startAfterMs = 900, resolved = false))
    }

    @Test
    fun `levelAt with no gate is pure escalate`() {
        assertEquals(AttentionLevel.DEVICE_ALARM, levelAt(1000, anchor, stages, startAfterMs = null, resolved = false))
    }

    @Test
    fun `a resolved occurrence is capped below the device band`() {
        // Escalate would be DEVICE_ALARM, but a closed glyph stops escalation.
        assertEquals(AttentionLevel.NORMAL, levelAt(1000, anchor, stages, startAfterMs = null, resolved = true))
    }

    @Test
    fun `resolution clamp does not raise a render-tier level`() {
        assertEquals(AttentionLevel.NORMAL, levelAt(700, anchor, stages, startAfterMs = null, resolved = true))
    }
}
