# TaskBrain

TaskBrain is a cross-platform task management app designed to be particularly helpful for people with ADHD. Notes are more than text — they can contain executable directives, scheduled actions, alarms, and inline views of other notes, all powered by a custom DSL called **Mindl**.

Both clients share a Firebase backend (Firestore, Auth) and stay in sync in real time.

## Screenshots

| Android | Web |
|---------|-----|
| ![Android app](taskbrain-android-screenshot.jpg) | ![Web app](taskbrain-webapp-screenshot.png) |

## Architecture

- **Android** (Kotlin, Jetpack Compose) — primary app in `app/`
- **Web** (TypeScript, React) — in `web/`
- **Backend** — Firebase Firestore with real-time listeners, Google Auth

Android uses ViewModels; web uses React hooks and a reactive NoteStore. Both use repositories backed by Firestore. Note sync listens to a per-user change signal and fetches changed documents using a persisted watermark; smaller collections still use direct snapshot listeners. See [sync architecture](docs/live-cross-platform-sync.md).

## Key Features

### Note Editor

- Bullet lists (`*` renders as `•`), checkboxes (`[]` / `[x]`), and tab-based indentation for nesting
- Multi-line gutter selection with drag support
- Undo/redo with intelligent grouping (consecutive typing, structural edits, command operations)
- Move lines up/down preserving logical blocks
- Hide/show completed items per note
- Up to 5 open tabs for quick navigation between notes

### Mindl Directive Language

Notes can contain inline directives in `{...}` braces. Results are evaluated on load/save and refreshed when dependencies change; button actions run on click. Mindl is a mobile-first DSL supporting variables, lambdas, and function composition.

**Directive types:**

| Type | Example | Description |
|------|---------|-------------|
| Computed | `{date}`, `{find(path: "journal/today")}` | Evaluate and display results inline |
| View | `{view(find(path: "journal/today"))}` | Inline content from other notes with live editing |
| Button | `{button("Add date", {.append date})}` | Interactive clickable actions |
| Schedule | `{schedule(daily_at("09:00"), {.append date})}` | Android executes scheduled actions; web evaluates the schedule value only |
| Control | `if`, `later`, `run` | Conditional logic and deferred execution |

Both clients cache directive results and track dependencies in memory. Android also persists selected display results in Firestore; web has no Firestore L2 cache.

### Alarms and Scheduling

Device delivery and scheduled directive execution are Android features; web has no background runner.

- Upcoming alarms list plus three configurable delivery stages: notification, lock-screen/full-screen urgency, and audible alarm with snooze
- Recurring alarms with fixed (calendar-anchored) or relative (completion-anchored) recurrence
- Missed-schedule detection with auto-execute (within 15 min) or manual review

Recurring-task reconciliation and completion/cancellation audit stamps are also implemented on both clients, with integration verification still pending. Deferral rendering, the unified alarm driver, and server scheduling remain planned; see the [implementation roadmap](docs/unified-schedule-roadmap.md).

### Search

- Full-text search across all notes (name and content)
- Client-side with 300ms debounce — no additional Firestore queries during search
- Results show context snippets with match highlighting, sorted by recent access

## Data Model

Notes are reconstructed from trees of `NoteBranch` documents. Each line, including an empty line, has a real branch ID from creation; `containedNotes` stores the ordered IDs of direct children. The user-facing `Note` contains joined text and structured lines. See [type vocabulary](docs/note-types.md).

- Soft deletion (`state = "deleted"`)
- Stable line identity tracked across edits for preserving alarm and directive associations
- Path-based addressing for DSL lookups (`find(path: "journal/2026-01-25")`)

See `docs/schema.md` for the full Firestore schema.

## Building

### Android

Use JDK 21 (see [Android build guidance](app/CLAUDE.md)). Release builds currently use debug signing; see [release checklist](TODO_RELEASE.md).

```bash
./gradlew assembleDebug        # Debug APK
./gradlew assembleRelease      # Release APK
./gradlew test                 # Unit tests
scripts/test-env-up.sh --with-avd
./gradlew connectedDebugAndroidTest -PuseFirebaseEmulator=true # Emulator instrumentation tests
```

### Web

```bash
cd web
npm install
npm run dev                    # Development server
npm run build                  # Production build
```

## Tech Stack

| | Android | Web |
|---|---------|-----|
| Language | Kotlin (version catalog: `gradle/libs.versions.toml`) | TypeScript |
| UI | Jetpack Compose, Material 3 | React |
| Auth | Google Sign-In (Credential Manager) | Google Sign-In |
| Database | Firebase Firestore | Firebase Firestore |
| AI | Firebase AI / Gemini prototype; command disabled in both build types | No AI integration |
