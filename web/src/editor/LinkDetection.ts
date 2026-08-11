/**
 * Detects bare http(s) URLs in a line's text so the editor can render them as
 * tappable links that open the browser. Mirrors the Android
 * `LinkDetection.kt` — keep the two in sync (regex, trailing-trim rules).
 *
 * Scope (per product decision): only explicit `http://` / `https://` schemes —
 * no bare `www.`/domain guessing, which false-positives on ordinary prose.
 */

export interface UrlSpan {
  /** Start offset of the URL within the given text (inclusive). */
  start: number
  /** End offset (exclusive). */
  end: number
  /** The URL substring (trailing punctuation trimmed). */
  url: string
}

// A scheme followed by any run of non-whitespace. Trailing punctuation that is
// almost never part of a URL is trimmed off afterward (see trimTrailing).
const URL_REGEX = /https?:\/\/\S+/g

// Trailing characters that are punctuation in prose, not part of the URL
// (e.g. "see https://x.com." or "(https://x.com)"). Closing brackets are handled
// with balance-awareness so URLs that legitimately contain them survive.
const TRAILING_PUNCTUATION = new Set(['.', ',', ';', ':', '!', '?', "'", '"', '>'])

function trimTrailing(raw: string): string {
  let end = raw.length
  while (end > 0) {
    const ch = raw[end - 1]!
    if (ch === ')' || ch === ']' || ch === '}') {
      const open = ch === ')' ? '(' : ch === ']' ? '[' : '{'
      const slice = raw.slice(0, end)
      const opens = countChar(slice, open)
      const closes = countChar(slice, ch)
      if (closes > opens) {
        end--
        continue
      }
      break
    }
    if (TRAILING_PUNCTUATION.has(ch)) {
      end--
      continue
    }
    break
  }
  return raw.slice(0, end)
}

function countChar(s: string, ch: string): number {
  let n = 0
  for (let i = 0; i < s.length; i++) if (s[i] === ch) n++
  return n
}

/** Returns the http(s) URL spans in [text], in order, non-overlapping. */
export function findUrls(text: string): UrlSpan[] {
  const spans: UrlSpan[] = []
  for (const match of text.matchAll(URL_REGEX)) {
    const start = match.index
    const url = trimTrailing(match[0])
    // A scheme with no host (e.g. "https://" then whitespace) isn't a link.
    if (url.length <= 'https://'.length) continue
    spans.push({ start, end: start + url.length, url })
  }
  return spans
}

/** True if [text] contains at least one http(s) URL. */
export function hasUrls(text: string): boolean {
  return findUrls(text).length > 0
}
