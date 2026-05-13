# Mindl DSL parity catch-up

Plan for closing the parity gap between web and Android DSL implementations, introducing schema-driven argument binding (which carries the language-wide scalar→list coercion rule), and adding cross-platform conformance tests. Written against the alpha codebase after a doc-update agent revealed substantial Android/web divergence.

## Why this exists

The doc-update pass at `mindl/index.html` revealed nine builtins present in the web DSL but missing on Android: `string`, `maybe`, `run`, `parse_datetime`, `add_days`, `diff_days`, `before`, `after`, `at`. Cross-platform parity is a documented invariant (`docs/cross-platform-parity.md`); the current divergence violates it directly.

Beyond the missing nine, the agent's pass only checked registry-level registrations. It did not cover value methods (`.append`, `.up(n)`), property reads (`id`, `path`, `name`, `created`, `modified`, `up`, `root`), pattern syntax (`*any`, `punct`), refresh-block semantics, or bracket-escape behavior. Those need a parity pass too.

Without conformance tests, parity drifts as soon as it's fixed. The durable answer is shared test inputs run against both implementations with asserted-equal outputs.

This phase also introduces the argument-binding infrastructure that supports the language-wide scalar→list coercion rule (memory: `project_dsl_scalar_to_list_coercion`).

## Scope

**Changes:**
- Add missing Android builtins, matching web semantics.
- Reconcile signature / default-value differences for parallel builtins.
- Audit value methods, property reads, pattern syntax, refresh, escape.
- Introduce schema-driven argument binding: declarative arg shapes, uniform coercion (including scalar→list), uniform error messages.
- Cross-platform DSL conformance test harness.

**Does not change:**
- Directive evaluation order or rendering pipeline.
- Existing builtin behavior, except where reconciliation requires it.
- The directive syntax surface (`[directive(args)]`).

## Dependencies

Independent of Phase 1 (recycle). Comes before all subsequent DSL work (id-as-reference, link directive, hopper).

## Pre-implementation verification

1. The agent's missing-builtin list is a starting point, not exhaustive. Run a side-by-side comparison of:
   - Top-level builtin registrations (`BuiltinRegistry.kt` vs `BuiltinRegistry.ts`).
   - Value methods and properties — these live in the runtime values, not the registry.
   - Parser-level syntax features (lambda forms `[body]` / `(args)[body]`, pattern classes, escape sequences, `refresh[block]` form).
2. Resolve any further divergences before implementation begins. Produce a single audit document as the input to subsequent steps.
3. Decide reconciliation direction case-by-case. Default is "Android catches up to web," but for any case where web's behavior is wrong (rather than just absent), web changes too. Don't assume.

## Implementation steps

### Step 1 — Audit document

Side-by-side comparison: each builtin / method / property listed with web behavior, Android behavior, decision (port to Android / fix web / both). Output is the input to all subsequent steps.

### Step 2 — Argument schema infrastructure (web first)

- Add `ArgSchema` declarations to web builtins. Each declares positional args (required, with type) and named args (with type and default).
- Argument binder reads schemas, coerces inputs, generates consistent error messages.
- Scalar→list coercion applied at the binder for any arg declared as `list of T` when a `T` is passed.
- Migrate existing builtins to use schemas in the same PR; remove inline `if (kind !== 'ListVal')` checks and friends.

### Step 3 — Argument schema infrastructure (Android)

Mirror Step 2 on the Android side. Use the same schema shape for cross-platform consistency.

### Step 4 — Add missing Android builtins

With schemas in place, add each missing builtin. Each new file declares its schema and behavior; the binder handles arg validation uniformly.

### Step 5 — Reconcile divergences

Apply the Step-1 audit decisions: port behaviors to Android, fix any web cases identified as wrong, update tests.

### Step 6 — Conformance test harness

Shared input corpus (probably under `dsl-conformance/`) with directives + expected outputs. Both platforms parse and evaluate, assert equality. Run in CI on every PR that touches DSL code. Cover:
- Each builtin's basic call (positional + named args, default application).
- Each value type's methods and properties.
- Pattern syntax variations.
- Escape and refresh edge cases.

## Risks / open questions

- **Schema infrastructure is a sizeable refactor** touching every builtin. Schedule it as foundational work, not bundled with a feature PR.
- **Subtle semantic divergence** in date/time handling (timezone, parsing leniency) may only surface during conformance testing. Be prepared to spend time reconciling.
- **Web may be wrong somewhere.** Reconciliation may require web behavioral changes. Flag those cases prominently in the audit so they get their own review attention.
- **Conformance test scaffolding** needs a shared parser-level input format and a way to invoke each platform's evaluator from a shared harness. The harness itself is non-trivial — budget for it.

## Test plan

- Each new Android builtin: unit tests matching its web counterpart's existing test set.
- Schema infrastructure: unit tests for coercion (including scalar→list), type errors, default application.
- Conformance: cross-platform shared corpus, runs on both web (vitest) and Android (junit). CI gate.
- Manual: spot-check the `mindl/index.html` examples against Android post-implementation to confirm the docs now hold for both platforms.
