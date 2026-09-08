# Sync Incident History

### Past mistakes worth not repeating

- **2026-05-11 — band-aid timeout on `UserDocSignal.bump`.** The bump was originally implemented as `suspend` + awaited from `commitInBatches`. Unit tests that mocked Firestore returned `Task`s that never completed, freezing 18 tests and stalling the whole Android suite for 18+ minutes. The first fix was a `withTimeoutOrNull(5_000)` cap on the suspension — a band-aid that left the save blocked on the signal write for up to 5 seconds in production for no good reason. The architectural fix was to make the bump truly fire-and-forget (own scope, callers don't await). General rule: a "best-effort" sibling write to a successful operation must never block that operation's call site. If you find yourself reaching for a timeout to make a sibling write "tolerable," ask whether it should be running on the call site's coroutine at all.
