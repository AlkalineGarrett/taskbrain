# Verification strategy

Verify each behavior once, at the cheapest layer that can check it. Do not write long per-scenario manual checklists: they re-verify logic that tests cover, and repeat on every change. Bugs that only appear in combinations of features are found in normal use.

## Layers

1. **Unit tests, both platforms** — logic: ordering, parsing, save-time transforms (stamps, recurrence advance/reversal), cascades, move targets, settings resolution. Generate expected values by running the real code path (e.g. `EditorController.prepareForSave`), not by hand, and have the developer review the expected values once: a test generated from the code also pins its bugs.
2. **One end-to-end test per UI wiring path** — Playwright (`web/e2e/`) and instrumented tests (`app/src/androidTest/`, run via `scripts/instr-test.sh`). One test per path from a control to its effect (a toggle writes a setting, an action stages a save-time change), not one per scenario.
3. **Coverage as a gap finder** — run v8 coverage (Vitest + Playwright) and jacoco (unit + instrumented) over the change's diff. Changed UI code that no test executes is the manual list. Coverage shows what ran, not what was asserted; it never counts as verification by itself.
4. **Manual, once** — purely visual results (dimming, color, icon placement, alignment) and gesture/IME feel. Verify once when the feature lands.

Manual visual checks are not re-run. A later change to shared CSS or a shared hook can break them without touching their files; that is accepted and found in use.

## Future option: on-demand visual diff (not built)

For a change that can affect display but is not meant to (a refactor, a shared-style or shared-hook change), compare screenshots of the same scripted states before and after the change, then discard both. No baselines are maintained between changes.

- It detects difference, not correctness: an empty diff verifies a refactor; an intended change still needs its diff reviewed.
- It does not apply to new features: there is no "before". It can still guard existing display while building new features if the scenarios use notes that contain none of the new features.
- Shape (web): `scripts/visual-diff.sh <base-ref>` runs a Playwright capture suite against a git worktree of the base ref and against the working tree, each on a throwaway port (never a fixed `.home` port), and writes side-by-side diffs. Playwright's screenshot comparison can diff against the base run as a throwaway baseline.
- Determinism requirements: identical seeded Firestore emulator data, a frozen clock (`page.clock`), fixed viewport, transitions/animations disabled, fonts loaded, both runs on the same machine.
- Android is harder (emulator screencaps are slow and flaky; JVM screenshot tests such as Roborazzi are new infrastructure). Start with web only.
