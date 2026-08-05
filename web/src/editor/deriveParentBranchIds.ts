/**
 * Structural parent/depth helpers. Post-flip, each line's structural
 * `parentBranchId` is authoritative; this module derives the per-line depth,
 * indent level, and parent index the editor and save boundary read from those
 * pointers, plus the shared positional core (`deriveParentsFromDepths`) that
 * assigns each line its positional parent from a depth array.
 *
 * Survivors and their consumers:
 * - `tabDepth` — leading-tab count / content-bearing test (paste import,
 *   external tab-bearing text, `deriveParentsFromDepths`).
 * - `deriveParentsFromDepths` — positional parent assignment from a depth array.
 * - `structuralDepths` / `structuralIndentLevels` — depth + tab-convention
 *   indent level from the `parentBranchId` chain (render, `IndentationUtils`,
 *   `EditorState`).
 * - `structuralParentIndices` — each line's structural parent as an index into
 *   the line array (the value `planSave` reads from `NoteLine.parentIndex`).
 * - `findStructuralPointerAnomalies` (+ `ParentBranchIdViolation`) — tab-
 *   independent check that every non-null `parentBranchId` resolves to a
 *   strictly preceding line.
 */
/**
 * Number of leading tabs in `text`. Scans char codes rather than allocating a
 * regex match or a stripped copy: this runs per line, per derivation, on the
 * per-keystroke `notifyChange` path. `tabDepth(t) < t.length` is also the
 * content-bearing test (a line that is nothing but tabs has no content).
 */
export function tabDepth(text: string): number {
  let d = 0
  while (d < text.length && text.charCodeAt(d) === 9) d++
  return d
}

/**
 * Shared parent-derivation core: given each line's depth (however computed) and
 * its content/head-id, assign each line the head branchId of its positional
 * parent (nearest preceding content-bearing line at a strictly smaller depth),
 * or null for the root.
 */
export function deriveParentsFromDepths(
  lines: Array<{ text: string; branchIds: string[] }>,
  depths: number[],
): (string | null)[] {
  const result: (string | null)[] = new Array(lines.length).fill(null)
  if (lines.length === 0) return result

  const headId = (i: number): string | null => lines[i]!.branchIds[0] ?? null
  const stack: { depth: number; lineIndex: number }[] = [
    { depth: depths[0] ?? 0, lineIndex: 0 },
  ]

  for (let i = 1; i < lines.length; i++) {
    const depth = depths[i] ?? 0
    // Empty lines (nothing after the leading tabs) never become parents —
    // flip-safe because post-tab text has nothing to strip.
    const text = lines[i]!.text
    const hasContent = tabDepth(text) < text.length

    while (stack.length > 1 && stack[stack.length - 1]!.depth >= depth) {
      stack.pop()
    }
    result[i] = headId(stack[stack.length - 1]!.lineIndex)
    if (hasContent) {
      stack.push({ depth, lineIndex: i })
    }
  }

  return result
}

/**
 * Depth of each line derived from its `parentBranchId` chain (root-level = 0).
 * Reads structural pointers, never tabs.
 *
 * Single forward pass: a parent is always an *earlier* line (the derivation only
 * ever picks a stack frame with `lineIndex < i`), so its depth is already known
 * and can be memoized. A parent id that doesn't resolve, or resolves to a line
 * at or after this one (the only way a cycle can arise), is treated as
 * root-level rather than walked.
 */
export function structuralDepths(
  lines: Array<{ branchIds: string[]; parentBranchId: string | null }>,
): number[] {
  const indexByHead = new Map<string, number>()
  lines.forEach((l, i) => {
    const h = l.branchIds[0]
    if (h != null && !indexByHead.has(h)) indexByHead.set(h, i)
  })

  const depths: number[] = new Array(lines.length).fill(0)
  for (let i = 0; i < lines.length; i++) {
    const parent = lines[i]!.parentBranchId
    if (parent == null) continue
    const pi = indexByHead.get(parent)
    if (pi == null || pi >= i) continue
    depths[i] = depths[pi]! + 1
  }
  return depths
}

/**
 * Tab-convention indent level per line (root and top-level both 0), derived from
 * the structural `parentBranchId` chain. `structuralDepths` counts the root as an
 * ancestor (root 0, top-level 1); the outline's visual indent treats top-level as
 * 0, hence the -1 for non-root lines. Single source of the convention shared by
 * render, `IndentationUtils.getIndentLevel`, and `EditorState.tabDepthsFromStructure`.
 */
export function structuralIndentLevels(
  lines: Array<{ branchIds: string[]; parentBranchId: string | null }>,
): number[] {
  return structuralDepths(lines).map((d, i) => (i === 0 ? 0 : Math.max(0, d - 1)))
}

/**
 * Each line's structural parent expressed as an INDEX into the same line array
 * (not a head-id string), using `planSave`'s `parentOfLine` convention — index 0
 * is the note root, so a top-level line (whose `parentBranchId` is the root
 * line's head) resolves to 0, and the root line itself (parentBranchId null)
 * also maps to 0.
 *
 * Positional-by-construction so it survives `resolveBranchIds` (which preserves
 * array order/length but reassigns collision-loser ids) — a head-id pointer would
 * dangle across that remap, an index does not. This is the value `planSave` reads
 * from `NoteLine.parentIndex` for the parent write.
 *
 * An unresolvable or forward (`>= i`, i.e. cyclic) parent maps to 0.
 */
export function structuralParentIndices(
  lines: Array<{ branchIds: string[]; parentBranchId: string | null }>,
): number[] {
  const indexByHead = new Map<string, number>()
  lines.forEach((l, i) => {
    const h = l.branchIds[0]
    if (h != null && !indexByHead.has(h)) indexByHead.set(h, i)
  })
  return lines.map((l, i) => {
    const p = l.parentBranchId
    if (p == null) return 0
    const pi = indexByHead.get(p)
    return pi != null && pi < i ? pi : 0
  })
}

export interface ParentBranchIdViolation {
  index: number
  text: string
  expected: string | null // what a resolvable/preceding parent should look like
  actual: string | null // the (drifted) parentBranchId
}

/**
 * Tab-INDEPENDENT structural check: every non-null `parentBranchId` must resolve
 * to a STRICTLY PRECEDING line. Dangling ids, self-references and forward
 * references (the only way a cycle can form) are all anomalies.
 */
export function findStructuralPointerAnomalies(
  lines: Array<{ text: string; branchIds: string[]; parentBranchId: string | null }>,
): ParentBranchIdViolation[] {
  const indexByHead = new Map<string, number>()
  lines.forEach((l, i) => {
    const h = l.branchIds[0]
    if (h != null && !indexByHead.has(h)) indexByHead.set(h, i)
  })
  const out: ParentBranchIdViolation[] = []
  for (let i = 0; i < lines.length; i++) {
    const parent = lines[i]!.parentBranchId
    if (parent == null) continue
    const pi = indexByHead.get(parent)
    if (pi === undefined || pi >= i) {
      out.push({
        index: i,
        text: lines[i]!.text,
        expected: pi === undefined ? '<a resolvable preceding line>' : '<a STRICTLY preceding line>',
        actual: parent,
      })
    }
  }
  return out
}
