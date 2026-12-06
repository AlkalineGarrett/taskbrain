/**
 * The checkbox line convention, shared across layers so the "is this line
 * completed?" question has ONE definition: the editor's completed-line logic
 * (`editor/CompletedLineUtils`), auto-move-on-save, and the DSL `hopper` builtin
 * all key on this.
 *
 * A line is "checked" (completed) when its content — after any leading depth
 * tabs — starts with the checked ballot box `☑ `. It is "cancelled" when it
 * starts with the circled-slash `⊘ ` (a deliberately non-`☒` glyph so it never
 * reads as "done" in isolation), and "implied-complete" when it starts with the
 * squared-dot `▣ ` (resolved by implication — a parent-clear cascade; see
 * `docs/unified-schedule.md`). All three are terminal / "closed" states: they are
 * treated uniformly by completed-line hiding, auto-move-on-save, and the DSL
 * `hopper` builtin — see `isClosedLine`. "Unchecked / actionable" is everything
 * else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * The glyphs are defined here once; the editor's prefixes (`editor/LinePrefixes.ts`), the
 * DSL's task glyph (`taskGlyph`, used by `extractTaskConfig`) and the patterns below derive
 * from them.
 */
export const UNCHECKED_GLYPH = '☐'
export const CHECKED_GLYPH = '☑'
export const CANCELLED_GLYPH = '⊘'
export const IMPLIED_GLYPH = '▣'

/** The task-line glyphs, open first. */
export const TASK_GLYPHS: readonly string[] = [UNCHECKED_GLYPH, CHECKED_GLYPH, CANCELLED_GLYPH, IMPLIED_GLYPH]

/** The terminal glyph chars, for call sites testing a bare glyph char (not line text). */
export const CLOSED_GLYPHS: ReadonlySet<string> = new Set([CHECKED_GLYPH, CANCELLED_GLYPH, IMPLIED_GLYPH])

/** A line prefix: depth tabs, then one of [glyphs], then a space. */
const prefixPattern = (glyphs: Iterable<string>) => new RegExp(`^\\t*([${[...glyphs].join('')}]) `)

export const CHECKED_PREFIX_RE = prefixPattern([CHECKED_GLYPH])
export const CANCELLED_PREFIX_RE = prefixPattern([CANCELLED_GLYPH])
export const IMPLIED_PREFIX_RE = prefixPattern([IMPLIED_GLYPH])
const TASK_PREFIX_RE = prefixPattern(TASK_GLYPHS)

/**
 * Any closed glyph in one alternation — a single pass for the hot `isClosedLine`
 * predicate (completed-line hiding / sorting / fading / `hopper` all call it per
 * line, mostly against OPEN lines, so OR-ing the three single-glyph patterns would
 * scan three times for nothing). New closed glyph → one char in the class.
 */
export const CLOSED_PREFIX_RE = prefixPattern(CLOSED_GLYPHS)

/** The task glyph a line starts with (after depth tabs, followed by a space), or null. */
export function taskGlyph(text: string): string | null {
  return TASK_PREFIX_RE.exec(text)?.[1] ?? null
}

export function isCheckedLine(text: string): boolean {
  return CHECKED_PREFIX_RE.test(text)
}

export function isCancelledLine(text: string): boolean {
  return CANCELLED_PREFIX_RE.test(text)
}

/** Implied-completion (`▣`): resolved by a parent-clear cascade, not an explicit check. */
export function isImpliedLine(text: string): boolean {
  return IMPLIED_PREFIX_RE.test(text)
}

/**
 * A task line in a terminal state — checked, cancelled, OR implied-complete. This
 * is the predicate that visibility/filtering keys on so all closed states behave
 * uniformly with completed.
 */
export function isClosedLine(text: string): boolean {
  return CLOSED_PREFIX_RE.test(text)
}

/**
 * Explicitly closed — checked or cancelled, but NOT implied (`▣`). The cascade walk
 * keys on this: an explicitly-closed child owns its own subtree (the cascade skips
 * past it), whereas an implied child is transparent (the cascade recurses through it).
 * Distinct from `isClosedLine`, which treats `▣` as closed for visibility purposes.
 */
export function isExplicitlyClosedLine(text: string): boolean {
  return isCheckedLine(text) || isCancelledLine(text)
}
