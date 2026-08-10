/**
 * The checkbox line convention, shared across layers so the "is this line
 * completed?" question has ONE definition: the editor's completed-line logic
 * (`editor/CompletedLineUtils`), auto-move-on-save, and the DSL `hopper` builtin
 * all key on this.
 *
 * A line is "checked" (completed) when its content — after any leading depth
 * tabs — starts with the checked ballot box `☑ `. It is "cancelled" when it
 * starts with the circled-slash `⊘ ` (a deliberately non-`☒` glyph so it never
 * reads as "done" in isolation). Both are terminal / "closed" states: they are
 * treated uniformly by completed-line hiding, auto-move-on-save, and the DSL
 * `hopper` builtin — see `isClosedLine`. "Unchecked / actionable" is everything
 * else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * Keep the glyphs in sync with the prefixes in `editor/LinePrefixes.ts`.
 */
export const CHECKED_PREFIX_RE = /^\t*☑ /
export const CANCELLED_PREFIX_RE = /^\t*⊘ /

export function isCheckedLine(text: string): boolean {
  return CHECKED_PREFIX_RE.test(text)
}

export function isCancelledLine(text: string): boolean {
  return CANCELLED_PREFIX_RE.test(text)
}

/**
 * A task line in a terminal state — checked OR cancelled. This is the predicate
 * that visibility/filtering keys on so cancelled behaves uniformly with completed.
 */
export function isClosedLine(text: string): boolean {
  return isCheckedLine(text) || isCancelledLine(text)
}
