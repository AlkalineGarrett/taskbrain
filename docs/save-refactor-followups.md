# Save follow-ups

Pending save-path concerns. Prioritize correctness and user-visible behavior; profile before optimizing in-memory lookups. Scaling concerns also live in [scaling risks](scaling-risks.md).

## Concurrent changes

- A concurrent cross-note reparent and save of the original parent can leave parent pointers and children lists inconsistent under document-level last-write-wins. Verify the conflicting-move scenario before choosing a merge change.
- Multi-note saves do not expose the single-note path's extra-operations builder. Thread it through if an embedded save needs an atomic alarm write.

## Parked cuts

- The in-memory reclaim buffer does not survive a page reload. Parked `cut-delete` documents can be recovered manually on web but do not automatically rejoin a future paste.
- Exact-content reclaim is ambiguous when multiple parked lines have identical text.
- The post-paste reclaim scan walks the document; passing the insertion range would bound it by pasted content.
- Indefinitely parked cuts have no purge UI. Cleanup must be explicit, not timeout-based.
- Restoring a parked cut whose parent is deleted can leave an orphan requiring further recovery.

## Maintenance

- Keep model field comments aligned with [schema](schema.md).
- Run Vitest from `web/` or with `npm --prefix web run test` so aliases/configuration resolve correctly.
- Reset mocked singleton state after each test class. Audit shared caches and session managers for test isolation.
