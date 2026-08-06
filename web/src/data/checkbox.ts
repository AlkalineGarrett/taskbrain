/**
 * The checkbox line convention, shared across layers so the "is this line
 * completed?" question has ONE definition: the editor's completed-line logic
 * (`editor/CompletedLineUtils`), auto-move-on-save, and the DSL `hopper` builtin
 * all key on this.
 *
 * A line is "checked" (completed) when its content — after any leading depth
 * tabs — starts with the checked ballot box `☑ `. "Unchecked / actionable" is
 * everything else: an unchecked `☐ ` task OR a plain line with no checkbox.
 *
 * Keep the glyph in sync with the prefixes in `editor/LinePrefixes.ts`.
 */
export const CHECKED_PREFIX_RE = /^\t*☑ /

export function isCheckedLine(text: string): boolean {
  return CHECKED_PREFIX_RE.test(text)
}
