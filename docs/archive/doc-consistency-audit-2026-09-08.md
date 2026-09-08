# Documentation consistency pass — 2026-09-08

## Scope and corrections

Repository-wide searches covered tracked Markdown, Kotlin/TypeScript source and test comments, build guidance, and Firestore rule comments. Current statements were checked against models, serializers, editor/save paths, sync code, configuration, and existing tests. Historical incident records and implementation plans retain their chronology with explicit scope notices.

- **Identity and hierarchy:** real IDs at line creation, empty-line documents, structural session saves, saved-ID tracking, and removal of save-time ID remapping. Updated the current contract in [line identity](../line-id-stability-catalog.md) and corrected [note types](../note-types.md).
- **Sync and caches:** signal-triggered delta pulls, persistent hydration, optimistic structured pushes, and the actual Android L2 result path. Removed obsolete collection-listener and version/op-ID claims from current architecture/schema descriptions.
- **Schema:** current alarm `dueTime`/`stages`, derived task attributes including `canceled_at`, line history, and user change signals. See [schema](../schema.md).
- **Scheduling:** replaced “not started” headers with implemented/planned boundaries while retaining pending verification. The separate Android delivery stack remains active; see [roadmap](../unified-schedule-roadmap.md).
- **Examples and operations:** corrected README directive examples and platform coverage, removed the unsupported web AI claim, documented debug signing in release builds, corrected test commands and Vitest/Playwright separation, and repaired the broken relative link/archive references.
- **Comments:** removed active descriptions of sentinel allocation, delayed structured pushes, and unwired history writers. Historical test selectors retain their names with explanatory comments; assertions and executable code are unchanged.

## Remaining implementation/documentation boundaries

1. **Text-only sync gates remain in code.** `web/src/hooks/useEditor.ts`, `web/src/editor/InlineSessionManager.ts`, and Android `ime/ViewDirectiveContent.kt` still contain tab-bearing text equality checks. Such checks cannot distinguish identical text/depth with different parent identities. Their former sentinel/D6 rationale is obsolete and has been removed. A behavior change would require a separate regression test and fix; this pass did not reproduce a UI failure or change those gates.
2. **Historical catalogs are not current API tables.** The earlier mutation catalog, controller extraction inventory, and design plans preserve old signatures and completed-incident evidence under explicit historical headings. Use the current contract, source declarations, and platform-gap document for implementation decisions.
3. **Scheduling verification stays pending.** Existing roadmap items for browser/device integration, the attribute index smoke test, and later scheduling phases were not marked complete by this pass. Unit tests do not establish device delivery or cross-device behavior.

## Validation

- Targeted web command: `npm --prefix web run test -- Conformance RecurrenceEngine TaskConfig NoteStore IdStability LineHistoryRepository`.
- Result: **12 files passed; 224 tests passed, 2 conformance cases skipped**.
- All local Markdown file links and heading anchors in the 72 previously tracked Markdown files resolved after corrections.
- Comment-stripped comparison against HEAD found no executable changes in the 67 edited source/test/rules files.
- `git diff --check` passed.
- Android builds, instrumentation, browser e2e, and deployed Firebase behavior were not run or changed.
