package org.alkaline.taskbrain.dsl.builtins

import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.data.firstLine
import org.alkaline.taskbrain.data.isLive
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.NamedSpec
import org.alkaline.taskbrain.dsl.runtime.NoteOperationException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.listOfType
import org.alkaline.taskbrain.dsl.runtime.oneOf
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.LambdaVal
import org.alkaline.taskbrain.dsl.runtime.values.LinkVal
import org.alkaline.taskbrain.dsl.runtime.values.ListVal
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.PatternVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal

object NoteFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(findFunction)
        registry.register(noteByIdFunction)
        registry.register(newFunction)
        registry.register(maybeNewFunction)
        registry.register(viewFunction)
        registry.register(linkFunction)
    }

    private val linkFunction = BuiltinFunction(
        name = "link",
        schema = ArgSchema(positionals = listOf(
            PositionalSpec("note", ArgType.NOTE),
        )),
    ) { bound, _ ->
        val note = bound.pos<NoteVal>(0).note
        LinkVal(noteId = note.id, label = note.firstLine())
    }

    private val noteByIdFunction = BuiltinFunction(
        name = "note",
        schema = ArgSchema(named = listOf(
            NamedSpec("id", ArgType.STRING),
        )),
    ) { bound, env ->
        val id = bound.nmRequired<StringVal>("id").value
        val note = env.getNoteById(id)
        if (note == null || !isLive(note.state)) {
            throw ExecutionException("Invalid note: $id")
        }
        NoteVal(note)
    }

    private val findFunction = BuiltinFunction(
        name = "find",
        schema = ArgSchema(named = listOf(
            NamedSpec("path", oneOf(ArgType.STRING, ArgType.PATTERN), optional = true),
            NamedSpec("name", oneOf(ArgType.STRING, ArgType.PATTERN), optional = true),
            NamedSpec("where", ArgType.LAMBDA, optional = true),
        )),
    ) { bound, env ->
        val pathArg = bound.named["path"]
        val nameArg = bound.named["name"]
        val whereArg = bound.nm<LambdaVal>("where")

        val notes = env.getNotes()
        if (notes == null || notes.isEmpty()) {
            return@BuiltinFunction ListVal(emptyList())
        }

        val currentNoteId = env.getCurrentNoteRaw()?.id

        val filtered = notes.filter { note ->
            if (!isLive(note.state)) return@filter false
            if (currentNoteId != null && note.id == currentNoteId) return@filter false
            matchesFilter(pathArg, note.path) &&
                matchesFilter(nameArg, getNoteName(note.selfLine)) &&
                evaluateWhereLambda(whereArg, note, env)
        }

        ListVal(filtered.map { NoteVal(it) })
    }

    private fun evaluateWhereLambda(
        lambda: LambdaVal?,
        note: org.alkaline.taskbrain.data.NoteBranch,
        env: Environment,
    ): Boolean {
        if (lambda == null) return true
        val executor = env.getExecutor()
            ?: throw ExecutionException("'find' where: requires an executor in the environment")
        val result = executor.invokeLambda(lambda, listOf(NoteVal(note)))
        return (result as? BooleanVal)?.value
            ?: throw ExecutionException("'find' where: lambda must return a boolean, got ${result.typeName}")
    }

    private fun getNoteName(content: String): String =
        content.lines().firstOrNull() ?: ""

    private fun matchesFilter(filter: DslValue?, value: String): Boolean = when (filter) {
        null -> true
        is StringVal -> value == filter.value
        is PatternVal -> filter.matches(value)
        else -> error("unreachable: schema enforces string or pattern")
    }

    private val newFunction = BuiltinFunction(
        name = "new",
        isDynamic = true,
        schema = ArgSchema(named = listOf(
            NamedSpec("path", ArgType.STRING),
            NamedSpec("content", ArgType.STRING, default = StringVal("")),
        )),
    ) { bound, env ->
        val path = bound.nmRequired<StringVal>("path").value
        val content = bound.nmRequired<StringVal>("content").value

        val ops = env.getNoteOperations()
            ?: throw ExecutionException("'new' requires note operations to be available")

        val exists = runBlocking { ops.noteExistsAtPath(path) }
        if (exists) {
            throw ExecutionException("Note already exists at path: $path")
        }
        try {
            NoteVal(runBlocking { ops.createNote(path, content) })
        } catch (e: NoteOperationException) {
            throw ExecutionException("Failed to create note: ${e.message}")
        }
    }

    private val maybeNewFunction = BuiltinFunction(
        name = "maybe_new",
        isDynamic = true,
        schema = ArgSchema(named = listOf(
            NamedSpec("path", ArgType.STRING),
            NamedSpec("maybe_content", ArgType.STRING, default = StringVal("")),
        )),
    ) { bound, env ->
        val path = bound.nmRequired<StringVal>("path").value
        val maybeContent = bound.nmRequired<StringVal>("maybe_content").value

        val ops = env.getNoteOperations()
            ?: throw ExecutionException("'maybe_new' requires note operations to be available")

        val existing = runBlocking { ops.findByPath(path) }
        if (existing != null) {
            return@BuiltinFunction NoteVal(existing)
        }
        try {
            NoteVal(runBlocking { ops.createNote(path, maybeContent) })
        } catch (e: NoteOperationException) {
            throw ExecutionException("Failed to create note: ${e.message}")
        }
    }

    private val viewFunction = BuiltinFunction(
        name = "view",
        schema = ArgSchema(positionals = listOf(
            PositionalSpec("notes", listOfType(ArgType.NOTE)),
        )),
    ) { bound, env ->
        val list = bound.pos<ListVal>(0)
        val allNotes = list.items.map { (it as NoteVal).note }

        val currentNoteId = env.getCurrentNoteRaw()?.id
        val notes = if (currentNoteId != null) {
            allNotes.filter { it.id != currentNoteId }
        } else allNotes

        for (note in notes) {
            if (env.isInViewStack(note.id)) {
                val currentPath = env.getViewStackPath()
                val cycleInfo = if (currentPath.isEmpty()) note.id else "$currentPath → ${note.id}"
                throw ExecutionException("Circular view dependency: $cycleInfo")
            }
        }

        val renderedContents = notes.map { renderNoteContent(it, env) }
        ViewVal(notes, renderedContents)
    }

    private fun renderNoteContent(viewedNote: org.alkaline.taskbrain.data.NoteBranch, env: Environment): String {
        val content = viewedNote.selfLine
        val directives = DirectiveFinder.findDirectives(content)
        if (directives.isEmpty()) return content

        val viewStack = env.getViewStack() + viewedNote.id
        val cachedExecutor = env.getCachedExecutor()
        val allNotes = env.getNotes() ?: emptyList()

        val result = StringBuilder()
        var lastEnd = 0

        for (directive in directives) {
            if (directive.startOffset > lastEnd) {
                result.append(content.substring(lastEnd, directive.startOffset))
            }
            val displayValue = if (cachedExecutor != null) {
                val cachedResult = cachedExecutor.executeCached(
                    sourceText = directive.sourceText,
                    notes = allNotes,
                    currentNote = viewedNote,
                    noteOperations = env.getNoteOperations(),
                    viewStack = viewStack,
                )
                if (cachedResult.errorMessage != null) directive.sourceText
                else cachedResult.displayValue ?: directive.sourceText
            } else {
                val execResult = DirectiveFinder.executeDirective(
                    directive.sourceText,
                    allNotes,
                    viewedNote,
                    env.getNoteOperations(),
                    viewStack,
                )
                if (execResult.result.error != null) directive.sourceText
                else execResult.result.toValue()?.toDisplayString() ?: directive.sourceText
            }
            result.append(displayValue)
            lastEnd = directive.endOffset
        }

        if (lastEnd < content.length) {
            result.append(content.substring(lastEnd))
        }
        return result.toString()
    }
}
