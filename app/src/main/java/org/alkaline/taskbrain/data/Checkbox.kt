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
 * Cross-platform mirror: web/src/data/checkbox.ts.
 */
val CHECKED_PREFIX_PATTERN = Regex("""^\t*☑ """)
val CANCELLED_PREFIX_PATTERN = Regex("""^\t*⊘ """)
val IMPLIED_PREFIX_PATTERN = Regex("""^\t*▣ """)

/**
 * Any closed glyph in one alternation — a single pass for the hot [isClosedLine]
 * predicate (completed-line hiding / sorting / fading / `hopper` all call it
 * per line, mostly against OPEN lines, so OR-ing the three single-glyph patterns
 * would scan three times for nothing). New closed glyph → one char in the class.
 */
val CLOSED_PREFIX_PATTERN = Regex("""^\t*[☑⊘▣] """)

/** The terminal glyph chars behind [CLOSED_PREFIX_PATTERN], for call sites testing a bare glyph char (not line text). */
val CLOSED_GLYPHS: Set<Char> = setOf('☑', '⊘', '▣')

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
