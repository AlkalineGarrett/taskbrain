# Depth Representation Incidents

## Bugs this doc exists to prevent (all shipped once)

- **Paste unindented to level 0** — `buildMergedPastedLines` read the destination's
  indent from its text tabs (#3, always 0) instead of `structuralIndentLevels` (#2).
- **Enter on a parent lost the child's depth** — used a `childDepth > srcDepth`
  compare (#2) where the child's `parentBranchId` (#1) was the real signal.
- **Cut left/added a stray line** — the copy serializer emitted a boundary line's
  depth tabs (#3) for a line that wasn't actually selected.
