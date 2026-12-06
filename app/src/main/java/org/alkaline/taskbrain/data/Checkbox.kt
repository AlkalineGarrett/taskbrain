package org.alkaline.taskbrain.data

/**
 * The checkbox line convention, shared across layers so the "is this line
 * completed?" question has ONE definition: the editor's completed-line logic
 * ([org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils]),
 * auto-move-on-save, and the DSL `hopper` builtin all key on this.
 *
 * A line is "checked" (completed) when its content — after any leading depth
 * tabs — starts with the checked ballot box `☑ `. It is "cancelled" when it
 * starts with the circled-slash `⊘ ` (a deliberately non-`☒` glyph so it never
 * reads as "done" in isolation), and "implied-complete" when it starts with the
 * squared-dot `▣ ` (resolved by implication — a parent-clear cascade; see
 * `docs/unified-schedule.md`). All three are terminal / "closed" states: they are
 * treated uniformly by completed-line hiding, auto-move-on-save, and the DSL
 * `hopper` builtin — see [isClosedLine]. "Unchecked / actionable" is everything
 * else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * The glyphs are defined here once; the editor's prefixes ([LinePrefixes]), the DSL's task
 * glyph ([taskGlyph], used by `extractTaskConfig`) and the patterns below derive from them.
 *
 * Cross-platform mirror: web/src/data/checkbox.ts.
 */
const val UNCHECKED_GLYPH = '☐'
const val CHECKED_GLYPH = '☑'
const val CANCELLED_GLYPH = '⊘'
const val IMPLIED_GLYPH = '▣'

/** The task-line glyphs, open first. */
val TASK_GLYPHS: List<Char> = listOf(UNCHECKED_GLYPH, CHECKED_GLYPH, CANCELLED_GLYPH, IMPLIED_GLYPH)

/** The terminal glyph chars, for call sites testing a bare glyph char (not line text). */
val CLOSED_GLYPHS: Set<Char> = setOf(CHECKED_GLYPH, CANCELLED_GLYPH, IMPLIED_GLYPH)

/** A line prefix: depth tabs, then one of [glyphs], then a space. */
private fun prefixPattern(glyphs: Collection<Char>) = Regex("""^\t*([${glyphs.joinToString("")}]) """)

val CHECKED_PREFIX_PATTERN = prefixPattern(listOf(CHECKED_GLYPH))
val CANCELLED_PREFIX_PATTERN = prefixPattern(listOf(CANCELLED_GLYPH))
val IMPLIED_PREFIX_PATTERN = prefixPattern(listOf(IMPLIED_GLYPH))
private val TASK_PREFIX_PATTERN = prefixPattern(TASK_GLYPHS)

/**
 * Any closed glyph in one alternation — a single pass for the hot [isClosedLine]
 * predicate (completed-line hiding / sorting / fading / `hopper` all call it
 * per line, mostly against OPEN lines, so OR-ing the three single-glyph patterns
 * would scan three times for nothing). New closed glyph → one char in the class.
 */
val CLOSED_PREFIX_PATTERN = prefixPattern(CLOSED_GLYPHS)

/** The task glyph a line starts with (after depth tabs, followed by a space), or null. */
fun taskGlyph(text: String): Char? = TASK_PREFIX_PATTERN.find(text)?.groupValues?.get(1)?.single()

fun isCheckedLine(text: String): Boolean = CHECKED_PREFIX_PATTERN.containsMatchIn(text)

fun isCancelledLine(text: String): Boolean = CANCELLED_PREFIX_PATTERN.containsMatchIn(text)

/** Implied-completion (`▣`): resolved by a parent-clear cascade, not an explicit check. */
fun isImpliedLine(text: String): Boolean = IMPLIED_PREFIX_PATTERN.containsMatchIn(text)

/**
 * A task line in a terminal state — checked, cancelled, OR implied-complete. This
 * is the predicate that visibility/filtering keys on so all closed states behave
 * uniformly with completed.
 */
fun isClosedLine(text: String): Boolean = CLOSED_PREFIX_PATTERN.containsMatchIn(text)

/**
 * Explicitly closed — checked or cancelled, but NOT implied (`▣`). The cascade walk
 * keys on this: an explicitly-closed child owns its own subtree (the cascade skips
 * past it), whereas an implied child is transparent (the cascade recurses through it).
 * Distinct from [isClosedLine], which treats `▣` as closed for visibility purposes.
 */
fun isExplicitlyClosedLine(text: String): Boolean =
    isCheckedLine(text) || isCancelledLine(text)
