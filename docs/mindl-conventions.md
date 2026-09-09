# Mindl — language conventions

Mindl is TaskBrain's in-note directive DSL (`{...}` embedded in line text). This doc records the **language conventions** — the rules a new builtin, value type, or directive should follow so the language stays coherent. It is a companion to `docs/directive-caching.md` (result caching) and `docs/dsl-parity.md` (Kotlin ↔ TS parity); those cover mechanics, this covers *design principles*.

Authoritative source locations (mirrored on both platforms — `app/src/main/java/org/alkaline/taskbrain/dsl/` and `web/src/dsl/`):
- **Lexer / Parser / Expression** — `dsl/language/`. `Lexer(src).tokenize()` → `Parser(tokens, src).parseDirective()` → a `Directive { expression }` AST, obtainable *without* execution.
- **Executor / Environment / BuiltinRegistry** — `dsl/runtime/`.
- **Arg binding + coercion** — `dsl/runtime/ArgSchema.ts` (`coerceAndCheck`) / `.kt`.
- **Builtins** — `dsl/builtins/` (`ActionFunctions`, `DateFunctions`, `NoteFunctions`, `ComparisonFunctions`, …).
- **Directive detection** — `dsl/directives/DirectiveFinder` (`findDirectives`), `DirectiveSegmenter`.

## 1. The grammar is small and stable — design within it

The token set is fixed: braces, parens, comma, colon, semicolon, dot, star, `..`, number, string, identifier. There are **no list literals `[…]`, no duration literals (`-2h`), and no arithmetic operators (`- +`)**.

**New capability = a new builtin and/or value type, not a grammar extension.** Lists are variadic calls (`list(a, b, c)`); "durations" are offset *values* built by functions; ranges use `..`. Reach for a lexer/parser change only when there is genuinely no way to express something as a call — it is the most disruptive kind of change and breaks the "additive" posture most features can keep.

**Corollary — no negative number literals.** Because there is no `-` operator, a bare `-2` does not lex. A numeric constructor (`day_time_offset(days: 2, …)`) therefore only takes non-negative literals; the sign lives inside a **string** the builtin interprets (`parse_day_time_offset("-2d")`, `escalate(top_n: "-2h")`). That is by design — the string form is the sanctioned way to write a before-the-anchor (negative) offset, so the grammar stays operator-free.

## 2. Two syntactic forms — the split is by execution model, not shape

- **`{fn(args)}` — function-call directives.** `recur(...)`, `escalate(...)`, `view(...)`, `hopper(...)`, `schedule(...)`, `button(...)`.
- **`{.key: value}` — dot-assignment attributes.** State/values on the current note/line. Parses to `Assignment(PropertyAccess(CurrentNoteRef, key), value)` and routes to a property handler (`NotePropertyHandler.setProperty`). Adding an attribute key = a case in `setProperty`, not new grammar.

**Which form a facet takes is decided by *what executing it does*, not by its arg shape.** There are three execution models:
1. **Pure evaluation → a value/view, now.** Idempotent; renders something. `datetime(...)`, comparisons, `view(...)`, `hopper(...)`.
2. **Armed effect → fires on a trigger.** Rendering does nothing; a runner/tap produces a *new* result each firing. `button(...)`, `schedule(...)`, and the scheduling verbs `recur` (materialize next occurrence) / `escalate` (arm device stages).
3. **Declarative state → written, inert.** Renders to nothing, fires nothing; some other engine reads it. Every `{.key: value}` — `.due`, `.start`, `.prominence`, `.resolved_at`.

So an effect-launcher must be a call, and a bare value that only sits there must be an attribute. A one-value "verb" that does nothing on execution is the tell that it should be an attribute (this is why the task-scheduling gate is the `.start` attribute, never a `start_after()` directive). Do **not** split on arg shape (single-value → attribute, multi-arg → call) — that's a proxy that misclassifies; classify by execution model.

## 3. Value types are typed and symmetric

Temporal values form a family; extend it symmetrically rather than inventing ad-hoc encodings.

| value | type | constructor(s) | from string |
|---|---|---|---|
| date | `DateVal` | `date()` *(dynamic)* | `parse_date("YYYY-MM-DD")` |
| time | `TimeVal` | `time()` *(dynamic)* | — |
| date+time | `DateTimeVal` | `datetime(date, time)`, `datetime()` *(dynamic)* | `parse_datetime("YYYY-MM-DD HH:mm")` |
| day-time offset | `DayTimeOffsetVal` | `day_time_offset(days: 3)` *(non-negative)* | `parse_day_time_offset("-2d -3h")` |

Two properties matter:
- **`DateTimeVal` is a zone-less wall-clock** (ISO string, no offset). Timezone is applied downstream (the user timezone setting + the recurrence engine). Do not bake a zone into the value.
- **A single `DayTimeOffsetVal` carries two parts — calendar and fixed** (mirroring `DateTimeVal`'s date+time), and the split matters because it's `java.time` `Period` vs `Duration` (which the schedule engine already uses): the **day-part** is a calendar shift (DST-safe — "2 days before" keeps its wall-clock, applied as a `Period`); the **time-part** is a fixed duration (exact ms, applied as a `Duration`). The suffix routes each term to a *part*, not to a different type: `d`/`w` → day-part, `h`/`m`/`s` → time-part; one value can hold both. (There is one offset type, not a `DayOffsetVal`/`TimeOffsetVal` pair — parallel to the single `DateTimeVal`. Qualify future offset kinds — e.g. a document offset — with their own name.)

## 4. Two coercion layers — the terse/explicit line

This is the convention most likely to be gotten wrong. There are **two distinct mechanisms**, and they draw a deliberate line.

**(a) General coercion — `coerceAndCheck` (conservative).** Applies to every bound arg. It does:
- **scalar → list** — a lone value in a `list<T>` slot wraps to `[value]`.
- **temporal → string** — a `DateVal`/`TimeVal`/`DateTimeVal` in a `string` slot renders to its ISO form.

It **deliberately refuses string → temporal** (and number → string): `parse_date(5)` stays a type error, on purpose, to catch mistakes. So a **general value slot never auto-parses a string** — the caller must use `parse_*`.

**(b) Per-function string interpretation (idiomatic for directive/schedule-facing builtins).** A builtin declares `union: [Type, 'string']` and interprets the string *itself* in its `call`, with a helpful error:
- `schedule("daily", …)` → `scheduleFrequencyFromId(str)` (`ActionFunctions`) — error lists valid options.
- `daily_at("09:00")` / `weekly_at(…)` → `validateTimeFormat(str)`.
- comparison ops parse a string against a temporal operand (`ComparisonFunctions`).

**The line:**
> **Directive arguments interpret their own strings (terse); general value slots require an explicit `parse_*` (strict).**

So `escalate(top_n: "-2h")`, `recur(after: "3d")`, `recur("FREQ=DAILY")` are terse because those are schedule-facing directive args that parse in-builtin — but `.due: parse_datetime("…")` and `.start: parse_day_time_offset("-2d")` are explicit because an attribute value is a general slot (demoting the scheduling gate to the `.start` attribute deliberately costs it the terse form). When a builtin interprets a string, disambiguate by **shape/suffix** where possible (offset suffix picks day-part vs time-part; an ISO date vs a suffixed offset), and always emit a valid-options error on failure.

## 5. Dynamic values must be snapshotted

`date()` / `time()` / `datetime()` with no args are **dynamic** (they read "now") and are rejected at top level — they must be wrapped in `once{…}` (snapshot) or `refresh{…}` (re-evaluate). The `parse_*` constructors are **static** literals and need no wrapper. A builtin that reads ambient state (time, randomness) must be marked dynamic so the idempotency analyzer can enforce the wrapper.

## 6. Directives are idempotent; side effects go through `button` / `schedule`

Rendering a directive must be a pure, repeatable read. Mutations (`.append()`, `new()`, property writes) are only legal wrapped in `button(...)` (fires on tap) or `schedule(...)` (fires on a cadence). Keep new directives read-only unless they are explicitly action-typed.

## 7. Reuse the pipeline; don't scan twice

To read a line's directives, go through `findDirectives` → `parseDirective` → walk the AST. Do **not** write a second `{…}` scanner. Coercion lives in `coerceAndCheck` (one place); the only sanctioned per-builtin string handling is the deliberate interpretation of §4(b).

## 8. Parity is mandatory

Every language change lands on **both** platforms with matching semantics, pinned by tests (`docs/dsl-parity.md`, and golden-vector suites for value math). The two implementations are faithful mirrors; a builtin, coercion rule, or value type on one without the other is a bug.

## Related
- `docs/unified-schedule.md` / `docs/unified-schedule-roadmap.md` — the task-scheduling directives (`recur`/`escalate` + the `.due`/`.start`/`.prominence`/`.resolved_at` attributes + the `DayTimeOffsetVal` family) that motivated recording these conventions.
- `docs/directive-caching.md`, `docs/directive-caching-details.md` — result caching + staleness.
- `docs/dsl-parity.md`, `docs/dsl-parity-audit.md` — the cross-platform mirror.
- `docs/hopper.md` — a worked example of a view-directive built on these primitives.


## Pattern punctuation

`pattern(punct)` matches Unicode General Category **P** (punctuation) on both platforms, including Arabic and CJK punctuation, curly quotes, and supplementary-plane punctuation. Currency and mathematical symbols such as `$` and `+` are outside that category. Web compiles and restores patterns in Unicode mode so quantifiers count Unicode code points.
