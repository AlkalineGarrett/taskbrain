package org.alkaline.taskbrain.ui.currentnote.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors web `LinkDetection.test.ts` — the two detectors must agree so links
 * render/tap identically across platforms.
 */
class LinkDetectionTest {

    @Test
    fun `finds a bare https URL`() {
        assertEquals(
            listOf(UrlSpan(4, 23, "https://example.com")),
            LinkDetection.findUrls("see https://example.com here"),
        )
    }

    @Test
    fun `finds an http URL`() {
        assertEquals(
            listOf(UrlSpan(0, 18, "http://example.com")),
            LinkDetection.findUrls("http://example.com"),
        )
    }

    @Test
    fun `trims a trailing sentence period`() {
        assertEquals("https://example.com", LinkDetection.findUrls("go to https://example.com.").single().url)
    }

    @Test
    fun `trims trailing punctuation but keeps path and query`() {
        assertEquals(
            "https://example.com/path?q=1",
            LinkDetection.findUrls("https://example.com/path?q=1, then").single().url,
        )
    }

    @Test
    fun `strips an unbalanced closing paren but keeps balanced ones`() {
        assertEquals(
            "https://en.wikipedia.org/wiki/Foo_(bar)",
            LinkDetection.findUrls("(https://en.wikipedia.org/wiki/Foo_(bar))").single().url,
        )
    }

    @Test
    fun `finds multiple URLs with correct offsets`() {
        val text = "a http://one.com b https://two.com c"
        val spans = LinkDetection.findUrls(text)
        assertEquals(listOf("http://one.com", "https://two.com"), spans.map { it.url })
        assertEquals("http://one.com", text.substring(spans[0].start, spans[0].end))
        assertEquals("https://two.com", text.substring(spans[1].start, spans[1].end))
    }

    @Test
    fun `ignores a scheme with no host`() {
        assertTrue(LinkDetection.findUrls("https:// nothing").isEmpty())
    }

    @Test
    fun `ignores non-http schemes and bare domains`() {
        assertTrue(LinkDetection.findUrls("ftp://x.com email foo@bar.com visit example.com").isEmpty())
    }

    @Test
    fun `returns empty for plain text`() {
        assertTrue(LinkDetection.findUrls("hello world, no links").isEmpty())
    }

    @Test
    fun `hasUrls reflects presence`() {
        assertTrue(LinkDetection.hasUrls("check https://x.com"))
        assertFalse(LinkDetection.hasUrls("no links here"))
        assertFalse(LinkDetection.hasUrls("example.com is not linkified"))
    }

    @Test
    fun `urlAt returns the url containing an offset`() {
        val spans = LinkDetection.findUrls("a https://x.com b")
        // "https://x.com" spans offsets 2..15
        assertEquals("https://x.com", LinkDetection.urlAt(spans, 5))
        assertNull(LinkDetection.urlAt(spans, 0)) // in "a "
        assertNull(LinkDetection.urlAt(spans, 15)) // the trailing space (end-exclusive)
    }
}
