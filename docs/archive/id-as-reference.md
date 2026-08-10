# DSL id-as-reference support

Plan for adding a Mindl builtin that takes a raw note id and returns a NoteVal, plus a UI action that puts a directly-pasteable reference on the clipboard. Foundation for hopper directives, alarm targeting, and any future feature that needs to reference a note by its stable id rather than by content or path.

## Why this exists

The Mindl DSL currently addresses notes by `path`, `name`, or via a `where` lambda (see `find` in `web/src/dsl/builtins/NoteFunctions.ts`). There is no id-based lookup primitive. `view` strictly requires a `ListVal` and does not accept a single NoteVal — `{view(<raw-id>)}` won't parse.

Note ids are the canonical identifier in TaskBrain — they're stable across renames and structural changes (see `docs/data-model-overview.md` and the line-identity invariant in CLAUDE.md). The DSL should reflect that. The user has stated (memory: `project_directives_are_raw`) that ids appear in directive source as raw ids; this phase makes that possible at the DSL level.

User-side: copying a stable reference to a note (for embedding in a directive) currently has no first-class action. Users have no way to know what a note's id is without inspecting Firestore directly.

## Scope

**Changes:**
- New Mindl builtin: `note(id: "...")` returning a NoteVal, or raising "Invalid note: <id>" for unresolvable ids.
- "Copy reference" UI action on notes (header / context menu) that puts the canonical form on the clipboard.
- Canonical clipboard form: `note(id: "<raw-id>")` — pasteable directly into a directive without further wrapping.
- Cross-platform on both the builtin and the UI action.

**Does not change:**
- Existing path/name-based addressing in `find`. id-based and path-based addressing coexist.
- `view`'s argument handling. Relies on Phase 2's scalar→list coercion to accept a single NoteVal.

## Dependencies

- **Phase 2 (DSL parity catch-up)** must land first. The schema infrastructure introduced there is where the scalar→list coercion lives, which makes `{view(note(id: "..."))}` work without an explicit list wrapping. Without that, this phase would have to either ship `view`-specific code to accept a NoteVal (out-of-band with the general rule) or require users to write `view(list(note(id: "...")))`.
- **Phase 3 (line-id stability audit)** must land first. This phase makes line ids user-visible in directive source; the audit verifies the underlying invariant — and adds runtime assertions catching future regressions — before that user-visible exposure. Without it, a silent id swap in some edit path would break user-authored directives with no warning surface.

## Implementation

### Step 1 — `note(id: "...")` builtin

- Web: add to `web/src/dsl/builtins/NoteFunctions.ts`. Schema declares one required named arg `id` of string type.
- Lookup: query the local note cache by id. Hit → return `noteVal(note)`. Miss or soft-deleted → raise `ExecutionException("Invalid note: <id>")`.
- Android: matching implementation in the parallel location.

### Step 2 — "Copy reference" UI action

- Web: action in the note header / context menu. Reads the current note's id, formats as `note(id: "<id>")`, writes to clipboard via the existing clipboard utility (memory: `feedback_clipboard_keys_no_native` — use JS clipboard, not native events).
- Android: equivalent menu action.

### Step 3 — Document

- Update `mindl/index.html` to document `note(id: "...")` in the Notes section.
- Add a Patterns section example showing the copy-paste authoring flow for view directives via id.

## Risks / open questions

- **Soft-deleted notes:** the recommendation here is to raise "Invalid note" for soft-deleted targets — directives shouldn't render deleted content, and this matches the loud-failure principle. If there's a use case for explicitly rendering a soft-deleted note (e.g., admin/recovery UI), reconsider. Default: raise.
- **Embedded ids and rename safety:** ids are stable, but the referenced content can change. A directive `{view(note(id: "abc"))}` displaying the target's first-line as label (per the "label from referenced line's text" convention) will reflect renames automatically. Confirm that the directive cache invalidates correctly when a referenced note's first line changes — this likely already works for path-based `find` results, but verify for id-based resolution.
- **Cache vs. fresh read:** `note(id: ...)` reads the local cache. For very recently-deleted notes, the cache may still hold them briefly. Acceptable; the next sync removes them. Don't bypass the cache for "freshness" — the cost is unjustified.

## Test plan

- Unit: builtin returns correct NoteVal for a live id; raises for missing id; raises for soft-deleted id.
- Integration: "Copy reference" produces correctly-formatted clipboard content; pasting into a `{view(...)}` directive renders the target.
- Cross-platform parity via the conformance harness from Phase 2.
- Manual: end-to-end "create note → copy reference → paste into another note's directive → see embedded view" on both platforms.
