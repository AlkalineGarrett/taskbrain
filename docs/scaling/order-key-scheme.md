# Order-key scheme

Line order is represented by an **order key** stored on each line's own record. The order key is a sort attribute; it is distinct from the line's identity (`branchId`, see [substrate.md](substrate.md)).

## The scheme

- **String fractional index.** Each line carries a variable-length string key chosen to sort lexicographically between its neighbours. A key can always be generated between any two existing keys, so inserting a line means writing one key — never renumbering others. Because each line's key is independent of the others', concurrent inserts by different clients pick independent keys and merge without conflict.
- **Per-sibling keys, composed into a materialized path.** A line's order key orders it among its siblings. Its position in the note's flattened depth-first order is the concatenation of its ancestors' per-sibling keys, stored as a single sortable **materialized path**. This gives keyset-windowed reads over the flattened outline (fetch a slice with `WHERE path > cursor ORDER BY path LIMIT k`) while keeping ordinary inserts and moves local.
- **Client-id tiebreak.** Two clients can independently generate the same key in the same gap. Each key is paired with a stable tiebreak (client id, and a logical timestamp where needed) so the merged order is total and deterministic.
- **Block-aware inserts.** Pasting or moving a multi-line block assigns the whole block a contiguous key range in one operation, and the tiebreak keeps the block together, so a block stays contiguous even when another client inserts into the same gap concurrently.
- **Background rebalancing.** Repeated insertion into the same spot lengthens keys over time. When a key's length crosses a threshold, the affected keys are re-spread in the background, per node. Rebalancing is rare and touches a bounded set of rows.

## Identity and order are separate

`branchId` is frozen identity; the order key is a mutable sort attribute. **Nothing in the system references an order key** — it is only ever read by the sort. All references (parent/child links, cross-note references, directive dependencies) resolve through `branchId`, which never moves. Consequently:

- reordering a line, moving a subtree, or rebalancing keys **never invalidates any reference** — every reference still resolves to the same `branchId`;
- the only cost of rebalancing is rewriting the order/path column of the affected rows, which is bounded and done in the background: rebalancing per-sibling keys touches only those siblings; rebalancing an ancestor's key rewrites the materialized path of its descendants (bounded by the subtree).

**The rule that keeps this true:** reference a line only by `branchId`, never by position. There is no "the line at position *N*" or "the third child" anywhere in the data model or the language.

## Ordering under merge

Because order lives on each line as a self-describing key, ordering a node's children is "select the rows whose parent is this node, `ORDER BY (orderKey, tiebreak)`." Merging concurrent edits to order reduces to:

- **concurrent inserts** → independent keys, both rows survive, sorted by key;
- **concurrent reorders or moves** → last-write-wins on the line's order-key field.

There is no array to reconcile. This is a per-field merge over the line rows, consistent with the server-of-record write path and with the determinism invariant.
