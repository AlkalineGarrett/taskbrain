# Outline depth has three representations — don't cross them implicitly

Post-flip, a line's place in the outline hierarchy exists in **three** forms. Most
tab/indent bugs are one form being used where another was required. Know which
you're holding.

| # | Representation | Where it's the source of truth | Shape |
| --- | --- | --- | --- |
| 1 | **`LineState.parentBranchId`** | **The truth.** A structural pointer to the parent line's head id. | pointer (`string?`) |
| 2 | **Tab-convention integer depth** — `structuralIndentLevels(lines)` / `EditorState.tabDepthsFromStructure()` | A *lossy projection* of #1, derived on demand. | `Int` per line |
| 3 | **Leading `\t` in a string** | Only inside clipboard/wire payloads and render strings. | tabs in text |

## The rules

- **Editor `LineState.text` is tab-free.** Depth is #1, never leading tabs. So
  reading tabs off an editor line (`tabDepth(line.text)`, `line.text.takeWhile { it == '\t' }`,
  `/^\t*/`) always yields 0 — it's a bug, not a measurement. Tabs in strings (#3)
  are legitimate **only** at the boundary: `ClipboardParser`, `PasteHandler` payload
  building, the copy serializer (`getSelectedTextWithPrefix`), and render width
  strings. Everywhere else, ask for depth via #2 (`structuralIndentLevels`).

- **"Is X a child of / at the same level as Y?" is a POINTER question (#1), not a
  depth comparison (#2).** Representation #2 counts the note **root and every
  top-level line both as 0**, so `childDepth > parentDepth` cannot distinguish a
  top-level line from the root, and cannot tell you "does this line have a child."
  Use `parentBranchId` (or `findStructuralPointerAnomalies`), not a depth compare.
  (This was the split-inherit-child bug.)

- **A valid tree at the wrong depth is still a bug.** `findStructuralPointerAnomalies`
  only catches dangling/forward/cyclic pointers — it passes a structurally-consistent
  tree that sits one level too shallow. Depth correctness is a *behavioral* property;
  pin it with depth-preservation tests (`TabDepthRobustnessTest` /
  `tabDepthRobustness.test.ts`), not just the consistency sweep.

## Bugs this doc exists to prevent (all shipped once)

- **Paste unindented to level 0** — `buildMergedPastedLines` read the destination's
  indent from its text tabs (#3, always 0) instead of `structuralIndentLevels` (#2).
- **Enter on a parent lost the child's depth** — used a `childDepth > srcDepth`
  compare (#2) where the child's `parentBranchId` (#1) was the real signal.
- **Cut left/added a stray line** — the copy serializer emitted a boundary line's
  depth tabs (#3) for a line that wasn't actually selected.

## Copy/cut strip the selection's common indentation

The serializer (`getSelectedTextWithPrefix`, both platforms) emits #3 tabs from
each selected line's #2 depth. When its `normalizeIndentToRoot` flag is set it
subtracts the **shallowest selected line's depth** from every line, so the block
starts at level 0 with relative nesting preserved — an external paste then lands
at the target context's indentation instead of the note's absolute depth. Because
#2 already collapses the note root + top-level lines to 0, only a selection
reaching *below* top level has a non-zero common indent to strip. `minDepth` spans
every selected content line (a partially-selected first line counts toward it even
though it emits no tabs); the trailing boundary line (`endLocal == 0`) is excluded.

**Which callers normalize:** copy and cut (they populate the OS clipboard for an
external consumer) pass `normalizeIndentToRoot = true`. Internal move
(`moveSelectionTo`, web `moveSelectionAcrossEditors`) does **not** — it hands the
text straight to `PasteHandler`, which re-anchors relative to the destination
(`indentDelta = destDepth - parsed[0].indent`), so a constant subtraction is a
no-op on re-paste anyway. Keeping normalization off the internal path avoids
depending on that paste invariant to stay correct. Covered by
`CopyCommonIndentTest` / the "EditorController copy" block in
`EditorController.test.ts`.
