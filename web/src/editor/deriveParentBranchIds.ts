/**
 * Phase 6 scaffold: derive each line's structural `parentBranchId` from the
 * leading tabs in its text, mirroring `NoteRepository.planSave`'s parent-stack
 * derivation EXACTLY so the two agree during the cutover.
 *
 * Rules (identical to planSave):
 * - Line 0 is the note root → `parentBranchId = null`.
 * - A line's parent is the nearest preceding *content-bearing* line at a
 *   strictly smaller tab depth. Empty lines (no content after stripping tabs)
 *   never become parents — indented children below them attach to the last
 *   content-bearing ancestor.
 * - The returned value is the parent line's head branchId (real id or sentinel),
 *   or null for the root.
 *
 * Once the editor maintains `parentBranchId` structurally (Phase 6 complete),
 * this tab-based derivation is only used at init to seed it from loaded data.
 */
/**
 * Shared parent-derivation core: given each line's depth (however computed) and
 * its content/head-id, assign each line the head branchId of its positional
 * parent (nearest preceding content-bearing line at a strictly smaller depth),
 * or null for the root. This is the single positional algorithm both the
 * tab-based derivation and the per-op structural logic delegate to, so they
 * cannot drift.
 */
/**
 * Number of leading tabs in `text` — the single definition of tab depth used by
 * the Phase 6 scaffolding. Scans char codes rather than allocating a regex match
 * or a stripped copy: this runs per line, per derivation, on the per-keystroke
 * `notifyChange` path. `tabDepth(t) < t.length` is also the content-bearing test
 * (a line that is nothing but tabs has no content).
 */
export function tabDepth(text: string): number {
  let d = 0
  while (d < text.length && text.charCodeAt(d) === 9) d++
  return d
}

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
 * This is the flip-safe depth source — it reads structural pointers, never
 * tabs — so per-op logic built on it keeps working after tabs are retired, and
 * the oracle stays a genuine cross-check (pointer-derived vs tab-derived).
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
 * Phase 6 flip plumbing: each line's structural parent expressed as an INDEX into
 * the same line array (not a head-id string), using `planSave`'s `parentOfLine`
 * convention — index 0 is the note root, so a top-level line (whose
 * `parentBranchId` is the root line's head) resolves to 0, and the root line
 * itself (parentBranchId null) also maps to 0.
 *
 * Positional-by-construction so it survives `resolveBranchIds` (which preserves
 * array order/length but reassigns collision-loser ids) — a head-id pointer would
 * dangle across that remap, an index does not. This is the value `planSave` reads
 * from `NoteLine.parentIndex` for the save-boundary cross-check (F1) and, at the
 * flip (F2), for the parent write itself.
 *
 * An unresolvable or forward (`>= i`, i.e. cyclic) parent maps to 0; the
 * save-boundary shadow then diverges from the tab derivation and logs the anomaly.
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

/**
 * Tab-based positional parent derivation — mirrors `planSave`'s stack exactly.
 * Kept as the seed (at load) and the oracle reference (during dual-write); it,
 * and the whole tab representation, are deleted at the reader flip.
 */
export function deriveParentBranchIds(
  lines: Array<{ text: string; branchIds: string[] }>,
): (string | null)[] {
  return deriveParentsFromDepths(lines, lines.map((l) => tabDepth(l.text)))
}

/**
 * Phase 6 dual-write oracle (TEMPORARY — removed at the reader flip).
 *
 * During the cutover, every mutation is supposed to maintain each line's
 * structural `parentBranchId` natively (indent → previous sibling, etc.) while
 * tabs remain the live representation. This oracle asserts that the natively
 * maintained field agrees, line-for-line, with what the tab derivation (the
 * source `planSave` reads today) produces. A mismatch means some mutation site
 * failed to keep the structural pointer in sync — exactly the silent
 * corruption the roadmap warns about, surfaced loudly instead.
 *
 * Enabled only in tests / debug via [setStructuralParentOracle]; the production
 * `notifyChange` path skips it. Once readers move onto `parentBranchId` and the
 * tab representation is retired, this — and [deriveParentBranchIds] — are deleted.
 */
let structuralParentOracleEnabled = false

export function setStructuralParentOracle(enabled: boolean): void {
  structuralParentOracleEnabled = enabled
}

export function isStructuralParentOracleEnabled(): boolean {
  return structuralParentOracleEnabled
}

/**
 * Tab-INDEPENDENT structural check: every non-null `parentBranchId` must resolve
 * to a STRICTLY PRECEDING line. Dangling ids, self-references and forward
 * references (the only way a cycle can form) are all anomalies.
 *
 * This is the only check with teeth at the `reassignParentsFromTabs` sites. There
 * the pointer is assigned *from* `deriveParentBranchIds`, so the oracle's
 * pointer-vs-tab comparison comes out equal by construction and can never fail —
 * it is comparing the tab derivation against itself. This check doesn't look at
 * tabs at all, so it still catches a structurally broken pointer set.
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

export function assertParentBranchIdsConsistent(
  lines: Array<{ text: string; branchIds: string[]; parentBranchId: string | null }>,
): void {
  // Structural anomalies first: they're representation-independent, so they stay
  // meaningful even where the tab comparison below is tautological.
  const a = findStructuralPointerAnomalies(lines)[0]
  if (a) {
    throw new Error(
      `[structural-parent-oracle] line ${a.index} (${JSON.stringify(a.text)}): ` +
        `parentBranchId=${JSON.stringify(a.actual)} does not resolve to ${a.expected}`,
    )
  }
  const v = findParentBranchIdViolations(lines)[0]
  if (!v) return
  throw new Error(
    `[structural-parent-oracle] line ${v.index} (${JSON.stringify(v.text)}): ` +
      `parentBranchId=${JSON.stringify(v.actual)} but tab-derivation ` +
      `expects ${JSON.stringify(v.expected)}`,
  )
}

/**
 * Phase 6 real-data diagnostic (log-only sibling of the throwing oracle).
 *
 * The throwing oracle is for tests — fail fast. On the developer's real data we
 * want the same drift detection *without* crashing an in-progress edit: tabs are
 * still the authoritative representation (dual-write), so a `parentBranchId`
 * drift does not mis-save or mis-render anything — it only means some mutation
 * failed to keep the structural pointer in sync, which is exactly the signal we
 * want before the reader flip. Enabled in dev/debug builds (see `main.tsx`).
 */
let structuralParentOracleLogging = false

export function setStructuralParentOracleLogging(enabled: boolean): void {
  structuralParentOracleLogging = enabled
}

export function isStructuralParentOracleLoggingEnabled(): boolean {
  return structuralParentOracleLogging
}

export interface ParentBranchIdViolation {
  index: number
  text: string
  expected: string | null // what the tab layout implies the parent head should be
  actual: string | null // the (drifted) parentBranchId
}

/**
 * Pure drift finder for the real-data diagnostic: returns every line whose
 * `parentBranchId` disagrees with the tab layout (empty when consistent). The
 * caller (dev/debug `notifyChange`) hands the result to `StructuralMismatchStore`,
 * which dedupes, persists, and drives the command-bar counter. Never throws —
 * tabs are still authoritative, so a drift is a signal, not data loss.
 */
export function findParentBranchIdViolations(
  lines: Array<{ text: string; branchIds: string[]; parentBranchId: string | null }>,
): ParentBranchIdViolation[] {
  // Representation-independent anomalies count as drift too — and are the only
  // thing detectable at the tab-derived assignment sites.
  const anomalies = findStructuralPointerAnomalies(lines)
  if (anomalies.length > 0) return anomalies
  const expected = deriveParentBranchIds(lines)
  const out: ParentBranchIdViolation[] = []
  for (let i = 0; i < lines.length; i++) {
    if (lines[i]!.parentBranchId !== expected[i]) {
      out.push({
        index: i,
        text: lines[i]!.text,
        expected: expected[i] ?? null,
        actual: lines[i]!.parentBranchId,
      })
    }
  }
  return out
}
