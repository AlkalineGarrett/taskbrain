package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchIdSentinelTest {
    @Test
    fun `new - produces sentinel with correct prefix and origin code`() {
        val id = BranchIdSentinel.new(BranchIdSentinel.Origin.PASTE)
        assertTrue("should start with @", id.startsWith("@"))
        assertTrue("should contain origin code", id.contains("paste_"))
        assertTrue("should have entropy after the code", id.length > "@paste_".length)
    }

    @Test
    fun `isSentinel - recognizes sentinels and rejects real ids`() {
        assertTrue(BranchIdSentinel.isSentinel("@paste_abc123"))
        assertTrue(BranchIdSentinel.isSentinel(BranchIdSentinel.new(BranchIdSentinel.Origin.SPLIT)))
        assertFalse(BranchIdSentinel.isSentinel("aE5eVp2p2uiusUXqVa8T")) // real Firestore id
        assertFalse(BranchIdSentinel.isSentinel(null))
        assertFalse(BranchIdSentinel.isSentinel(""))
    }

    @Test
    fun `originOf - extracts origin code`() {
        assertEquals("paste", BranchIdSentinel.originOf(BranchIdSentinel.new(BranchIdSentinel.Origin.PASTE)))
        assertEquals("split", BranchIdSentinel.originOf(BranchIdSentinel.new(BranchIdSentinel.Origin.SPLIT)))
        assertEquals("agent", BranchIdSentinel.originOf("@agent_xyz"))
        assertNull(BranchIdSentinel.originOf("aE5eVp2p2uiusUXqVa8T"))
        assertNull(BranchIdSentinel.originOf(null))
    }

    @Test
    fun `new - generates distinct ids on each call`() {
        val ids = (1..20).map { BranchIdSentinel.new(BranchIdSentinel.Origin.PASTE) }
        assertEquals("all ids should be distinct", ids.size, ids.toSet().size)
    }

    @Test
    fun `all origins round-trip through originOf`() {
        for (origin in BranchIdSentinel.Origin.values()) {
            val id = BranchIdSentinel.new(origin)
            assertEquals(origin.code, BranchIdSentinel.originOf(id))
        }
    }
}
