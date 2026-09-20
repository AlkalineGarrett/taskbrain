# Build phases

The architecture is built **foundation first, engine later**. The pervasive, hard-to-change pieces — the substrate, the authority model, the data-access seam, the identity and order-key schemes, and the determinism invariant — go in up front, while the working-set/tiering engine is deferred behind the seam until a workload needs it. The phases are triggered by conditions (workspace size, the next vertical's needs), not by a calendar.

## Phase 0 — Foundation

The goal of Phase 0 is that the system behaves exactly as a whole-workspace local mirror does — everything resident, everything instant — while every seam needed for later tiering is already in place, so that adding the engine later touches no feature code.

- **Migrate the workspace to PowerSync + Postgres** with the local SQLite cache. This is a one-time migration script.
- **Build the data-access seam** — all reads and writes go through it; reads are windowable and may fault-fetch; view reads are shaped as a local-overlay ⊕ server-baseline union (the baseline is simply the full local result at this stage).
- **Build the server-of-record write API**, housing the line-level and ordered-tree merge.
- **Introduce placement / `home` identifiers** on notes and calculations, with everything set to client-home and fully resident for now.
- **Adopt the order-key scheme** ([order-key-scheme.md](order-key-scheme.md)) as part of the migration, while the data is small and re-keying is trivial.
- **Thread time as an explicit input** through evaluation (no ambient clock reads), so the determinism invariant holds from day one.
- **Decide the client framework** via a short editor-performance spike — a heavy reactive outliner view over tens of thousands of rows on the candidate stack.
- **Dogfood** the real workspace plus a synthetic workspace one to two orders of magnitude larger, including a concurrent-edit test (multiple clients inserting, moving, and pasting in the same note while offline, then reconnecting) to validate the merge and the order-key scheme.

## Phase 1 — Sharing and server-side compute

- **Sharing:** membership on the note root, enforced with row-level security and PowerSync Sync Rules, plus signal fan-out to the users a note is shared with. Built once so it scales from small (family-sized) sharing up to team-sized sharing without a rewrite.
- **Server-side scheduled compute:** a scheduling service / reconciler that materializes time-driven consequences when no client is running. Because computation is deterministic and time is an explicit tick, the reconciler is the server advancing the same function the client runs, and it is safe for both to advance the same occurrence.

## Phase 2 — Bound whole-workspace cost

This phase removes the requirement that a client hold and hydrate the whole workspace.

- **The working-set computer** ([hybrid-tiering.md](hybrid-tiering.md)) — the directive-graph closure that drives residency on the client and view maintenance on the server. It feeds PowerSync a per-client bucket-membership set so each client syncs only its working set.
- **Server-side view execution** for the cold and wide tail, and **cross-tier federation** for views whose inputs straddle both tiers.
- **The bounded-local save planner**, so a save is scoped to the edited tree rather than scanning the whole workspace.
- **Trigger:** the workspace approaches the per-client comfort limit for full sync, or the first vertical arrives that needs cross-note views over data larger than a client should hold.

## Phase 3 — Broadcast and realtime at scale

- **Read-only snapshots served from a CDN** for public or broadcast audiences, rather than live listeners per reader.
- **Direct-stream handling** for notes under heavy simultaneous collaborative editing.
