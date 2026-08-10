# Deep-link navigation + link directive

Plan for the cross-note navigation primitive (open top-level ancestor, scroll to referenced child) and a new `link` directive that uses it. Replaces ad-hoc per-feature navigation for cross-note references; positions the primitive as a framework-level concern used by hopper labels, alarm references, embedded views, and any future cross-note linkage.

## Why this exists

Today, references to child notes via `{view(<id>)}` (after Phase 4) embed the referenced content but offer no obvious affordance to navigate to it. Clicking the embedded label should open the referenced note. Because notes in TaskBrain may live deep inside a top-level parent's child structure, "open the referenced note" reduces to "open its top-level ancestor and scroll to the referenced child's position within that ancestor."

This primitive belongs at the framework level. Hopper labels (Phase 7), alarm references, embedded views, future cross-note links — all want the same behavior. Building it per feature is duplication that drifts.

The `link` directive is a thin surface for the navigation primitive: a clickable label with no embedding. Useful where the user wants to point at another note without including its content (e.g., a journal-style "follow-up to: {link X}" reference).

## Scope

**Changes:**
- Navigation primitive (framework-level): takes a note id, walks the parent chain to find top-level ancestor, opens it in the editor, scrolls / focuses to the target line.
- `{link(note(id: "..."))}` Mindl builtin: renders as the target's first-line text, clickable, fires the navigation primitive.
- `{view(...)}` rendering uses the navigation primitive for its label-click action.

**Does not change:**
- Existing note-open routing for normal "click a note in the sidebar" navigation. Adds a navigate-with-scroll-target overload, doesn't replace the basic path.
- `{view(...)}`'s embedded rendering behavior; only adds a click target.

## Dependencies

- **Phase 4 (id-as-reference)** introduces `note(id: "...")`, which is the canonical argument shape for `link`.

## Implementation

### Step 1 — Ancestor resolution utility

Add a utility (web + Android) that resolves a note id → top-level ancestor id + position-within-ancestor. Walks the parent chain via NoteStore. Edge cases:
- Target is already top-level: ancestor = target, position = first line.
- Target's parent chain contains a soft-deleted ancestor: probably treat as broken reference; raise.
- Target id is unresolvable: raise.

### Step 2 — Navigate-and-scroll

Extend the existing note-open mechanism to accept an optional "scroll to this line id" parameter. After opening, the editor scrolls / focuses to the line.
- Web: interacts with editor session restoration and likely intersection-observer logic.
- Android: interacts with recyclerview / list scroll positioning.

Re-query the line's current position immediately before scrolling, not at navigation-request time — otherwise rapid edits between request and scroll can land at the wrong position.

### Step 3 — `link` builtin

- Schema: one positional arg of NoteVal type (single note via scalar→list coercion exception — actually no, this argument expects a single NoteVal, not a list; declare it as scalar in the schema).
- Renders as the target's first-line text. Click handler fires the navigate-and-scroll primitive with the target's id.
- Empty first line: no label rendered. Consistent with the alarms / hopper "label from referenced line's text" convention.

### Step 4 — `view` label-click wiring

`{view(...)}`'s rendered label/header click invokes the navigation primitive for the referenced note. The rendering machinery uses the primitive directly; no new directive is involved.

## Risks / open questions

- **Scroll positioning under live editing.** If the target line's position shifts between the navigation request and the scroll, the scroll could land at the wrong line. Re-query position immediately before scrolling (covered in Step 2).
- **Concurrent navigation.** Rapid clicks queue multiple navigation requests. Coalesce or cancel earlier requests to avoid landing on an in-flight stale target.
- **Focus stealing.** Scroll-and-focus moves the user's cursor. Acceptable for explicit click navigation; problematic if any incidental hover/keystroke triggers it. Confirm that only explicit click events fire the navigation.
- **Cross-tab navigation (web).** If the target note is open in another tab/window, the navigation behavior is ambiguous. Probably: navigate in the current tab. Decide.

## Test plan

- Unit: ancestor resolution for various depths and edge cases (target is top-level, soft-deleted ancestor, missing target).
- Integration: click on `view`'s label opens correct note at correct position; `link` directive renders + navigates.
- Cross-platform: same target id → same destination on both platforms.
- Playwright e2e on web: full click-and-scroll path; rapid-click stability.
- Manual: navigate to deeply-nested child note via `link`; navigate via `view` label; verify scroll precision.
