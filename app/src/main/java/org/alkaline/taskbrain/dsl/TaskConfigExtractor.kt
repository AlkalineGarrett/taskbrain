package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.data.AttentionLevel
import org.alkaline.taskbrain.data.Recurrence
import org.alkaline.taskbrain.data.Stage
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.language.Assignment
import org.alkaline.taskbrain.dsl.language.CallExpr
import org.alkaline.taskbrain.dsl.language.CurrentNoteRef
import org.alkaline.taskbrain.dsl.language.Expression
import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.language.PropertyAccess
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.EscalateVal
import org.alkaline.taskbrain.dsl.runtime.values.RecurVal

/**
 * The four occurrence-state attributes read off a task line's text — the parsed
 * DSL values, not yet interpreted (Phase 1 is inert). `start` may be a `DateVal`,
 * `DateTimeVal`, or `DayTimeOffsetVal`; `prominence` a `StringVal`; `due` /
 * `resolvedAt` a `DateTimeVal`. Kept as [DslValue] so no meaning is baked in early.
 */
data class TaskAttrs(
    val due: DslValue? = null,
    val start: DslValue? = null,
    val prominence: DslValue? = null,
    val resolvedAt: DslValue? = null,
)

/**
 * A task line's scheduling configuration, projected onto the Phase-0 types
 * ([Recurrence] / [Stage]) plus the raw occurrence attributes and the leading glyph.
 */
data class TaskConfig(
    val recurrence: Recurrence = Recurrence.None,
    val stages: List<Stage> = emptyList(),
    val attrs: TaskAttrs = TaskAttrs(),
    val glyph: Char? = null,
)

/**
 * Parse a task line's text into a [TaskConfig] (Phase 1 of `docs/unified-schedule.md`).
 *
 * Pure and side-effect-free: it reuses the normal `findDirectives` → `parseDirective`
 * pipeline and executes only the **pure** rule directives (`recur`/`escalate`) and the
 * attribute value expressions (`parse_datetime(…)` etc.). It never routes an
 * assignment through `setProperty` (that is the inert no-op), so nothing mutates and
 * nothing fires. Unrelated or malformed directives are ignored, not errored on.
 *
 * Mirrors the web `extractTaskConfig` (`web/src/dsl/taskConfig.ts`); the day/time
 * offset is collapsed to flat milliseconds ([DayTimeOffsetVal.toTotalMs]) to fit the
 * Phase-0 flat `offsetMs` model — lossy across DST, revisited when the runner lands.
 */
object TaskConfigExtractor {

    private val TASK_GLYPHS = setOf('☐', '☑', '⊡', '⊘')
    private val ATTR_KEYS = setOf("due", "start", "prominence", "resolved_at")

    fun extractTaskConfig(lineText: String): TaskConfig {
        val glyph = lineText.trimStart().firstOrNull()?.takeIf { it in TASK_GLYPHS }
        var recurrence: Recurrence = Recurrence.None
        var stages: List<Stage> = emptyList()
        var due: DslValue? = null
        var start: DslValue? = null
        var prominence: DslValue? = null
        var resolvedAt: DslValue? = null
        val executor = Executor()
        val env = Environment()

        for (found in DirectiveFinder.findDirectives(lineText)) {
            val expr = parse(found.sourceText) ?: continue
            when {
                expr is CallExpr && expr.name == "recur" ->
                    (eval(executor, env, expr) as? RecurVal)?.let { recurrence = toRecurrence(it) }
                expr is CallExpr && expr.name == "escalate" ->
                    (eval(executor, env, expr) as? EscalateVal)?.let { stages = toStages(it) }
                expr is Assignment -> {
                    val target = expr.target
                    if (target is PropertyAccess && target.target is CurrentNoteRef && target.property in ATTR_KEYS) {
                        val v = eval(executor, env, expr.value) ?: continue
                        when (target.property) {
                            "due" -> due = v
                            "start" -> start = v
                            "prominence" -> prominence = v
                            "resolved_at" -> resolvedAt = v
                        }
                    }
                }
            }
        }
        return TaskConfig(recurrence, stages, TaskAttrs(due, start, prominence, resolvedAt), glyph)
    }

    private fun parse(sourceText: String): Expression? = try {
        Parser(Lexer(sourceText).tokenize(), sourceText).parseDirective().expression
    } catch (e: Exception) {
        null // not a well-formed directive — leave it alone
    }

    private fun eval(executor: Executor, env: Environment, expr: Expression): DslValue? = try {
        executor.evaluate(expr, env) // pure recur/escalate/parse_* — no once/refresh validation needed
    } catch (e: Exception) {
        null
    }

    private fun toRecurrence(r: RecurVal): Recurrence = when {
        r.rrule != null -> Recurrence.Rrule(r.rrule)
        r.after != null -> Recurrence.AfterCompletion(r.after.toTotalMs())
        else -> Recurrence.None
    }

    private fun toStages(e: EscalateVal): List<Stage> = buildList {
        e.topN?.let { add(Stage(AttentionLevel.DEVICE_TOP_N, it.toTotalMs())) }
        e.bleed?.let { add(Stage(AttentionLevel.DEVICE_BLEED, it.toTotalMs())) }
        e.alarm?.let { add(Stage(AttentionLevel.DEVICE_ALARM, it.toTotalMs())) }
    }
}
