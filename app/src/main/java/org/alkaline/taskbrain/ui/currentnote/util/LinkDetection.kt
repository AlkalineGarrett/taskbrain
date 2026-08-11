package org.alkaline.taskbrain.ui.currentnote.util

/**
 * A detected http(s) URL within a line's text.
 *
 * [start]/[end] are offsets into the text it was found in (end exclusive).
 */
data class UrlSpan(val start: Int, val end: Int, val url: String)

/**
 * Detects bare http(s) URLs in note text so the editor can render them as
 * tappable links that open the browser. Mirrors the web `LinkDetection.ts` —
 * keep the two in sync (regex, trailing-trim rules).
 *
 * Scope (per product decision): only explicit `http://` / `https://` schemes —
 * no bare `www.`/domain guessing, which false-positives on ordinary prose.
 */
object LinkDetection {

    // A scheme followed by any run of non-whitespace. Trailing punctuation that is
    // almost never part of a URL is trimmed off afterward (see trimTrailing).
    private val URL_REGEX = Regex("""https?://\S+""")

    // Trailing chars that are punctuation in prose, not part of the URL.
    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', '\'', '"', '>')

    /** Returns the http(s) URL spans in [text], in order, non-overlapping. */
    fun findUrls(text: String): List<UrlSpan> {
        val spans = mutableListOf<UrlSpan>()
        for (match in URL_REGEX.findAll(text)) {
            val start = match.range.first
            val url = trimTrailing(match.value)
            // A scheme with no host (e.g. "https://" then whitespace) isn't a link.
            if (url.length <= "https://".length) continue
            spans.add(UrlSpan(start, start + url.length, url))
        }
        return spans
    }

    /** True if [text] contains at least one http(s) URL. */
    fun hasUrls(text: String): Boolean = findUrls(text).isNotEmpty()

    /** The URL whose span contains [offset], or null. */
    fun urlAt(spans: List<UrlSpan>, offset: Int): String? =
        spans.firstOrNull { offset >= it.start && offset < it.end }?.url

    private fun trimTrailing(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val ch = raw[end - 1]
            if (ch == ')' || ch == ']' || ch == '}') {
                val open = when (ch) { ')' -> '('; ']' -> '['; else -> '{' }
                val slice = raw.substring(0, end)
                // Keep a balanced closing bracket (URLs legitimately contain them);
                // strip an unbalanced one (it closes surrounding prose punctuation).
                if (slice.count { it == ch } > slice.count { it == open }) {
                    end--
                    continue
                }
                break
            }
            if (ch in TRAILING_PUNCTUATION) {
                end--
                continue
            }
            break
        }
        return raw.substring(0, end)
    }
}
