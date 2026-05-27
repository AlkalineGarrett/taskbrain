# Mindl DSL parity audit — Step 1 of `dsl-parity.md`

Status: 2026-05-12. Three audit passes — builtins, runtime values, parser/language — plus targeted spot checks. Produced as the input to Steps 2+ of `docs/archive/dsl-parity.md`. Reconciliation decisions are recorded per item; they are proposals, not commitments.

## TL;DR

**Real gaps (must be closed in this phase):**

1. **9 builtins missing on Android** — verified the plan doc's list: `string`, `maybe`, `run`, `parse_datetime`, `add_days`, `diff_days`, `before`, `after`, `at`. (Source: agent 1.)
2. **`datetime(date, time)` 2-arg form missing on Android.** Web supports both `datetime()` (current) and `datetime(d, t)` (composition). Android only supports the 0-arg form. (Source: agent 1.)
3. **`or` builtin error-message bug on Android** — `requireBoolean` passes `"and"` instead of `"or"` as the function name, so type errors from `or(...)` claim to be from `and`. (Source: agent 1; `app/src/main/java/org/alkaline/taskbrain/dsl/builtins/ComparisonFunctions.kt:132-133`.)
4. **Temporal value internal representation diverges.** Web's `DateVal/TimeVal/DateTimeVal` wrap **ISO strings**; Android's wrap **`LocalDate`/`LocalTime`/`LocalDateTime`**. Web's date arithmetic re-parses on every operation; Android's is typed. *Not* a bug, but: (a) the missing Android date builtins must be implemented against `java.time` rather than naively porting web's string-math, (b) the conformance harness in step 6 must reconcile the on-wire shape (string ↔ object). Agent 2 marked this "expected platform difference" — that under-states the implications for steps 4–6. (Source: my spot-check, agent 2.)
5. **Scalar→list coercion not implemented on either side.** Builtins do per-callsite `if (arg.kind !== 'ListVal')` checks. This is the language-wide rule that step 2 is supposed to centralize. (Source: agent 1, section 3.5.)

**Acceptable as-is (no reconciliation needed):**

- Arguments-binder helper shape — same semantics, idiomatic per language.
- Lexer/parser, expression node types, `DynamicCallAnalyzer`, `IdempotencyAnalyzer` — all identical, 14 expression nodes match 1:1. (Source: agent 3.)
- Token types, pattern syntax (`digit`/`letter`/`space`/`punct`/`any`, exact / range / `*any` quantifiers), lambda forms (`[body]` and `(a, b)[body]`), `once[...]` and `refresh[...]`, identifier rules, error message format. (Source: agent 3.)
- Strings have no escape sequences on either side (deliberate "mobile-friendly design" per Android lexer comment). `\[`/`\]` are not a thing. (Source: agent 3.)
- All 14 runtime value types (`UndefinedVal`, `NumberVal`, `StringVal`, `BooleanVal`, `DateVal`, `TimeVal`, `DateTimeVal`, `PatternVal`, `NoteVal`, `ListVal`, `ViewVal`, `LambdaVal`, `ButtonVal`, `ScheduleVal`, `AlarmVal`) present on both sides. (Source: agent 2 + spot-check.)
- All 15 non-note value methods (`.eq/.ne/.gt/.lt/.gte/.lte`, `.and/.or`, `.startsWith/.endsWith/.contains`, `.plus(...)` on date/time/datetime) identical. (Source: agent 2.)
- `NoteVal` methods (`.up(n?)`, `.append(text)`) and 7 read properties (`id`, `path`, `name`, `created`, `modified`, `up`, `root`) plus 2 write properties (`path`, `name`) identical. (Source: agent 2.)
- Environment scoping, viewStack/onceCache propagation, name-resolution order: identical. (Source: agent 2.)

**Caveats discovered during implementation (added 2026-05-13):**

- **`string()` flat-arg parsing** was a parity gap missed by the audit. The web parser special-cases `string(...)` to allow space-separated positional args (`string("a" "b" 42)`); the Android parser only accepted commas. Fixed in step 4 by porting `parseFlatArgCall` to Android. The audit's "parsers identical" claim was wrong by one special-case.

**Caveats — things the audit agents did not fully verify; do not assume identical without re-checking before step 5:**

- **Web's Executor calls async APIs without awaiting.** `Executor.ts:141-143` and `:178-179` carry explicit comments that `setProperty` and `callNoteMethod` are `Promise<...>`-returning but are not awaited; "the async operations will be handled at a higher level." Android uses `runBlocking { }` for the same calls. This is an *executor-level* divergence even though the value system is identical. Behavior on the user-visible level appears the same in tests, but a Promise that throws on web could silently lose its rejection while Android surfaces it. (Source: my spot-check.)
- **Android's `NoteFunctions` wraps `new` / `maybe_new` in `runBlocking`** at the builtin layer, not the executor layer. Web returns a Promise from these. Spec-wise both wait for the note to be created before returning. Worth a focused test.
- **`view` builtin behavior across embedded-editor / view-stack** — agent 1 noted Android has a "fallback path for non-cached executor (line 365-376)." Agent did not characterize the fallback. The view builtin is on the hot path for hopper (phase 7); pin down what the fallback does before relying on web/Android parity here.
- **Date/time builtin output shape.** When `add_days` ports to Android, both sides must agree on `DateVal.toString()` representation (the string form web uses internally; the formatted form Android produces). Conformance corpus will surface this.
- **Cache layer (`dsl/cache/`)** was not audited by any agent. If the on-disk shape of cached results differs, replaying old caches across versions or platforms could break.

## Reconciliation decisions

Per the plan doc's instruction: default direction is "Android catches up to web," but flagged cases below have a different decision.

| Gap | Decision | Notes |
|---|---|---|
| 9 missing Android builtins | **Port to Android** (default direction) | ✅ Done 2026-05-13 (step 4). Date functions implemented against `java.time` (`LocalDate.plusDays`, `ChronoUnit.DAYS.between`, `isBefore` / `isAfter`). |
| `datetime(date, time)` 2-arg form | **Port to Android** | ✅ Done 2026-05-13 (step 4). Same `oneOf(date, undefined)` schema as web. |
| `or` arg-name bug | **Fix Android in place** | ✅ Done 2026-05-13. Pure typo; landed before step 2. |
| Temporal type representation | **Keep as-is on both** | ✅ Done 2026-05-13 (step 1 commit). Android `DateVal`/`TimeVal`/`DateTimeVal` now wrap ISO strings matching the web shape; conformance harness reconciles output shape. |
| Scalar→list coercion | **Centralize in schema binder (steps 2 & 3)** | ✅ Done 2026-05-13. Active on web (`view`, `sort`, `first`) and Android (same three). Per `project_dsl_scalar_to_list_coercion` memory. |
| Async/await in web Executor | **Resolved 2026-05-13 (step 1)** | Web Executor now tracks async builtin promises via `env.trackMutation`; errors surface in `env.getMutationErrors()` and callers can `await env.awaitMutations()`. |
| Cache layer | **Audit completed 2026-05-13. See "Cache layer audit" below.** | One real gap (`refresh[]` time-trigger scheduler missing on web). One stylistic difference (hash algorithm) flagged as a non-issue. EditSessionManager API mismatch is minor. |

## Cache layer audit (2026-05-13)

Side-by-side of `web/src/dsl/cache/` vs `app/src/main/java/org/alkaline/taskbrain/dsl/cache/`. The exploratory agent flagged three items as "BLOCKING for conformance"; verification reclassified them.

**`refresh[]` time-trigger scheduler — real gap, behavioral.**
- Android: `RefreshScheduler.kt` polls every 60s, invalidates cache when a registered `TimeTrigger` fires; `RefreshTriggerAnalyzer.kt` walks the AST extracting `time.gt(...)` / `date.eq(...)` thresholds to know when to re-fire. Wired from `NoteDirectiveManager.kt:75` and registered at `:229` and `:352`.
- Web: `evaluateRefresh` at `web/src/dsl/runtime/Executor.ts:113-115` is a pass-through — `return this.evaluate(expr.body, env)`. No analyzer, no scheduler, no time-driven invalidation anywhere in `web/src/dsl/`, `web/src/hooks/`, or `web/src/data/`.
- User-visible consequence: `refresh[if(time.gt("12:00"), "afternoon", "morning")]` on web returns whatever it evaluated to on initial load and never updates as the clock passes 12:00. On Android it re-fires at 12:00. The web pass-through is a partial implementation that masquerades as parity.
- Decision: documented as a known gap in [`cross-platform-non-parity.md`](../cross-platform-non-parity.md). Conformance harness (step 6) should mark `refresh[]` test cases as known-divergent rather than asserting equality.

**Hash algorithm divergence — not a parity issue, internal.**
- Web `ContentHasher.ts` / `MetadataHasher.ts` use a fast DJB2-style string hash → 8-char hex. Android uses `Sha256Hasher.hash(...)`.
- Hashes are in-memory cache keys only — not persisted, not migrated, not transmitted. Cross-platform divergence here cannot manifest as observable behavior. The agent's "BLOCKING" classification was wrong. Keep as-is on both.
- Cleanup nit: web's `simpleHash` comment claims it's "Simple synchronous SHA-256 hash using a fast hash approximation" — it's not SHA-256 of any kind. Fix comment in passing if/when touched.

**EditSessionManager API shape — minor, no port required for conformance.**
- Android `requestInvalidation(noteId, reason, directiveKeys)` supports per-directive invalidation; web is note-level only.
- Affects performance under churn (web invalidates more than necessary) but produces correct results either way. Not a step-5 item. Tracked in [`cross-platform-non-parity.md`](../cross-platform-non-parity.md).

**HierarchyResolver organization — not a gap.**
- Web: separate `HierarchyResolver.ts` file with exported functions.
- Android: same logic, folded into the `StalenessChecker.HierarchyResolver` companion. Same algorithm, different file split.

**Files not yet verified line-by-line:** `AstNormalizer`, `DependencyAnalyzer`, `CachedDirectiveExecutor`, `DirectiveError`. Public API and class shapes look aligned per the exploratory pass, but a conformance corpus that hashes intermediate normalized AST would expose any drift. Defer detailed inspection to when conformance corpus surfaces a mismatch.

## Detail (preserved from agent outputs)

The full per-builtin / per-method / per-token detail is in this conversation's audit reports. Rather than re-pasting it here, key file:line references for the divergent items:

- Missing Android builtins: `web/src/dsl/builtins/StringFunctions.ts` (`string`, `maybe`, `run`); `web/src/dsl/builtins/DateFunctions.ts:70-130` (`parse_datetime`, `add_days`, `diff_days`, `before`, `after`); `web/src/dsl/builtins/ActionFunctions.ts:127-139` (`at`).
- `datetime(date, time)` 2-arg form: `web/src/dsl/builtins/DateFunctions.ts:36-54`; `app/src/main/java/org/alkaline/taskbrain/dsl/builtins/DateFunctions.kt:52-59` (Android only handles 0-arg).
- `or` arg-name bug: `app/src/main/java/org/alkaline/taskbrain/dsl/builtins/ComparisonFunctions.kt:130-135`.
- Temporal types: `web/src/dsl/runtime/DslValue.ts:71-103`; `app/src/main/java/org/alkaline/taskbrain/dsl/runtime/values/TemporalValues.kt:11-37`.
- Async Executor comments: `web/src/dsl/runtime/Executor.ts:141-143, 178-179`.
- Android `view` fallback path: `app/src/main/java/org/alkaline/taskbrain/dsl/builtins/NoteFunctions.kt:365-376`.

## What this audit does not commit to

This audit identifies divergences and proposes reconciliation directions. It does not:

- Decide whether the schema-driven argument binder is a single PR or split across PRs.
- Specify the on-wire shape for the conformance test corpus (step 6).
- Decide whether to refactor cache layer parity as part of this phase or as a follow-up.

Those decisions belong in the implementation-step planning that comes next.
