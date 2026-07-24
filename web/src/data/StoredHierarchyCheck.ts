import { deriveParentBranchIds } from '@/editor/deriveParentBranchIds'

/**
 * Phase 6 verification: compare the hierarchy **stored in Firestore**
 * (`NoteBranch.parentId`) against the hierarchy the **tab layout** implies for the
 * same reconstructed note.
 *
 * Why this exists: `parentBranchId` is seeded and re-derived from tabs at six
 * sites (load, paste, undo, agent-rewrite, id-remap, directive append). At those
 * sites the dual-write oracle compares the tab derivation *against itself*, so it
 * can never fail — the pointer carries no independent information. The stored
 * tree is the only genuinely independent source available, and it is the source
 * the editor will read from after the flip. Comparing the two answers the actual
 * question: *would switching readers to the structural pointer change the tree we
 * persist?*
 *
 * Read-only. Nothing here mutates editor or store state.
 */
export interface StoredHierarchyMismatch {
  index: number
  branchId: string
  /** `NoteBranch.parentId` as stored in Firestore (null for the note root). */
  storedParentId: string | null
  /** Parent head branchId implied by the leading tabs of the reconstructed lines. */
  tabParentId: string | null
}

/**
 * @param lines reconstructed editor lines, in order (line 0 is the note root)
 * @param storedParentOf resolves a branchId to its stored `parentId`; return
 *        `undefined` for a branch that isn't loaded, which is skipped rather than
 *        reported (an absent branch is a load-timing artifact, not a hierarchy bug)
 */
export function compareStoredHierarchyToTabs(
  lines: Array<{ text: string; branchIds: string[] }>,
  storedParentOf: (branchId: string) => string | null | undefined,
): StoredHierarchyMismatch[] {
  const tabParents = deriveParentBranchIds(lines)
  const out: StoredHierarchyMismatch[] = []
  // Line 0 is the note root: its stored parentId points outside this note (or is
  // null), and the tab derivation defines it as null. Not comparable — skip.
  for (let i = 1; i < lines.length; i++) {
    const branchId = lines[i]!.branchIds[0]
    if (branchId == null) continue
    const storedParentId = storedParentOf(branchId)
    if (storedParentId === undefined) continue
    const tabParentId = tabParents[i] ?? null
    if (storedParentId !== tabParentId) {
      out.push({ index: i, branchId, storedParentId, tabParentId })
    }
  }
  return out
}
