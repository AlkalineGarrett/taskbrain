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
 * reads as "done" in isolation). Both are terminal / "closed" states: they are
 * treated uniformly by completed-line hiding, auto-move-on-save, and the DSL
 * `hopper` builtin — see [isClosedLine]. "Unchecked / actionable" is everything
 * else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * Cross-platform mirror: web/src/data/checkbox.ts.
 */
val CHECKED_PREFIX_PATTERN = Regex("""^\t*☑ """)
val CANCELLED_PREFIX_PATTERN = Regex("""^\t*⊘ """)

fun isCheckedLine(text: String): Boolean = CHECKED_PREFIX_PATTERN.containsMatchIn(text)

fun isCancelledLine(text: String): Boolean = CANCELLED_PREFIX_PATTERN.containsMatchIn(text)

/**
 * A task line in a terminal state — checked OR cancelled. This is the predicate
 * that visibility/filtering keys on so cancelled behaves uniformly with completed.
 */
fun isClosedLine(text: String): Boolean = isCheckedLine(text) || isCancelledLine(text)
