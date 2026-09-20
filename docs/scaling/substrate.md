# Substrate, authority, and data model

## Substrate

TaskBrain runs on **PowerSync + Postgres**, with a **local SQLite working-set cache** on each client.

- **Postgres is the source of truth.** All durable data lives in Postgres, where it can be queried, indexed, computed over, and secured with the full power of a relational database.
- **The client holds a working-set cache in SQLite.** Each device keeps a subset of the workspace resident locally so that interaction is instant and works offline. PowerSync keeps that cache in sync with Postgres.
- **Writes flow through a server-of-record write API.** Clients apply edits optimistically to their local SQLite and enqueue them; PowerSync's upload path delivers them to the write API, which validates them, performs the ordered-tree merge, and commits to Postgres. The authoritative result then syncs back to every device.

The local store is SQLite today. The data-access seam (below) is built so the client store can later be swapped — for example to an embedded Postgres such as PGlite once its mobile build is production-ready — without touching feature code.

## Authority model

There is exactly one authority: **the server of record (Postgres, via the write API).** The client's local database is a cache, never an independent source of truth. On any conflict, the server's merge is authoritative.

This single-authority model is deliberate and foundational. Everything else in the architecture assumes it. It means:

- there is never a two-masters problem to resolve between client and server;
- conflict resolution lives in exactly one place — the server-side merge in the write API;
- residency and placement decisions (which data is cached where, where a calculation runs) are free to change without ever changing *who is right*, because the answer to "who is right" is always the server.

## Data model

- **A line is a record.** Each line of a note is stored as its own row (a `NoteBranch`). A note is not a single document; it is reconstructed from its root and the ordered set of lines beneath it.
- **`branchId` is stable, frozen identity.** Every line has a `branchId` assigned at creation that never changes for the life of the line. All references — parent/child links, cross-note references, and directive dependencies — resolve through `branchId`. Because identity never moves, references never break under reordering, caching, migration, or merge.
- **Order is a separate, mutable attribute.** The order of a line among its siblings is carried by an order key on the line's own record, independent of its identity. See [order-key-scheme.md](order-key-scheme.md).
- **A note is reconstructed from its lines.** A note is its root line plus the transitive, ordered set of contained lines. Materialized query results and other derived state are caches over this line set, re-derivable at any time.

## What Postgres gives the data model directly

Several capabilities that are expensive or impossible to express against a document store are ordinary SQL here, and the design uses them rather than reimplementing them:

- **Computed predicates and sort keys** — Postgres generated columns and expression indexes.
- **Cross-note and collection-wide queries** — SQL joins and recursive CTEs.
- **Text and substring search** — Postgres full-text search and `pg_trgm`.
- **Sharing and authorization** — row-level security keyed on membership (below).

## Sharing and authorization

Access is governed by **membership recorded on the note root** and enforced with **Postgres row-level security**. A line inherits its audience from its note's root, so a line is visible to a user exactly when that user is a member of the note it belongs to. Changing who can see a note is a change to the root's membership, evaluated by RLS at query time — not a rewrite of every line.

PowerSync **Sync Rules** define, per client, which rows sync down into that client's local cache. They are predicate-defined buckets: a client receives the rows it is a member of and that fall within its working set.

## The data-access seam

All reads and writes go through a **data-access seam** rather than talking to SQLite, PowerSync, or the write API directly. The seam:

- lets the substrate itself change (client store, sync engine) as a localized swap rather than a rewrite;
- lets reads be **windowed / keyset-based** so a large note can be read a slice at a time;
- shapes every view read as a **union of a local overlay and a server baseline** (see [computation-invariants.md](computation-invariants.md) and [hybrid-tiering.md](hybrid-tiering.md)), so server-augmentation of a view slots in later without changing call sites;
- lets a read **fault-fetch** data that is not currently resident.

Building the seam means the residency and tiering engine can be added and tuned later without feature code being aware of where data lives or where computation runs.
