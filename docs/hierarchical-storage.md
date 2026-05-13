# Hierarchical note storage

Plan for replacing the current flat-list-with-visual-indentation model with explicit hierarchical structure at the document level. Includes stripping tabs from stored text, making indent / unindent structural operations, and replacing paste handling with a depth-aware import algorithm. The largest foundational change in the sequence.

## Why this exists

Today, a note's children are stored as a flat ordered list (`containedNotes`); hierarchy is purely visual, derived from tab-prefix counts in each line's `text`. `LineState.indent()` is a pure textual operation (`'\t' + this.text` — see `web/src/editor/LineState.ts:58-61`) with no structural semantics. This works for rendering but creates several real problems:

- **Structure isn't first-class.** Operations like "delete this line's subtree" require contiguous-by-depth scans of the line list. Subtree boundaries are inferred at runtime; they don't exist in the data.
- **The delete-doesn't-slurp-children gap** (noted in design but deferred) is a direct consequence: with no parent pointers, delete doesn't know what its children are. Once hierarchy is real, the fix is one line.
- **The "first sub-bullet indent" case** (indenting a line with no previous sibling) currently just inserts a tab character with no structural meaning — visually creates an orphaned depth-2 line.
- **Mixed concerns in line text.** Tabs are presentation; content is data. Stored as one string, they need parsing to separate. Diffs and content equality checks become tab-aware everywhere.
- **The hopper boundary semantics need hierarchy.** Phase 7's enforcement of "this operation can't escape the play area" requires real subtree pointers; visual-depth-parsing is brittle.

This phase aligns the data model with the user's mental model of notes (outline-shaped) and makes structural operations first-class.

## Scope

**Changes:**
- Schema: each line doc gets a parent-pointer field. (Or alternatively a children-pointer list — pick one based on access patterns; see Step 1.)
- Storage: tabs no longer in line `text`. Each line's `text` is pure content.
- Editor: indent / unindent become structural mutations; paste becomes a depth-aware import (see Step 5).
- Migration: one-shot transformation of existing notes, deriving hierarchy from current tab counts.
- Cross-platform flag day: both clients updated before the schema change runs.

**Does not change:**
- Line identity invariant (every line is still a Firestore doc).
- Soft-delete semantics.
- The directive system's interface (it sees notes through the data layer, which keeps its public shape).
- The visible render output (indentation looks the same to users).

## Dependencies

Independent of Phases 1–5. **Required for Phase 7 (hopper)** — boundary checks depend on real subtree pointers.

## Pre-implementation verification

1. **Audit every line-text reader.** Anywhere code parses tabs out of `text` (`LinePrefixes.ts`, `CompletedLineUtils.ts`, paste handling, render path, save flow) needs to switch to reading depth from the hierarchy. Find these first; they're the migration's failure surface.
2. **Audit every line-text writer.** Anywhere a tab is prepended to `text` (`LineState.indent`, paste, possibly more) becomes a structural mutation. Convert to operate on parent pointers.
3. **Confirm undo system can handle structural ops.** Per `docs/undo-redo-architecture.md`, current ops are textual. Structural reorders / re-parentings may need new op types or a wider intent record.
4. **Audit the save flow.** `docs/save-robustness-architecture.md` describes flat-line-list semantics. Hierarchical inserts / moves need re-thinking of the save shape. Plan this before writing new editor ops.

## Implementation steps

### Step 1 — Schema and data model

- Decide: parent-pointer (`parentLineId: string?` per line, null at top level) or children-pointer (`childLineIds: string[]` on the parent). Recommendation: parent-pointer. Children-of becomes a query, but mutations are simpler (one write per move, not parent rewrites). Confirm against access patterns before committing.
- Add to web and Android schema definitions; regenerate types.

### Step 2 — Migration

- For each existing note, walk lines top-to-bottom. Use tab count to derive depth. Assign parent pointers per "depth N's parent = nearest preceding line at depth ≤ N-1; jumps clamp to max-depth + 1."
- Strip tabs from stored text in the same pass.
- Run as a one-shot against the live database with a backup. Single-user context makes this feasible.

### Step 3 — Read path

- Reconstruction logic builds the tree from parent pointers. Renders flat (with depth indicator) for the editor.
- Update `reconstructNoteLines` (or equivalent) to walk the tree, emit ordered lines + depth-derived indent visualization.

### Step 4 — Structural indent / unindent

- `LineState.indent()` → `EditorController.indentLine(id)` which re-parents the line to its previous sibling.
- `LineState.unindent()` → `EditorController.unindentLine(id)` which promotes the line to a sibling of its current parent.
- Edge: indent the first sub-bullet (no previous sibling). No-op (matches user expectation; not an error).
- Edge: unindent at depth 0. No-op or block (depth 0 is already top-level under the note's root).

### Step 5 — Paste algorithm

Replaces the current tab-preserving paste with a depth-aware import:
1. Pre-scan: identify all unique leading-whitespace prefixes in the paste, excluding empty lines.
2. Subtract common leading prefix from each pasted line (so the shallowest pasted line is at relative depth 0).
3. Rank unique prefixes by length; assign each a depth level by sort order.
4. Walk lines sequentially; each line's depth = `min(rank-of-prefix, previous-line-depth + 1)`. The clamp prevents depth jumps that would orphan lines (e.g., depth 1 followed by depth 3 in the source).
5. Anchor: shift all depths by the destination line's depth, so the shallowest pasted line lands at the same depth as the line being pasted onto.
6. Insert with parent pointers set per the resulting depths.

Edge: mixed tabs and spaces at the same nesting level in the source → treated as distinct prefixes → distinct depths. Faithful to the (inconsistent) source rather than over-clever coalescing.

### Step 6 — Other structural operations

Audit and rewrite:
- **Backspace-merge** (line + previous line). Decide: re-parent the merged-away line's children to the merged-with line; or block the merge if it would orphan children.
- **Move up / down.** Structural swap with previous / next sibling.
- **Paste-replace.** Same as paste, scoped to the replaced range.
- **Selection delete / cut.** Subtree-aware; deleting a parent takes its children with it (closes the delete-doesn't-slurp-children gap as a free side effect).
- **Recycle** (Phase 1). Now operates on real subtree pointers rather than visual-indent contiguous lines. Re-verify after the migration.

### Step 7 — Serialization out (clipboard, export)

When emitting a subtree for an external target, re-add tabs based on depth so the flat-text representation makes sense outside TaskBrain. Default: one tab per depth level. Per the earlier design discussion, indent-style round-tripping (preserving the source's exact whitespace) is deferred until a workflow demands it.

### Step 8 — Tests

- Migration tests against representative existing notes (including pathologically-indented ones).
- Editor op tests for every structural mutation, including edge cases.
- Paste tests with various source formats (Python 2-space, Python 4-space, single-tab, mixed-indent, depth jumps).
- End-to-end on both platforms.

### Step 9 — Cross-platform cutover

- Deploy both clients with the new model + migration runner.
- Run migration once.
- Old-format reads are no longer supported after migration. Coordinate the cutover; do not stage between clients.

## Risks / open questions

- **Migration accuracy** for notes with inconsistent indentation. The clamp rule resolves most cases, but pathological inputs need a defined outcome. Audit existing notes for unusual shapes; if any look problematic, decide their migration outcomes explicitly.
- **Undo across structural mutations** needs new op types or a wider intent record. Plan undo support *before* writing the new editor ops, not after.
- **Save flow interaction.** The save layer handles flat line lists with deletion tracking today. Hierarchical inserts / moves need re-thinking. Coordinate with `docs/save-robustness-architecture.md`.
- **Directive cache and live sync** invalidation: any directive that walks note structure needs re-verification under the new model. Reference `docs/live-cross-platform-sync.md` and `docs/directive-caching.md`.
- **NoteStore alignment:** confirm the per-line doc model is preserved (yes — each line is still a Firestore doc; only the parent-link is new). Memory: `project_per_line_doc_foundational`.
- **Performance.** Loading a deeply-nested note now requires traversing children. At alpha scale this is fine, but worth benchmarking before assuming. Reference `docs/firestore-efficiency.md`.

## Test plan

- Unit: schema migration on representative inputs; structural ops; paste algorithm; backspace-merge with subtree.
- Integration: full migration on a copy of the dev database; verify all directives still evaluate correctly post-migration.
- Cross-platform conformance: identical notes render identically.
- Manual: end-to-end editing session covering common workflows, including paste from external sources (Python, Markdown outlines).
- Regression: every directive in `mindl/index.html`'s examples still works post-migration.
