package org.alkaline.taskbrain.data

import org.junit.Assert.*
import org.junit.Test

class DisplaySettingsStoreTest {
    @Test fun contextDefaultKeyIsNotAFirestoreReservedField() {
        assertEquals("_defaults", DISPLAY_DEFAULT)
        assertFalse(Regex("^__.*__$").matches(DISPLAY_DEFAULT))
    }

    @Test fun nearestAncestorAndPerBandDefaults() {
        val data = mapOf("parent" to mapOf("hidden" to "expanded"), "root" to mapOf("hidden" to "collapsed", "future" to "collapsed"), DISPLAY_DEFAULT to mapOf("completed" to "collapsed"))
        assertEquals(BandState.Expanded, resolveBand(data, emptyMap(), listOf("parent", "root"), CollapsibleBand.Hidden))
        assertEquals(BandState.Collapsed, resolveBand(data, emptyMap(), listOf("parent", "root"), CollapsibleBand.Future))
        assertEquals(BandState.Collapsed, resolveBand(data, emptyMap(), listOf("parent", "root"), CollapsibleBand.Completed))
        assertEquals(BandState.Collapsed, resolveBand(emptyMap(), emptyMap(), listOf("parent"), CollapsibleBand.Hidden))
        assertEquals(BandState.Expanded, resolveBand(emptyMap(), emptyMap(), emptyList(), CollapsibleBand.Future))
        assertEquals(BandState.Expanded, resolveBand(emptyMap(), emptyMap(), emptyList(), CollapsibleBand.Completed))
        assertEquals(BandState.Expanded, resolveBand(mapOf(DISPLAY_DEFAULT to mapOf("hidden" to "expanded")), emptyMap(), listOf("parent"), CollapsibleBand.Hidden))
    }
    @Test fun syntheticDeviceFallsBackAtEachAncestor() {
        val buckets = mapOf("phone" to mapOf("root" to mapOf("hidden" to "expanded")), DEFAULT_DEVICE to mapOf("child" to mapOf("hidden" to "collapsed")))
        assertEquals(DEFAULT_DEVICE, currentDeviceId())
        assertEquals(BandState.Collapsed, resolveBand(buckets.getValue("phone"), buckets.getValue(DEFAULT_DEVICE), listOf("child", "root"), CollapsibleBand.Hidden))
    }
    @Test fun contextIsolationEmbeddedCascadeAndRetention() {
        val contexts = mapOf("N" to mapOf(DISPLAY_DEFAULT to mapOf("hidden" to "collapsed"), "embedded" to mapOf("completed" to "collapsed")))
        val note = contexts.getValue("N")
        assertEquals(BandState.Collapsed, resolveBand(note, emptyMap(), listOf("B", "A", "view", "N"), CollapsibleBand.Hidden))
        assertEquals(BandState.Expanded, resolveBand(contexts["A"].orEmpty(), emptyMap(), listOf("embedded", "A"), CollapsibleBand.Completed))
        assertEquals(BandState.Expanded, resolveBand(note, emptyMap(), listOf("unrelated"), CollapsibleBand.Completed))
        assertEquals(BandState.Collapsed, resolveBand(note, emptyMap(), listOf("embedded", "A", "view", "N"), CollapsibleBand.Completed))
        assertEquals(2, note.size)
    }
    @Test fun legacyFalseRemainsCollapsedUntilSeed() {
        assertEquals(BandState.Collapsed, resolveBand(emptyMap(), emptyMap(), emptyList(), CollapsibleBand.Completed, false))
        assertEquals(BandState.Expanded, resolveBand(mapOf(DISPLAY_DEFAULT to mapOf("completed" to "expanded")), emptyMap(), emptyList(), CollapsibleBand.Completed, false))
    }
}
