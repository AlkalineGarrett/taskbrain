# Line-id stability catalog

## Current identity contract

- `NoteLine.branchId` is one non-null real document ID, allocated locally at line creation (including empty lines).
- `LineState.branchIds` is a non-null string list: head = primary identity, tail = merge history. `savedBranchIds` distinguishes loaded/saved IDs from newly allocated ones.
- Main and inline sessions both use the structural `resolveBranchIds` save boundary. Content matching remains for text-only, non-session callers; it is not the inline-session save algorithm.
- Split keeps the original identity on the longer half and allocates a real ID for the other half. Merge prefers a saved identity over an unsaved identity.
- Move/reorder preserves identities; cut/paste can reclaim a parked branch; copy allocates new identities. Undo restores captured identities.
- Save writes IDs already assigned by the editor. There is no sentinel-to-real remap or `createdBranchIds` result. `postSaveChildren` refreshes the structural merge baseline.
- `planSave` assertions enforce collision, save-versus-delete, and spurious-deletion constraints. A collision means two output lines claim one document; a save-versus-delete conflict writes and removes the same ID; spurious deletion removes an identity still claimed by the output.
