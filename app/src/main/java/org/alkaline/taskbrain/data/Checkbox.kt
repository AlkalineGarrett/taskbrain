package org.alkaline.taskbrain.data

/**
 * The checkbox line convention, shared across layers so the "is this line
 * completed?" question has ONE definition: the editor's completed-line logic
 * ([org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils]),
 * auto-move-on-save, and the DSL `hopper` builtin all key on this.
 *
 * A line is "checked" (completed) when its content — after any leading depth
 * tabs — starts with the checked ballot box `☑ `. "Unchecked / actionable" is
 * everything else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * Cross-platform mirror: web/src/data/checkbox.ts.
 */
val CHECKED_PREFIX_PATTERN = Regex("""^\t*☑ """)

fun isCheckedLine(text: String): Boolean = CHECKED_PREFIX_PATTERN.containsMatchIn(text)
