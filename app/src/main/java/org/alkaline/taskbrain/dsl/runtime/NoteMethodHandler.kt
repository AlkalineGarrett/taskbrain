package org.alkaline.taskbrain.dsl.runtime

import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

/**
 * Handles method calls for NoteVal.
 *
 * Supported methods:
 * - `append(text)`: Append text to the note's content
 * - `up()`: Returns parent note (1 level up); same as .up property
 * - `up(n)`: Returns ancestor n levels up; returns undefined if exceeds hierarchy
 */
object NoteMethodHandler {

    /**
     * Call a method on the note.
     */
    fun callMethod(
        noteVal: NoteVal,
        methodName: String,
        args: Arguments,
        env: Environment,
        position: Int
    ): DslValue {
        return when (methodName) {
            "up" -> handleUp(noteVal, args, position, env)
            "append" -> handleAppend(noteVal, args, env, position)
            else -> throw ExecutionException(
                "Unknown method '$methodName' on note",
                position
            )
        }
    }

    private fun handleUp(
        noteVal: NoteVal,
        args: Arguments,
        position: Int,
        env: Environment
    ): DslValue {
        // up() with no args defaults to 1 level (parent)
        // up(n) goes up n levels
        val levels = if (args.positional.isEmpty()) {
            1
        } else {
            val arg = args.require(0, "levels")
            (arg as? NumberVal)?.value?.toInt()
                ?: throw ExecutionException("'up' expects a number argument", position)
        }
        return NotePropertyHandler.getUp(noteVal.note, levels, env)
    }

    private fun handleAppend(
        noteVal: NoteVal,
        args: Arguments,
        env: Environment,
        position: Int
    ): DslValue {
        val text = args.require(0, "text")
        // Accept any value and convert to display string
        val textStr = when (text) {
            is StringVal -> text.value
            else -> text.toDisplayString()
        }

        val note = noteVal.note
        val newText = if (note.text.isEmpty()) textStr else "${note.text}\n$textStr"

        // If we're appending to the note that's OPEN in the editor, do NOT persist
        // here. The editor owns the current note's save; persisting from here would
        // (1) race the editor's own save with a different branchId, duplicating and
        // reordering the appended line, and (2) block the main thread on a Firestore
        // batch commit via runBlocking below → ANR. Registering the mutation is
        // enough: the editor appends the line (CONTENT_APPENDED) and saves it. For a
        // NON-current note there is no editor, so we persist branch-aware here.
        val updatedNote = if (env.liveEditorForCurrentNote() && env.getCurrentNoteRaw()?.id == note.id) {
            note.copy(text = newText)
        } else {
            val ops = env.getNoteOperations()
                ?: throw ExecutionException(
                    "Cannot append to note: note operations not available",
                    position
                )
            kotlinx.coroutines.runBlocking { ops.appendToNote(note.id, textStr) }
        }
        env.registerMutation(NoteMutation(note.id, updatedNote, MutationType.CONTENT_APPENDED, appendedText = textStr))
        return NoteVal(updatedNote)
    }
}
