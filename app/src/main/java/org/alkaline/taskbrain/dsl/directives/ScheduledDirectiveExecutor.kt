package org.alkaline.taskbrain.dsl.directives

import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.NoteContext
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal

/** Evaluates a schedule and invokes its action in the supplied note context. */
internal fun executeScheduledDirective(source: String, context: NoteContext): DslValue {
    val tokens = Lexer(source).tokenize()
    val directive = Parser(tokens, source).parseDirective()
    val executor = Executor()
    val result = executor.execute(directive, Environment(context))
    if (result !is ScheduleVal) {
        throw IllegalStateException("Directive did not produce ScheduleVal: ${result::class.simpleName}")
    }
    return executor.invokeLambda(result.action, listOf(UndefinedVal))
}
