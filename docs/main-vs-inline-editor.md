# Main editor ↔ inline editor

Both surfaces share `EditorState`, `EditorController`, `EditSession`, unified undo, structural save payloads, and `saveNotes` batching. `InlineEditSession` adds embedded-view state to the shared session bookkeeping.

## Shared contracts

- **Rows:** Android uses `EditorLineItem`; web uses `EditorLineRow`. These wrappers own indentation, selection, completion styling, and platform-specific layout/focus wiring. Do not bypass them in either surface.
- **Save transforms:** call `EditorController.prepareForSave` before explicit saves and before saving dirty embedded sessions. Android main-editor panic saves use their content-consistency guard and rely on blur finalization rather than running transforms inside that guard.
- **Structure:** initialize sessions from authoritative `Note.lines`. Missing/healed structure must be resolved through the repository load path, not synthesized from text.
- **Dirty detection:** `EditSession` compares text and parent identities and includes pending occurrence reversals/history writes. Refresh `childrenBases` from `SaveResult.postSaveChildren` and use the session's saved baseline.
- **Directive execution:** buttons and mutations inside an embedded note execute against that session's note, not the main note. Android supplies session-scoped callbacks; web supplies an embedded context and mutation applier.
- **Directive results:** each embedded session owns results that edit/refresh can update. Android populates the session during computation; web seeds it from the parent view memo and preserves local overrides until a new source arrives.
- **Expansion:** multiple directive edit rows may be open. Embedded keys use `onceAwareKey(sourceText, lineBranchId)`; source lookup for confirmation uses the directive's source text, not a character offset stored in the key.
- **Symbols and identity:** inline alarm symbols route to the alarm dialog. Android row identity uses stable `tempId`; web uses `effectiveId`. See [platform differences](cross-platform-non-parity.md).

## Intentional surface differences

The main surface owns the scroll container, outer gutter, and lifecycle/navigation save hooks. Embedded sessions participate through the active-editor coordinator and parent save flow. Surface callbacks can differ; core mutations and save semantics must remain shared.

## Open follow-ups

### Scroll-into-view

An inline editor does not own its scroll surface. Requests to reveal its cursor need to reach the parent's scroll state through the active-editor coordinator.

### Nested view directives

Android inline pointer input does not receive the same nested directive routing data as the main editor. Editable recursive embedding needs both rendering and gesture wiring. Before enabling it, scope each result's collapsed/expanded state to the owning session; using the main note's expand set would couple unrelated surfaces.

### Structural sync comparisons

Some main/inline external-sync gates compare tab-bearing text. That detects indentation changes but cannot distinguish a same-depth reparent. Use structured signatures when checking parent identity; see [note types](note-types.md#anti-pattern-5--change-detection-on-a-rendered-joined-string-instead-of-the-structured-form).

## Visibility bands

Both surfaces run the same four-band save transforms and clock-driven display ordering. Clock-only permutations update the saved baseline separately so they do not absorb unsaved edits or create a dirty session. Recurring history projections render through the embedded view entry point outside the real line list. Their checkbox drafts write back through the owning controller and its ordinary save batch; they never register synthetic branches or independent editor sessions.
