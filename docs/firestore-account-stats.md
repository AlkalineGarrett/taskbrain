# Account Firestore statistics

Admin → **Account Firestore data** → **Calculate** scans saved documents for the signed-in account on web and Android. It displays the document count, estimated document data size (binary units and exact bytes), and measurement time. It does not write any data.

Size follows [Firestore's storage-size formula](https://firebase.google.com/docs/firestore/storage-size): UTF-8 strings, document paths, fields, nested maps and document overhead. It excludes indexes, backups and point-in-time recovery storage. It is not a billed-storage measurement. Reads use the server, reject pending local writes, and fail visibly rather than display partial totals. The scan is paginated, but is not an atomic snapshot; concurrent edits can affect the result.

Each calculation reads every matching document. It also reads each owned branch's directive-results collection to include caches without a `userId` field, so empty-collection reads and duplicate reads contribute to the cost. Every request is recorded under `accountStats.document` or `accountStats.scan` in the usage report, including empty query minimums. There is no automatic polling or scan on opening Admin. Required collection-group queries run before the per-branch sweep so permission/index failures surface early. The sweep runs at most 16 branch queries concurrently and reports completed/total branches. Each server request has a 30-second response timeout. Cancel stops waiting and prevents further requests; Firestore requests already in flight may still complete and incur reads. Concurrency reduces elapsed time, not the number of reads.

## Included data

- `users/{uid}`, if it exists.
- The account's `alarms`, `recurringAlarms`, `schedules`, `scheduleExecutions`, `openTabs`, `searchHistory`, `noteStats`, and `displaySettings` collections.
- `displaySettings/default/contexts`, even when the default device has no parent document; also contexts under any stored device documents.
- All owned `notes`, including soft-deleted and cut-delete branches.
- All ownership-stamped `directiveResults` for the account, even beneath deleted parent documents. These are a legacy cache (unread by current builds); unstamped ones, written before the `userId` stamp, are not counted, because finding them took a query per branch (thousands of billed reads per run).
- All ownership-stamped `occurrences` for the account, including history beneath deleted parent documents.

A path contributes only once. Other users' stamped records are excluded. Missing parent documents are not counted as documents. An unstamped orphan with no owned parent cannot be attributed to an account and is excluded.

Client SDKs cannot enumerate arbitrary subcollections. The registry in `FirestoreAccountStats.ts` and `FirestoreAccountStats.kt` therefore follows TaskBrain's schema. When adding collections, update both registries. The only virtual display-settings device currently used is `default`; introducing additional virtual device IDs must also update discovery or create their parent device documents. No persisted data is migrated or removed by this feature.

## Firebase setup required

1. In the Firebase console, update production rules with the two list-only collection-group matches in `firestore.rules` for `occurrences` and `directiveResults`. Preserve the deployed user allowlist; the checked-in file contains placeholder UIDs. These grants require `resource.data.userId == request.auth.uid` and do not add write permission.
2. In Firestore **Indexes → Single field**, enable an **Ascending, Collection group** index for the `userId` field in each collection group: `occurrences` and `directiveResults`. Keep any existing collection-scoped indexes. A missing-index error also supplies the console link for creating the required index.
3. Wait for index creation to finish, then calculate in Admin on web and Android. Permission/index errors remain visible until setup is complete. The selectable error report includes the account UID, failing document/collection/collection-group path, query filter and cursor, and original Firebase error code and message. The original exception is retained as the cause and logged to the browser console or Android logcat. A permissions response may not name the specific failing rule; the query details identify which rule to inspect.

Do not deploy rules using the repository's default Firebase CLI configuration: `firebase.json` points to permissive emulator rules.

The [Firestore collection-group rules documentation](https://firebase.google.com/docs/firestore/security/rules-query#collection-group-query) explains why these explicit rules and indexes are necessary.

## Manual verification

1. Calculate for your account; check count, byte size and measurement time appear. Repeat after saving a new line; that branch contributes one document (other app metadata writes may contribute additional documents).
2. Change a note's text, save and recalculate; byte size should change. Unsaved text must not be measured.
3. Include a soft-deleted note, a repeating task with history, and band-collapse preferences. All remain represented.
4. Deny a required query or remove an index in a test project: calculation must show an error, with no partial numeric total.
5. Change account or leave Admin during a calculation; the old account's results must not appear in the new account.
