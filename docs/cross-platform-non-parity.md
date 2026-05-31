# Cross-platform non-parity (Android ↔ Web)

The canonical list of features that **intentionally** or **knowingly** diverge between the two platforms. Companion to `docs/cross-platform-parity.md` (which asserts the default expectation: same experience on both sides).

Two stances are recorded here:

- **By design** — the asymmetry is a product decision; do NOT propose parity work, do NOT flag the absence on the other platform as a known limitation in user-facing copy.
- **Known gap** — parity is intended but not implemented yet. Open follow-up.

When you add or remove an entry here, also update the link from any nested doc that previously asserted the divergence inline.

## By design

### Alarms — Android only

- **Where it lives:** `app/src/main/java/org/alkaline/taskbrain/notifications/`, `AlarmRepository.kt`, `RecurringAlarmRepository.kt`, `AlarmManager.kt`.
- **Why:** Web has no equivalent OS-level notification scheduling primitive that satisfies the recurring/precise behavior the alarm feature needs. Browser notifications are best-effort and require the tab to be open.
- **How to apply:** If you find yourself writing alarm code on web, stop. The DSL `alarm(...)` builtin returns an `AlarmVal` on both platforms (so directive evaluation doesn't crash on web), but the alarm is never actually scheduled by the web client.

### Recover screen — web only

- **Where it lives:** `web/src/screens/RecoverScreen.tsx`.
- **Why:** Building this kind of cross-note recovery UI on Android is harder than the value justifies. The user explicitly chose to scope it to web.
- **How to apply:** When extending Recover-screen functionality (parked cuts, orphan recovery, batch-deleted clusters, etc.), do not propose Android parity as a follow-up. Android's `NoteListScreen` has an inline deleted-notes section, but that's a different concern (top-level soft-deleted notes in the list view) — not a Recover-screen substitute and not something to expand toward Recover-screen feature parity.

### DSL cache hash algorithm — different by platform

- **Web:** `web/src/dsl/cache/ContentHasher.ts` / `MetadataHasher.ts` use a fast DJB2-style string hash, 8-char hex output.
- **Android:** `app/src/main/java/org/alkaline/taskbrain/dsl/cache/ContentHasher.kt` / `MetadataHasher.kt` use `Sha256Hasher.hash(...)`.
- **Why:** These are in-memory cache keys only — never persisted, transmitted, or migrated. The cache is rebuilt from scratch each session per platform. Android picks up `Sha256Hasher` as a transitive dependency; web avoids adding a crypto dependency for a per-session in-memory map.
- **How to apply:** Don't "fix" this. The cache key just needs to be deterministic and collision-resistant within one platform.

## Known gaps (parity intended, not yet implemented)

### DSL `refresh[]` time-trigger scheduler — Android only

- **Android:** `app/src/main/java/org/alkaline/taskbrain/dsl/cache/RefreshScheduler.kt` polls every 60s. `RefreshTriggerAnalyzer.kt` walks the AST extracting `time.gt(...)` / `date.eq(...)` thresholds. `TimeTrigger.kt` is the sealed hierarchy. Wired in `NoteDirectiveManager.kt`.
- **Web:** `evaluateRefresh` at `web/src/dsl/runtime/Executor.ts:113-115` is a pass-through (`return this.evaluate(expr.body, env)`). No analyzer, no scheduler, no time-driven invalidation anywhere in `web/src/dsl/`, `web/src/hooks/`, or `web/src/data/`.
- **User-visible consequence:** `refresh[if(time.gt("12:00"), "afternoon", "morning")]` on web returns whatever it evaluated to on initial load and never updates as the clock passes 12:00. On Android it re-fires at 12:00 and re-evaluates.
- **Status:** Open. Identified during the DSL parity audit (`docs/archive/dsl-parity-audit.md`). Decision deferred pending phase-2 scope. Conformance harness (step 6 of `docs/archive/dsl-parity.md`) should mark `refresh[]` directives as known-divergent rather than asserting equality.

### DSL `pattern(punct)` matching

- **Web** (`compilePattern` in `web/src/dsl/runtime/DslValue.ts`): compiles the `punct` char class to `[\p{P}]` and constructs `new RegExp(...)` without the `u` flag. Without `u`, `\p{P}` is interpreted as literal `p` / `{` / `P` / `}` — `matches("!", pattern(punct))` returns **false**.
- **Android** (`PatternVal.kt`): compiles to `[\p{Punct}]` using Java regex's ASCII punct property — same call returns **true**.
- **Status:** Open. Fix direction undecided because beyond the missing-flag bug, the semantics differ: `\p{P}` (Unicode) is broad (matches `…`, smart quotes, etc.); `\p{Punct}` (Java ASCII) is narrow (ASCII punctuation only). Picking one defines what `punct` means in Mindl.
- **Tracked in corpus as `knownDivergent`.**

### DSL `EditSessionManager.requestInvalidation` granularity

- **Android:** `requestInvalidation(noteId, reason, directiveKeys)` supports per-directive invalidation.
- **Web:** note-level only.
- **User-visible consequence:** Web invalidates more directives than necessary under edit churn — a performance limitation, not a correctness gap.
- **Status:** Open. Low priority; produces correct results either way.

### Editor space-to-tab indent affordance — Android only

- **Android:** `BulletTextTransformer.kt:302-326` (`handleSpaceToTabIndent`, tab written at `:324`) converts a space typed in the indent area (after leading tabs, before the bullet/checkbox) into a tab — so "space then bullet" becomes an indent gesture.
- **Web:** no equivalent. Web has a *different* affordance — double-space-to-unindent (`lastSpaceIndentTime` / `DOUBLE_SPACE_THRESHOLD_MS` in `EditorState.ts`).
- **User-visible consequence:** the same keystroke sequence indents on Android but inserts a literal space on web.
- **Status:** Undecided, pending **Open Decision E** in `docs/hierarchical-storage-audit.md` (Phase 6): keep-and-restructure as a structural reparent, drop it for Tab-key-only parity, or port to web. Documented here because it was previously a silent divergence.
