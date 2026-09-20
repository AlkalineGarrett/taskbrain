# Scaling architecture

This directory defines how TaskBrain stays **low-latency at any scale** — how it keeps every interaction instant as workspaces grow in note size, view count, and audience, across the full vertical rollout, buildable by a small team.

The design rests on one goal and two invariants. The goal is that when any line changes, the work to refresh the views and clients that depend on it stays bounded and small — never proportional to note size, view count, or audience. The invariants (offline-everywhere and deterministic computation) are what make that goal achievable without a class of correctness bugs.

## Reading order

1. **[substrate.md](substrate.md)** — the storage and sync substrate, the authority model, the data model, and the data-access seam everything else is built behind.
2. **[computation-invariants.md](computation-invariants.md)** — the two invariants (offline-everywhere, deterministic computation) and the placement law they produce.
3. **[hybrid-tiering.md](hybrid-tiering.md)** — how notes and calculations are placed across client and server to be fast on both the per-operation and at-scale latency axes.
4. **[order-key-scheme.md](order-key-scheme.md)** — how line order is represented and maintained.
5. **[build-phases.md](build-phases.md)** — the sequence in which this is built: the foundation now, the working-set engine later.
