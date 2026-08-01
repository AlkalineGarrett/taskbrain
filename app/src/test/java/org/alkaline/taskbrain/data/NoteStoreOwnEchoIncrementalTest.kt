package org.alkaline.taskbrain.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * JVM-only mirror of `ViewDirectiveLocalCreatePropagationTest` (UI flavour
 * in androidTest). Pins the data-layer contract — a delta pull that delivers a
 * genuinely-changed doc drives the `_notes.value` rebuild AND emits
 * `changedNoteIds`. A delta that only re-delivers unchanged docs (the 5s
 * watermark overlap) rebuilds but does NOT emit — see the "overlap re-delivery"
 * tests below. Editor reload protection lives in `CurrentNoteViewModel`, not here.
 *
 * The apply path is `private`; the test calls it through reflection to
 * avoid leaking test seams into production code.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoteStoreOwnEchoIncrementalTest {

    @Test
    fun `delta apply of a top-level create surfaces in notes value and changedNoteIds`() = runTest(
        // Unconfined so the SharedFlow collector subscribes synchronously
        // at launchIn and tryEmit delivers inline.
        UnconfinedTestDispatcher(),
    ) {
        val noteId = "test-note-${UUID.randomUUID()}"
        val note = NoteBranch(
            id = noteId,
            userId = "u1",
            selfLine = "marker-content",
            children = emptyList(),
        )

        // Subscribe BEFORE emission — `_changedNoteIds` is replay=0, so
        // any emission that happens before launchIn is lost forever.
        val collectedChangedIds = mutableListOf<Set<String>>()
        val collectorJob = NoteStore.changedNoteIds
            .onEach { collectedChangedIds.add(it) }
            .launchIn(this)
        runCurrent()

        // Snapshot the singleton's prior contents so the failure message
        // can show just OUR delta — other tests in the suite may have
        // left arbitrary ids in `_notes.value`.
        val priorNoteIds = NoteStore.notes.value.map { it.id }.toSet()

        NoteStore.applyDeltaForTest(listOf(note))
        runCurrent()

        assertTrue(
            "expected NoteStore.notes to contain $noteId after applyDelta " +
                "ran. New ids in _notes.value since the test started: " +
                "${NoteStore.notes.value.map { it.id }.toSet() - priorNoteIds}.",
            NoteStore.notes.value.any { it.id == noteId },
        )

        assertTrue(
            "expected a changedNoteIds emission containing $noteId — directive " +
                "caches in OTHER notes referencing this one rely on it. " +
                "Got emissions: $collectedChangedIds",
            collectedChangedIds.any { noteId in it },
        )

        collectorJob.cancel()
    }

    // ── Overlap re-delivery must not spuriously emit ──
    //
    // The delta query re-fetches with a 5s watermark overlap
    // (DeltaPullEngine.overlapBuffered), so every pull re-delivers the
    // most-recently-updated docs byte-identical. Emitting those as "changed"
    // dirtied a dashboard's own cold-start snapshot every session (root cause
    // of the "cold start always waits for full hydrate" bug), busted directive
    // caches, and triggered editor reloads. updatedAt is the per-write version
    // marker: identical updatedAt ⇒ same version ⇒ not a real change.

    @Test
    fun `delta re-delivery with unchanged updatedAt does not emit changedNoteIds`() = runTest(
        UnconfinedTestDispatcher(),
    ) {
        val noteId = "test-note-${UUID.randomUUID()}"
        val ts = com.google.firebase.Timestamp(1_700_000_000L, 0)
        val note = NoteBranch(
            id = noteId, userId = "u1", selfLine = "content", updatedAt = ts, children = emptyList(),
        )

        // Prime the cache first (this delivery legitimately emits — it's new).
        NoteStore.applyDeltaForTest(listOf(note))
        runCurrent()

        // Subscribe, THEN re-deliver the identical doc (the overlap re-delivery).
        val collected = mutableListOf<Set<String>>()
        val job = NoteStore.changedNoteIds.onEach { collected.add(it) }.launchIn(this)
        runCurrent()

        NoteStore.applyDeltaForTest(listOf(note.copy()))
        runCurrent()

        assertTrue(
            "an overlap re-delivery with an unchanged updatedAt must NOT emit " +
                "changedNoteIds (it spuriously invalidates snapshots/caches). Got: $collected",
            collected.none { noteId in it },
        )
        job.cancel()
    }

    @Test
    fun `delta with a newer updatedAt still emits changedNoteIds`() = runTest(
        UnconfinedTestDispatcher(),
    ) {
        val noteId = "test-note-${UUID.randomUUID()}"
        val t1 = com.google.firebase.Timestamp(1_700_000_000L, 0)
        val t2 = com.google.firebase.Timestamp(1_700_000_100L, 0)

        NoteStore.applyDeltaForTest(
            listOf(NoteBranch(id = noteId, userId = "u1", selfLine = "v1", updatedAt = t1, children = emptyList())),
        )
        runCurrent()

        val collected = mutableListOf<Set<String>>()
        val job = NoteStore.changedNoteIds.onEach { collected.add(it) }.launchIn(this)
        runCurrent()

        NoteStore.applyDeltaForTest(
            listOf(NoteBranch(id = noteId, userId = "u1", selfLine = "v2", updatedAt = t2, children = emptyList())),
        )
        runCurrent()

        assertTrue(
            "a real change (newer updatedAt) must still emit changedNoteIds. Got: $collected",
            collected.any { noteId in it },
        )
        job.cancel()
    }
}
