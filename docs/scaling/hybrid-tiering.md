# Hybrid tiering

Latency has two axes, and a design must be fast on both:

- **per-operation latency** — how long a single local edit or view refresh takes;
- **at-scale latency** — how the workspace behaves as its data, view count, and audience grow.

A pure server-first design pays a network tax on every operation. A pure load-everything-local design is instant per-operation but degrades as the workspace grows, because it must hold and hydrate the whole thing. TaskBrain is fast on both by **placing each note and each calculation on the cheaper tier and migrating placement as costs change**: the hot, narrow, private working set lives and computes on the client (instant, and offline); the cold, wide, large, or broadly-shared tail lives and computes on the server (no whole-workspace cost, no per-operation chatter).

Because the server is the single authority (see [substrate.md](substrate.md)) and computation is deterministic (see [computation-invariants.md](computation-invariants.md)), placement changes what is *fast*, never what is *correct*. The engine described here is therefore free to use heuristics and to be tuned over time.

## Residency — which data is local

Residency is defined by a function of time, `R(t)`: the set of lines held in local SQLite at time *t*. Everything else lives in Postgres and is fetched on demand through the data-access seam. `R(t)` has two parts:

- **Required floor** (correctness): the trees the user is editing, plus the input closure of every view that is being computed locally. Anything in the floor must be resident; anything not needed locally is either fault-fetched on access or has its view pushed to the server.
- **Warm cache** (performance): additional lines kept resident up to a budget to keep interaction instant — recently-touched trees, explicitly pinned trees, and prefetched trees (including content pre-downloaded before going offline). This is a caching problem over the dependency graph: the units are tree- and view-linked, so the must-keep set is a graph closure, not a flat LRU.

The residency policy is tunable behind the seam. Its objective is **user-perceived latency**: keep hot-path operations local, push to the server only what would not add hot-path latency, and prefetch to avoid page-fault stalls. It uses hysteresis so that a tree near a threshold does not thrash between resident and evicted. Offline coverage is the working set — what is resident — and that is stated honestly to the user.

## Placement — where a calculation runs

- **Per note:** private, small, recently-touched notes are client-resident; shared, large, cold notes are server-resident. Migration between the two is a discrete promote/demote on a threshold crossing, guarded by hysteresis, not a continuous adjustment.
- **Per calculation:** a calculation whose input closure is narrow and over resident notes runs on the client — local and offline. A calculation with a wide closure, cold or large inputs, or a broadcast audience is computed and materialized on the server. This is computation pushdown: a cost-based choice of execution site by *input location × closure width × update frequency*.

**The directional constraint that couples them:** a server-computed calculation can only depend on server-resident inputs, so promoting a calculation to the server can require promoting its input notes with it (closure promotion). A client-computed calculation, conversely, can freely consume server-materialized values that sync down. Note homes and calculation placement are therefore co-optimized — the planner cannot choose each in isolation — and the tiered dependency graph obeys one rule: data flows client→server only by promoting inputs, while server results flow down to clients for free.

## Cross-tier federation

A calculation whose inputs straddle client-resident and server-resident notes runs partly in each place and **merges the local and server results**. This is the general case behind Invariant A's "a view is the union of a local overlay and a server baseline": the client contributes matches over its resident inputs, the server contributes the rest, and the two are unioned (deduped by `branchId`) or, for aggregates, composed by the aggregate's combine rule.

## The working-set computer

Residency and placement are driven by the same computation: the **directive-graph closure**. Given the set of open views and edited trees, the closure is the transitive set of inputs they read. That closure:

- on the **client**, defines the required floor of `R(t)` — what must be resident to compute those views locally;
- on the **server**, defines the subscription — which rows, when they change, require the server to recompute a client's baseline and push it.

It is the same closure computation in both places. Building it once yields both residency and server-side view maintenance.

## View reads

Every view read returns the **union of the local overlay and the cached server baseline**, deduplicated by `branchId`. When a view's matching set is small enough to sync and hold, it is delivered as a PowerSync bucket and computed fully locally. When the matching set is too large to sync, or the condition is not indexable, the server contributes through a query endpoint that streams a windowed result instead of a synced bucket. Either way the local overlay is present, so the view stays live offline for the user's own edits.

## The save path

Saving an edit needs only the **edited tree**, not the whole workspace. The save planner scopes its work — computing the merge and the write set — to the tree being changed, using an incremental `id → descendantIds` index maintained as edits happen. A save is therefore bounded by the size of the edited tree, stays fast, and works offline regardless of how much of the workspace is resident.
