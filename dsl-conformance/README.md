# DSL conformance corpus

A shared corpus of Mindl directives + expected results, exercised by both platforms' test suites to lock down cross-platform parity.

- Web runner: [`web/src/__tests__/dsl/Conformance.test.ts`](../web/src/__tests__/dsl/Conformance.test.ts) (Vitest).
- Android runner: [`app/src/test/java/org/alkaline/taskbrain/dsl/ConformanceTest.kt`](../app/src/test/java/org/alkaline/taskbrain/dsl/ConformanceTest.kt) (JUnit).

Both runners read the repository-root `dsl-conformance/corpus.json`. Web resolves it relative to the runner file; Android locates it from the module or repository working directory.

## Format

```jsonc
{
  "cases": [
    {
      "name": "human-readable case name",
      "directive": "{<mindl source>}",
      "env": { "mockedTime": "2025-06-15T10:30:45" },  // optional
      "expected": { "type": "<typeName>", "value": <inner> }
    }
  ],
  "knownDivergent": [
    {
      "name": "...",
      "directive": "...",
      "reason": "why this can't be asserted equal across platforms today"
    }
  ]
}
```

`expected` mirrors the wire shape produced by `serializeValue` (web, `web/src/dsl/runtime/DslValue.ts`) and `DslValue.serialize()` (Android, `app/src/main/java/org/alkaline/taskbrain/dsl/runtime/values/DslValue.kt`). Both already exist and produce identical JSON for primitive-y values — that's why this format works without bespoke serializers.

`expectedDisplay` (optional) is the value's chip text, `toDisplayString` on both platforms. Datetimes display as `2026-12-18 13:31:56` (the form typed in `parse_datetime`); dates as `2026-12-18`. Add it to a case whenever a value type's display matters, so a platform can't drift (web and Android once showed `2026-12-18, 13:31:56` vs `2026-12-18T13:31:56`).

### Type names

`undefined` · `number` · `string` · `boolean` · `date` · `time` · `datetime` · `day_time_offset` · `pattern` · `note` · `list` · `view` · `link` · `lambda` · `button` · `schedule` · `alarm` · `recur` · `escalate`

### Optional fields

- `env.mockedTime` — ISO datetime string (`YYYY-MM-DDTHH:mm:ss`). Both runners parse it as local-time and inject via `withMockedTime`/`NoteContext.mockedTime`. Affects `date`/`time`/`datetime` dynamic builtins.
- `env.currentNote` — `{ id, path?, content? }`. Both runners build a `Note` with these fields (other fields default) and inject as the environment's current note. Required for `{.}`, `{.id}`, `{.name}`, `{.path}`, etc.
- `env.notes` — `[{ id, path?, content? }, ...]`. Both runners build `Note` objects with these fields (other fields default) and inject as the environment's note list. Required for `note(id: ...)`, `find(...)`, `view(...)`, and anything else that walks the note set. Notes have `userId = "conformance-user"` and `createdAt = updatedAt = null` — match that in the expected serialized form.

- Each note fixture can include `lines: [{ content, branchId, parentBranchId? }]`. Supply explicit structure for multi-line notes used by `branch` or `hopper`; the fixture's top-level `content` is the joined note text. `content` is a corpus field, mapped to the production `Note.text` field.

### Number normalization

Web stores numbers as JS `number` (no int/float distinction). Android stores as `Double`. Both runners normalize integers to integer form before comparison so `5` vs `5.0` doesn't fail a case.

## `knownDivergent` cases

Listed but not asserted. Track the underlying gap in [`docs/cross-platform-non-parity.md`](../docs/cross-platform-non-parity.md).

When a divergence is closed, move the case from `knownDivergent` to `cases`.

## Adding cases

1. Add a new entry under `cases`. Keep `name` short and unique; the runners use it as the test-case identifier.
2. Run both test suites:
   - `npm --prefix web run test -- Conformance`
   - `./gradlew :app:testDebugUnitTest --tests "*ConformanceTest"`
3. If only one platform fails, you've found an actual parity bug — fix it before merging.
4. If a case is truly platform-divergent and can't be reconciled in the same change, move it to `knownDivergent` and document the gap in `docs/cross-platform-non-parity.md`.

## What this corpus does NOT cover

- **Time-driven `refresh{}` re-evaluation** — web has no scheduler (see non-parity doc). Listed under `knownDivergent`; the common initial evaluation is asserted separately.
- **Async behavior** (`new(...)`, `set property`) — both platforms ultimately return the same value, but timing differs (web uses `env.trackMutation`, Android `runBlocking`). The web runner waits for tracked mutations and asserts that no mutation errors occurred; the corpus checks return values and successful evaluation, not timing.
- **Mutation side effects** — the corpus runs purely against the evaluator; no Firestore, no actual mutations. The directive must be self-contained.

The corpus includes unified-schedule rule values, all five occurrence attributes, and hopper filtering for checked, implicitly completed, and cancelled tasks. It does not exercise recurrence materialization, alarm firing, task-config extraction, or history persistence; those have dedicated tests.
