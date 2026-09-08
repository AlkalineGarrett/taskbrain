# Android app

Kotlin / Jetpack Compose. Source under `app/src/main/`, unit tests under `app/src/test/`, instrumentation tests under `app/src/androidTest/`.

## JDK: build/test with JDK 21, not 17

Running the Android unit tests (`./gradlew :app:testDebugUnitTest`) requires **JDK 21**. Set it explicitly if your default is older:

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew :app:testDebugUnitTest
```

**Why:** with `compileSdk = 36` (AGP 9.1.0, Gradle 9.3.1), `android.jar` exposes `List.removeLast()` / `removeFirst()` from Java 21's `SequencedCollection`, so Kotlin binds those calls (e.g. `NoteRepository.kt`'s `stack.removeLast()`) to the Java methods. On a JDK-17 test runtime those methods don't exist → `NoSuchMethodError` in ~12 `NoteRepositoryTest` cases before any test logic runs. JDK 21 (matches Android Studio's bundled JBR) has them. Do **not** downgrade to JDK 17 for this repo. Web tests (`npx vitest`) are unaffected.

## Build commands

Run from the repo root:

```bash
./gradlew assembleDebug        # Build debug APK
./gradlew assembleRelease      # Build release APK
./gradlew installDebug         # Install on the connected device
./gradlew test                 # Unit tests
./gradlew connectedDebugAndroidTest -PuseFirebaseEmulator=true # Requires AVD + Firebase emulators
./gradlew clean
```

Single test class:
```bash
./gradlew :app:testDebugUnitTest --tests "org.alkaline.taskbrain.data.NoteRepositoryTest"
./gradlew connectedDebugAndroidTest -PuseFirebaseEmulator=true -Pandroid.testInstrumentationRunnerArguments.class=org.alkaline.taskbrain.UndeleteSkipsEarlierBatchFlowTest
```

## Unit-test coverage

```bash
./gradlew :app:unitTestCoverage
```

Runs both `testDebugUnitTest` and `slowTest` with JaCoCo, then combines their execution data. Requires JDK 21; no emulator is needed. Reports are under `app/build/reports/jacoco/unitTestCoverage/`: `html/index.html` for browsing, `coverage.xml` for tooling, and `coverage.csv` for analysis.

The report includes all debug production classes, even those never loaded by tests. Only generated resource, binding, and BuildConfig classes are excluded; UI, services, repositories, and nested Kotlin classes remain included. These are JVM unit-test coverage numbers, not device/instrumentation coverage. Ordinary test commands also collect execution data, but only `unitTestCoverage` generates the combined report.

## Running against the Firebase emulator

Bring up the shared environment first (see top-level `CLAUDE.md` — use `scripts/test-env-up.sh --with-avd`). Then point the gradle tasks at it:

```bash
./gradlew connectedAndroidTest -PuseFirebaseEmulator=true   # Run instrumentation against emulator
./gradlew installDebug -PuseFirebaseEmulator=true           # Install app pointed at emulator
```

`-PuseFirebaseEmulator=true` flips a `BuildConfig.USE_FIREBASE_EMULATOR` field; `TaskBrainApplication.onCreate` reads it to wire `useEmulator(...)` on Firestore + Auth and kick off `signInAnonymously()`. Smoke tests self-skip when the flag is off.

## Dependencies

Versions managed in `gradle/libs.versions.toml`. Key stack: Kotlin 2.1.0, Compose, Material 3, Firebase (Auth, Firestore, AI), Google Sign-In with Credential Manager.

## Testing stack

JUnit 4 + MockK for unit tests (`app/src/test/`). Compose UI test framework + emulator-backed instrumentation tests under `app/src/androidTest/`. Helpers in `EmulatorTestSupport.kt` (`requireEmulatorAndSignIn`, `seedMultiLineNote`, `descendantsByState`).

## Release

See `TODO_RELEASE.md` for signing configuration. Requires environment variables: `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`.
