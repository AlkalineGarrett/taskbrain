/**
 * The gaps that get a "+" (add an empty line) button, as gap index → tab depth of the new
 * line. Gap `g` is before `lines[g]`; gap `lineCount` is the end of the note.
 *
 * Buttons go at the note's top and bottom, and on both sides of every line that hosts a view:
 * a pure-view line hides its own row, so no cursor can reach the lines around it. A gap that
 * qualifies more than once gets one button (e.g. a note whose first line is a view).
 *
 * Depth: the top and bottom are top-level (the top keeps the root on top — see
 * `EditorController.insertEmptyLine`). Before a view line, the new line is its sibling. After
 * one, it is its first child when it has children, otherwise its sibling.
 *
 * Cross-platform mirror: app/.../ui/currentnote/AddLineGaps.kt.
 */
export function addLineGaps(
  lineCount: number,
  viewHosts: ReadonlySet<number>,
  depths: readonly number[],
): Map<number, number> {
  const gaps = new Map<number, number>()
  for (const host of viewHosts) {
    const next = host + 1
    if (next < lineCount) gaps.set(next, Math.max(depths[host] ?? 0, depths[next] ?? 0))
  }
  // Before a view line wins over after the previous one: the new line is a sibling of the line it sits above.
  for (const host of viewHosts) if (host > 0) gaps.set(host, depths[host] ?? 0)
  gaps.set(0, 0)
  gaps.set(lineCount, 0)
  return gaps
}
