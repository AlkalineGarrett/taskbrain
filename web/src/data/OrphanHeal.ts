/**
 * Concurrent-edit auto-heal ownership check.
 *
 * When two clients add a line under the same parent at the same time, one client's
 * whole-array write to the parent's `children` overwrites the other's (last-write-
 * wins on the field). The overwritten client's new line falls out of `children`
 * but keeps its `parentId` — reconstruction still shows it (a "stray"), and flags
 * the note `needsFix`.
 *
 * The client whose line was dropped is, by construction, the ORIGINATOR of that
 * stray, and its editor still holds the line in the position it intended. This
 * check returns true for exactly that client: some editor line's branch has a
 * `parentId` pointing into the tree, but the parent's `children` doesn't list it.
 * Such a client should re-save (its normal 3-way merge re-links the line in its
 * editor position). Peers that never had the line don't match, so they leave it
 * alone — which is what makes the heal converge instead of ping-pong.
 *
 * Cross-platform mirror: app/.../data/OrphanHeal.kt.
 */
export function editorOwnsOrphan(
  lineBranchIds: readonly string[],
  getBranch: (id: string) => { parentId: string | null; children: string[] } | undefined,
): boolean {
  for (const id of lineBranchIds) {
    if (!id) continue
    const branch = getBranch(id)
    if (!branch || branch.parentId == null) continue // root line / branch not yet persisted
    const parent = getBranch(branch.parentId)
    if (parent && !parent.children.includes(id)) return true
  }
  return false
}
