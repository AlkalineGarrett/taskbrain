# Computation invariants

Two properties hold everywhere in the system. Together they turn the hardest question in the architecture — *where does a computation run?* — into a question that can only ever affect performance, never correctness.

## Invariant A — everything is functional offline, including server-computed views

Every view is live offline for the user's own changes, including views whose heavy computation normally runs on the server.

The client always evaluates a view's predicate over its resident data — which includes anything the user edits while offline — and shows those matches overlaid on the last baseline the server computed. So if the user goes offline and adds a line that matches a view's condition, it appears in that view immediately, computed locally. On reconnect, the new line is pushed to the server, the server recomputes the authoritative view across all users, and the client pulls in any newly-matching rows that others added while it was away.

The consequence is a rule: **no view is ever purely server-side.** A view is always the **union of two contributions**, deduplicated by `branchId`:

- the **local overlay** — matches the client computes over its resident data (the user's live and offline edits), and
- the **server baseline** — the last result the server computed (other users' matches and matches over data the client does not have resident).

"Overflow to the server" means the server contributes the rows the client doesn't hold; the client always contributes the local matches; the view is their union.

**The offline contract, stated precisely:**

- **Live offline:** all of the user's own edits, and every view's response to them — including server-augmented views.
- **Stale until reconnect:** other people's concurrent changes to server-augmented views.
- **Approximate until reconnect:** aggregates that are not decomposable. Filter and set views union cleanly. Decomposable, associative aggregates (sum, count, min, max) compose as `server_baseline ⊕ local_delta` and stay exact offline. Non-decomposable aggregates (median, distinct-count, top-N) can only be approximated over `server_baseline ∪ local` and become exact again on reconnect. Where it matters, surface an "approximate until reconnect" hint.

Everything reconciles deterministically on reconnect, with no user-visible conflict beyond the line-level merge.

## Invariant B — computation is deterministic

Every computation is a **pure function of its explicit inputs**. In particular, **time enters as an explicit tick**, never read from an ambient clock, and randomness enters as an explicit input. The same inputs produce the same result wherever the computation runs.

This is what makes Invariant A consistent, and it pays off four more ways:

- **Reconciliation is a set-merge, not a value-merge.** Because client and server evaluate the same predicate deterministically, they always agree about *what* matches. Reconciling the local overlay with the server baseline is therefore a merge of *which rows each side had seen* — never a conflict over computed judgments.
- **Accidental double-computation is harmless.** Computations are idempotent, so the tiering never has to guarantee "compute exactly once, in exactly one place."
- **Intentional redundant computation is a tool.** A value can be computed optimistically on the client and authoritatively on the server and allowed to converge; a computation can be replicated or sharded across nodes for scale.
- **Any result can be content-addressed.** A result can be cached by a hash of its inputs and re-derived anywhere, with precise invalidation when an input changes. This is the materialization layer for both client-side results and server baselines.

**Requirement this imposes on Mindl:** the language must stay free of ambient nondeterminism. Anything time-varying (`now`) or random is passed in as an explicit input; values that would otherwise be unstable are pinned. Every construct admitted into the language must honor determinism, and every aggregate must declare whether it is decomposable (which determines its offline fidelity under Invariant A). Keep the language surface minimal and widen it only additively.

## The placement law

Put the two invariants together:

- the client always computes over what it has resident — live, offline, instant;
- the server computes over the whole dataset — complete, authoritative;
- determinism guarantees the two agree wherever they overlap;
- any view is their union, reconciled on reconnect.

Therefore **placement — client vs server, computed once vs computed redundantly — is a performance decision, never a correctness one.** Placing or duplicating a computation differently can only make it slower or faster, never wrong. This is what makes the tiering engine ([hybrid-tiering.md](hybrid-tiering.md)) safe to build and tune incrementally: a bad placement costs latency, never correctness.

## Enforcing determinism

Because client and server must agree, determinism is asserted, not hoped for:

- a **property test** that the same inputs produce the same result in both the client and the server evaluators;
- a **lint/guard** in Mindl against ambient nondeterminism — a directive that reads the wall clock or a random source is rejected.

This catches the one class of bug that would silently break both invariants.
