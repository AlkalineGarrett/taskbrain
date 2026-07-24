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
    // Empty lines (no content after stripping any leading tabs) never become
    // parents — flip-safe because post-tab text has nothing to strip.
    const content = lines[i]!.text.replace(/^\t+/, '')

    while (stack.length > 1 && stack[stack.length - 1]!.depth >= depth) {
      stack.pop()
    }
    result[i] = headId(stack[stack.length - 1]!.lineIndex)
    if (content !== '') {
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
 * A parent id that doesn't resolve to a preceding line, or a cycle, terminates
 * the walk (treated as root-level) rather than looping.
 */
export function structuralDepths(
  lines: Array<{ branchIds: string[]; parentBranchId: string | null }>,
): number[] {
  const indexByHead = new Map<string, number>()
  lines.forEach((l, i) => {
    const h = l.branchIds[0]
    if (h != null && !indexByHead.has(h)) indexByHead.set(h, i)
  })

  return lines.map((line) => {
    let depth = 0
    let parent = line.parentBranchId
    const seen = new Set<number>()
    while (parent != null) {
      const pi = indexByHead.get(parent)
      if (pi == null || seen.has(pi)) break
      seen.add(pi)
      depth++
      parent = lines[pi]!.parentBranchId
    }
    return depth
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
  const depths = lines.map((l) => l.text.match(/^\t*/)?.[0].length ?? 0)
  return deriveParentsFromDepths(lines, depths)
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

export function assertParentBranchIdsConsistent(
  lines: Array<{ text: string; branchIds: string[]; parentBranchId: string | null }>,
): void {
  const expected = deriveParentBranchIds(lines)
  for (let i = 0; i < lines.length; i++) {
    if (lines[i]!.parentBranchId !== expected[i]) {
      throw new Error(
        `[structural-parent-oracle] line ${i} (${JSON.stringify(lines[i]!.text)}): ` +
          `parentBranchId=${JSON.stringify(lines[i]!.parentBranchId)} but tab-derivation ` +
          `expects ${JSON.stringify(expected[i] ?? null)}`,
      )
    }
  }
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
