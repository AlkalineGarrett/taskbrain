# Test health audit — 2026-09-08

This is a point-in-time audit, not a current test inventory. It combines execution results with a review of runner configuration, shared helpers, and representative editor, save, sync, DSL, and Android tests. No application behavior was changed.

## Executed checks

| Check | Result |
| --- | --- |
| Web Vitest, baseline with V8 coverage | 2,337 passed; 2 known-divergence cases skipped |
| Web randomized order, seed `9082026`, before repairs | 1 failed; 2,336 passed; 2 skipped |
| Web randomized order with coverage, same seed, after repairs | 2,337 passed; 2 skipped; 151 files; 14.21 seconds |
| Android `:app:testDebugUnitTest` | 3,390 passed; 169 XML suites; no skipped tests |
| Android `:app:slowTest`, before repairs | 1 failed before reaching its assertions |
| Android `:app:slowTest`, after repairs | 2 passed |
| Chromium Playwright, before repairs | 15 passed; 2 failed |
| Chromium Playwright, after repairs | 17 passed; 14.7 seconds |
| Web TypeScript check and production build | Passed; bundle-size/dynamic-import warnings remain |
| Patch whitespace check | Passed |

Android instrumentation was reviewed but not run. Android coverage was initially unavailable; the follow-up below records the tooling added and the measured JVM coverage. Browser execution is separate from the unit coverage numbers below. One shuffled seed and a browser rerun are not a measured flake rate or a mutation score.

## Measured web unit coverage

V8 includes all `src/**/*.{ts,tsx}` except tests, the entry point, and the Vite declaration file. Unimported source is included, so this is not merely coverage of files that tests happen to load.

- Lines/statements: **68.64%**
- Functions: **80.77%**
- Branches: **83.77%**

| Area | Line coverage |
| --- | ---: |
| DSL | 89.7% |
| Editor | 81.4% |
| Data | 75.2% |
| Firebase | 47.5% |
| Hooks | 41.9% |
| Components | 24.9% |
| Screens | 14.7% |

Coverage describes execution, not assertion strength. The aggregate branch percentage especially should not be read as 84% coverage of complete user workflows: wholly unexecuted UI modules have very different counter totals from exercised logic.

## Findings, in priority order

### 1. Production Firestore authorization has no dedicated test protection

[firebase.json](../../firebase.json) loads [permissive emulator rules](../../firestore.rules.emulator), not [production rules](../../firestore.rules). The emulator rules allow any signed-in user to access any path. No rules-unit-testing dependency or authorization assertion suite was found.

Consequently, the passing emulator tests do not establish owner isolation or that production permits required note, signal, and line-history operations. Add a separate rules harness loading the production file, with owner/non-owner/anonymous cases and the actual query/write shapes. Keep the functional emulator suite separate so neither harness silently substitutes for the other.

### 2. Browser helpers repair state before asserting user-visible outcomes

[waitForNoteInStoreContaining](../../web/e2e/support.ts) calls `syncNoteStore`, which detaches and reattaches the store. Save and edit flows invoke it before checking the list; delete/cancel flows also explicitly resync. These tests can verify persistence while missing a UI that only becomes current after a store restart.

Keep explicit resets for fixture setup. After user actions, assert the visible outcome without restarting the store, and then separately reload to prove durability. Add two independent browser contexts for remote edits, reconnect/offline recovery, and concurrent structural saves. No such multi-context/offline flow was found in the 13 browser spec files. Recurrence has substantial lower-level tests but no browser recurrence flow was found.

### 3. Some integration tests substitute an obsolete save algorithm

[NoteIdentityLifecycle.test.ts](../../web/src/__tests__/integration/NoteIdentityLifecycle.test.ts) implements `FakeNoteRepository` and `simulateSave`. It reallocates null/`@` identities and runs `matchLinesToIds` over rendered text. The current editor save boundary uses structured lines and `resolveBranchIds`; IDs are allocated before persistence.

The tests exercise some real editor logic, but their fake round trip cannot validate the actual session-to-repository save contract. Replace that simulation with the real save planner/repository boundary, mocking only Firestore transport, or port its unique scenarios into emulator tests. Preserve explicit assertions on IDs, parent relationships, surviving descendants, and undo across a save/reload.

### 4. Default green runs concealed test defects

These were reproduced and repaired during this audit:

- [NoteRepository.test.ts](../../web/src/__tests__/data/NoteRepository.test.ts): the restore test inherited another test's `getDoc` implementation. The first shuffled run failed. Reset mock implementations, restore spies, detach singleton state before each test, and give restore an explicit Firestore root/batch fixture. The ordinary suite had also logged **48 missing `setDoc` mock-export errors** while passing; the mock now supports this write. The final full run contains zero missing-export errors.
- [EditorSaveFlow.spec.ts](../../web/e2e/EditorSaveFlow.spec.ts): its selector used `Add note`; the rendered control is `New note`.
- [CrossEditorDragDropFlow.spec.ts](../../web/e2e/CrossEditorDragDropFlow.spec.ts): its ID assertion read a container including an adjacent count. It now selects the ID span and still asserts exact identity equality.
- [InlineEditIntegrationTest.kt](../../app/src/test/java/org/alkaline/taskbrain/integration/InlineEditIntegrationTest.kt): construction of an unrelated ViewModel dependency initialized Firebase, preventing assertions. The test also expected the session to remain active after success, whereas the current manager closes it before notifying success. Replaced that obsolete scenario with direct manager/persistence-boundary tests: a suspended save retains the session; success closes it before notification; failure retains it and retry succeeds. These tests do not prove visual absence of stale content; that still needs a UI-level assertion.

The repository-wide instruction to repair discovered broken tests was followed. No production code changed, and assertions were not disabled to obtain a pass.

### 5. Important UI/sync paths remain weakly covered

Examples from the unit report: `SignalListener.ts` has 22.22% line coverage; `useEditorInteractions.ts`, `useDirectives.ts`, `useEditorLineMouse.ts`, and `NoteEditorScreen.tsx` have 0%; `useEditorLineKeyboard.ts` has 1.71%. Some behavior is exercised by browser tests, so these numbers are not evidence that those features have no tests at all.

Prioritize signal dispatch/deduplication, local-echo filtering, detach/resubscribe, subscriber failure isolation, and keyboard/pointer wiring through a real rendered editor. Test observable content, focus, selection, and saved structure instead of only callback calls. The existing pure editor and save tests remain useful and should stay fast.

### 6. Test enforcement and determinism need maintenance

- No checked-in CI workflow was found. External CI or branch protection was not inspected. Neither coverage thresholds nor a default coverage script are configured in [web/vite.config.ts](../../web/vite.config.ts)/[package.json](../../web/package.json).
- [Gradle](../../app/build.gradle.kts) excludes the slow category from ordinary runs. The repaired manager tests still use that category. They now use a deferred result rather than real latency and should be promoted into the default suite, with the empty slow-task setup removed or repurposed deliberately.
- Pure logic tests all use jsdom. Split node-only data/DSL/editor suites from DOM/hook suites if runner overhead becomes a problem; the full web run already completes in roughly 14 seconds, so this is lower priority than correctness gaps.
- [OnceExprTest.kt](../../app/src/test/java/org/alkaline/taskbrain/dsl/language/OnceExprTest.kt) sleeps 10ms to try to distinguish two wall-clock datetime values. A controlled clock with deliberately distinct values would make the cache assertion more decisive. Bootstrap tests also contain 1.1-second sleeps; inject/control time instead of depending on wall-clock thresholds.
- Treat unexpected console warnings/errors as test failures, while explicitly asserting expected error-path logs. The missing-export incident demonstrates why logging alone is insufficient.

## Tests worth preserving

The strongest reviewed coverage targets consequential invariants: stable line IDs, split/merge/move behavior, structured parent relationships, save planning, retained descendants, cut/reclaim, undo, recurrence timelines, and shared DSL conformance. The conformance runners use the same corpus and reject an empty corpus. Browser tests generally use accessible roles, polling assertions, isolated browser contexts, and retained failure traces. Android provides emulator-only guards and a repeat-capable instrumentation wrapper.

## Suggested next sequence

1. Add production-rules tests and browser flows without post-action store resets.
2. Replace the obsolete fake save integration and add signal-listener boundary tests.
3. Promote the repaired manager tests into default verification; run web tests, type checking, Android unit tests, and browser smoke tests automatically.
4. Establish coverage baselines per high-risk area and prevent regression; avoid chasing a single global percentage.
5. Add controlled-clock checks and periodic shuffled runs; measure repeat failures before labeling the suite reliable or flaky.

## Android coverage follow-up

Added JaCoCo 0.8.14 and `./gradlew :app:unitTestCoverage`. The task runs and combines `testDebugUnitTest` and `slowTest`, using AGP's project-scoped class artifacts rather than hard-coded intermediate paths. It includes untested production classes and excludes only generated resources, bindings, and BuildConfig. No coverage threshold is imposed by this change.

The instrumented run passed **3,390 default tests and 2 separately categorized tests**, with no failures or skips. HTML, XML, and CSV reports are generated under `app/build/reports/jacoco/unitTestCoverage/`.

| Metric | Covered / total | Coverage |
| --- | ---: | ---: |
| Lines | 10,090 / 25,485 | 39.59% |
| Branches | 5,556 / 14,434 | 38.49% |
| Methods | 2,583 / 5,836 | 44.26% |
| Instructions | 69,366 / 197,628 | 35.10% |

| Android area | Line coverage |
| --- | ---: |
| DSL | 62.35% |
| Data | 59.37% |
| Services | 38.11% |
| Current-note UI/editor package | 30.79% |
| Alarm-list UI | 1.51% |
| Note-list UI | 0% |
| Receivers | 0% |

The current-note package includes Compose UI, unlike the separate web editor directory, so the area percentages are not directly comparable. JaCoCo and V8 also use different instrumentation and filtering rules.

Verified that `MainActivity` (91 lines) and `CurrentNoteViewModel` (425 lines) appear with zero covered lines, and that the report includes 536 classes with zero instruction coverage. These gaps therefore remain in the denominator. Kotlin compiler-generated classes with no reportable instructions can also appear in the XML without class counters.

This measurement covers JVM tests only. It does not measure Compose instrumentation, real Android service/receiver behavior, or on-device alarm delivery. The main recommendation remains to test the UI, lifecycle, and persistence boundaries, rather than inflate the aggregate percentage by excluding them.

Tooling references: [Gradle JaCoCo plugin](https://docs.gradle.org/current/userguide/jacoco_plugin.html), [AGP 9.1 scoped artifacts API](https://developer.android.com/reference/tools/gradle-api/9.1/com/android/build/api/variant/ScopedArtifactsOperation), and [JaCoCo releases](https://github.com/jacoco/jacoco/releases).

## Logic-coverage follow-up

Added 36 tests: 27 Android and 9 web. Production logic and coverage exclusions are unchanged.

- **Signal delivery on both platforms:** independent channels, timestamp/nanosecond equality, local-write echoes versus server confirmation, cached delivery, absent/removed signals, non-retroactive subscriptions, unsubscribe/sign-out resets, listener errors, and subscriber failure/reentrancy. Firestore delivery is mocked; dispatch and lifecycle logic are real.
- **Alarm configuration state:** independent instance/template values and propagation choices, editing restrictions for completed/cancelled alarms, and save routing for instances, templates, new recurrences, disabled recurrence, and absent optional callbacks. Tests exercise the state holder without rendering Compose.
- **Alarm operations:** pending deletion through an explicitly suspended write, failed deletion, scheduling versus persistence errors, missing templates, preservation of recurrence identity/progress/status, ordered template/instance updates, failure short-circuiting, direct/embedded alarm loading, missing instances, and read failures. Repository and scheduling boundaries are mocked; the manager and instance-selection logic are real.

| Scope | Before line coverage | After line coverage |
| --- | ---: | ---: |
| Android overall | 39.59% | 40.58% |
| Android SignalListener source | 5.45% | 100% |
| Android AlarmConfigState class (excludes the separate Compose factory) | 0% | 93.10% |
| Android NoteAlarmManager source | 0% | 56.30% |
| Web overall | 68.64% | 68.97% |
| Web SignalListener | 22.22% | 100% |

Android branch coverage increased from 38.49% to 39.28%; its denominator is unchanged. Android now covers 10,341 of 25,485 production lines, an increase of 251. Web SignalListener has 100% reported branch coverage as well as line coverage. The Android AlarmConfigState source file also contains the unrendered Compose factory; its whole-file line coverage is 54.46%, distinct from the tested state-holder class.

Final validation: Android default suite **3,417 passed**, separate category **2 passed**; web shuffled suite (seed `9082026`) **2,346 passed, 2 known-divergence cases skipped**; web typecheck/build and diff whitespace checks passed. Android and web coverage were regenerated from the complete suites. Device/browser presentation tests were not rerun for these test-only additions.
