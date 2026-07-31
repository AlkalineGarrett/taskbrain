package org.alkaline.taskbrain.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Disk round-trip for the cold-start tab-bar cache. Real temp dir (Context-free
 * via [RecentTabsLocalCache.attachForTest]), so this exercises real file IO.
 */
class RecentTabsLocalCacheTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private val user = "user_1"

    @Before
    fun setUp() = RecentTabsLocalCache.attachForTest(tmp.newFolder("tabs"))

    @After
    fun tearDown() = RecentTabsLocalCache.detachForTest()

    @Test
    fun `round-trips tab id and display text in order`() {
        val tabs = listOf(
            RecentTab("note_a", "Alpha", null),
            RecentTab("note_b", "Beta", null),
        )
        RecentTabsLocalCache.save(user, tabs)

        val read = RecentTabsLocalCache.load(user)
        assertEquals(listOf("note_a", "note_b"), read.map { it.noteId })
        assertEquals(listOf("Alpha", "Beta"), read.map { it.displayText })
    }

    @Test
    fun `load returns empty when nothing saved`() {
        assertTrue(RecentTabsLocalCache.load(user).isEmpty())
    }

    @Test
    fun `caches are isolated per user`() {
        RecentTabsLocalCache.save(user, listOf(RecentTab("note_a", "Alpha", null)))
        assertTrue(RecentTabsLocalCache.load("other_user").isEmpty())
    }

    @Test
    fun `clearUser drops the cached tab list`() {
        RecentTabsLocalCache.save(user, listOf(RecentTab("note_a", "Alpha", null)))
        RecentTabsLocalCache.clearUser(user)
        assertTrue(RecentTabsLocalCache.load(user).isEmpty())
    }

    @Test
    fun `a corrupt cache file reads as empty`() {
        RecentTabsLocalCache.save(user, listOf(RecentTab("note_a", "Alpha", null)))
        tmp.root.resolve("tabs").resolve("$user.json").writeText("{ not json")
        assertTrue(RecentTabsLocalCache.load(user).isEmpty())
    }
}
