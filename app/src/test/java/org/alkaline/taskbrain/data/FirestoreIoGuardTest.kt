package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every Firestore read/write goes through FirestoreIo.kt, which records it in the usage report as
 * part of the call (docs/firestore-efficiency.md). A file that uses Firestore and awaits a Task
 * itself (the `kotlinx.coroutines.tasks.await` import), listens, runs a transaction, commits a
 * batch or attaches Task callbacks would bypass recording; this keeps that from happening
 * silently. Mirrors web firestoreIoGuard.test.ts.
 */
class FirestoreIoGuardTest {
    @Test
    fun `no other source file performs Firestore I O itself`() {
        val root = File("src/main/java")
        val allowed = File(root, "org/alkaline/taskbrain/data/FirestoreIo.kt").canonicalFile
        // Uses Task callbacks for the emulator's anonymous auth sign-in, not Firestore I/O.
        val authOnly = File(root, "org/alkaline/taskbrain/TaskBrainApplication.kt").canonicalFile
        val forbidden = listOf(
            Regex("""^import kotlinx\.coroutines\.tasks\.await$""", RegexOption.MULTILINE) to "imports Task.await",
            Regex("""\.addSnapshotListener\s*[({]""") to "calls addSnapshotListener",
            Regex("""\brunTransaction\s*[({]""") to "calls runTransaction",
            Regex("""\.commit\(\)""") to "calls commit()",
            Regex("""\.addOn(Success|Failure|Complete)Listener\b""") to "attaches Task callbacks",
        )
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.canonicalFile != allowed }
            .flatMap { file ->
                val text = file.readText()
                if (!text.contains("com.google.firebase.firestore")) emptyList()
                else forbidden
                    .filter { (re, what) -> re.containsMatchIn(text) && !(file.canonicalFile == authOnly && what == "attaches Task callbacks") }
                    .map { (_, what) -> "${file.relativeTo(root)}: $what" }
            }
            .sorted().toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
