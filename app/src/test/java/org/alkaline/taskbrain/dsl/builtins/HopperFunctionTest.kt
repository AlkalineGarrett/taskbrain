package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.NoteContext
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.alkaline.taskbrain.testutil.testNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `hopper(<note-ref>, n)` — Phase 7 Step 1 (builtin only). Returns a synthesized
 * note: the referenced note's label line (line 0) followed by the first N
 * UNCHECKED direct children, each with its full subtree, carrying the real
 * backing branchIds. Cross-platform mirror:
 * web/src/__tests__/dsl/builtins/HopperFunction.test.ts.
 */
class HopperFunctionTest {

    private fun execute(source: String, env: Environment): DslValue {
        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val executor = Executor()
        return executor.execute(directive, env.withExecutor(executor))
    }

    private fun envWith(vararg notes: org.alkaline.taskbrain.data.Note): Environment =
        Environment(NoteContext(notes = notes.toList()))

    /** "Tasks" with children A (unchecked), B (checked), C (unchecked + grandchild C1). */
    private fun tasksNote() = testNote(
        id = "n1",
        path = "tasks",
        text = "Tasks\n☐ A\n☑ B\n☐ C\n\t☐ C1",
        lines = listOf(
            NoteLine("Tasks", "n1", parentBranchId = null),
            NoteLine("☐ A", "a", parentBranchId = "n1"),
            NoteLine("☑ B", "b", parentBranchId = "n1"),
            NoteLine("☐ C", "c", parentBranchId = "n1"),
            NoteLine("\t☐ C1", "c1", parentBranchId = "c"),
        ),
    )

    @Test
    fun `takes first N unchecked direct children with subtrees, keeping label and real ids`() {
        val result = execute("[hopper(note(id: \"n1\"), n: 2)]", envWith(tasksNote()))
        assertTrue(result is NoteVal)
        val n = (result as NoteVal).note
        assertEquals("Tasks\n☐ A\n☐ C\n\t☐ C1", n.text)
        assertEquals(listOf("n1", "a", "c", "c1"), n.lines!!.map { it.branchId })
        assertEquals(listOf(null, "n1", "n1", "c"), n.lines!!.map { it.parentBranchId })
        assertEquals("n1", n.id)
        assertEquals("tasks", n.path)
    }

    @Test
    fun `defaults n to 1`() {
        val n = (execute("[hopper(note(id: \"n1\"))]", envWith(tasksNote())) as NoteVal).note
        assertEquals("Tasks\n☐ A", n.text)
        assertEquals(listOf("n1", "a"), n.lines!!.map { it.branchId })
    }

    @Test
    fun `skips checked children when selecting the first N`() {
        val note = testNote(
            id = "n1",
            text = "Tasks\n☑ A\n☐ B",
            lines = listOf(
                NoteLine("Tasks", "n1", parentBranchId = null),
                NoteLine("☑ A", "a", parentBranchId = "n1"),
                NoteLine("☐ B", "b", parentBranchId = "n1"),
            ),
        )
        val n = (execute("[hopper(note(id: \"n1\"), n: 1)]", envWith(note)) as NoteVal).note
        assertEquals("Tasks\n☐ B", n.text)
        assertEquals(listOf("n1", "b"), n.lines!!.map { it.branchId })
    }

    @Test
    fun `renders label only when there are no unchecked children`() {
        val note = testNote(
            id = "n1",
            text = "Tasks\n☑ A\n☑ B",
            lines = listOf(
                NoteLine("Tasks", "n1", parentBranchId = null),
                NoteLine("☑ A", "a", parentBranchId = "n1"),
                NoteLine("☑ B", "b", parentBranchId = "n1"),
            ),
        )
        val n = (execute("[hopper(note(id: \"n1\"))]", envWith(note)) as NoteVal).note
        assertEquals("Tasks", n.text)
        assertEquals(listOf("n1"), n.lines!!.map { it.branchId })
    }

    @Test
    fun `caps at the number of unchecked children when n exceeds them`() {
        val n = (execute("[hopper(note(id: \"n1\"), n: 10)]", envWith(tasksNote())) as NoteVal).note
        assertEquals("Tasks\n☐ A\n☐ C\n\t☐ C1", n.text)
    }

    @Test
    fun `marks the synthesized note so the view renders it read-only`() {
        val n = (execute("[hopper(note(id: \"n1\"))]", envWith(tasksNote())) as NoteVal).note
        assertTrue(n.synthesized)
    }

    @Test
    fun `synthesized flag survives ViewVal serialization for cold-start read-only`() {
        val n = (execute("[hopper(note(id: \"n1\"))]", envWith(tasksNote())) as NoteVal).note
        @Suppress("UNCHECKED_CAST")
        val inner = ViewVal(listOf(n)).serialize()["value"] as Map<String, Any?>
        val restored = ViewVal.deserialize(inner)
        assertTrue(restored.notes[0].synthesized)
    }

    @Test
    fun `treats a plain checkbox-less child as actionable`() {
        val note = testNote(
            id = "n1",
            text = "Notes\nplain line\n☑ done",
            lines = listOf(
                NoteLine("Notes", "n1", parentBranchId = null),
                NoteLine("plain line", "p", parentBranchId = "n1"),
                NoteLine("☑ done", "d", parentBranchId = "n1"),
            ),
        )
        val n = (execute("[hopper(note(id: \"n1\"))]", envWith(note)) as NoteVal).note
        assertEquals("Notes\nplain line", n.text)
    }
}
