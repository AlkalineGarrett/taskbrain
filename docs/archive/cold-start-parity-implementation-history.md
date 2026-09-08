# Cold-start parity implementation record

A round of cold-start / view-directive load tuning landed on both platforms where it applied, and web-only where the mechanism has no Android analog. Ported to **both**: view directives / editor loads complete off the cache hydrate rather than the network pull (`DeltaPullEngine.hydrateFromCache` calls `markLoaded`); and healed notes (dangling child ref → `getNote().lines == null`) are served from the in-memory tree via `NoteStore.reconstructLinesFromCache` instead of a Firestore round-trip in `loadNoteFullyAwait`.
