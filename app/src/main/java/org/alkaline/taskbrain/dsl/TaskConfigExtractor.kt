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
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DayTimeOffsetVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.EscalateVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.RecurVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal

/**
 * The occurrence-state attributes read off a task line's text — the parsed
 * DSL values consumed by save-time stamping and recurrence reconciliation. `start` may be a `DateVal`,
 * `DateTimeVal`, or `DayTimeOffsetVal`; `prominence` a `StringVal`; `due` /
 * `resolvedAt` a `DateTimeVal`. Kept as [DslValue] so each consumer can interpret the typed value.
 */
data class TaskAttrs(
    val due: DslValue? = null,
    val start: DslValue? = null,
    val prominence: DslValue? = null,
    val resolvedAt: DslValue? = null,
    val canceledAt: DslValue? = null,
    val reactivatedAt: DslValue? = null,
)

/**
 * A task line's scheduling configuration, projected onto the types
 * ([Recurrence] / [Stage]) plus the raw occurrence attributes and the leading glyph.
 */
data class TaskConfig(
    val recurrence: Recurrence = Recurrence.None,
    val stages: List<Stage> = emptyList(),
    val attrs: TaskAttrs = TaskAttrs(),
    val glyph: Char? = null,
    val hasEscalation: Boolean = false,
)

/**
 * Parse a task line's text into a [TaskConfig].
 *
 * Pure and side-effect-free: it reuses the normal `findDirectives` → `parseDirective`
 * pipeline and executes only the **pure** rule directives (`recur`/`escalate`) and the
 * attribute value expressions (`parse_datetime(…)` etc.). It never routes an
 * assignment through `setProperty` (that is the inert no-op), so nothing mutates and
 * nothing fires. Unrelated or malformed directives are ignored, not errored on.
 *
 * Mirrors the web `extractTaskConfig` (`web/src/dsl/taskConfig.ts`); the day/time
 * offset is collapsed to flat milliseconds ([DayTimeOffsetVal.toTotalMs]) to fit the
 * flat `offsetMs` model — lossy across DST, revisited when the runner lands.
 */
object TaskConfigExtractor {

    private val TASK_GLYPHS = setOf('☐', '☑', '▣', '⊘')
    private val ATTR_KEYS = setOf("due", "start", "prominence", "resolved_at", "canceled_at", "reactivated_at")

    /** Diagnose attributes in line context, even when the cached directive result is successful. */
    fun attributeDisplayError(source: String, line: String): String? {
        val key = Regex("""^\{\s*\.(due|start|prominence|resolved_at|canceled_at|reactivated_at)\s*:""").find(source)?.groupValues?.get(1) ?: return null
        val attrs = extractTaskConfig(source).attrs
        val value = when (key) {
            "due" -> attrs.due
            "start" -> attrs.start
            "prominence" -> attrs.prominence
            "resolved_at" -> attrs.resolvedAt
            "reactivated_at" -> attrs.reactivatedAt
            else -> attrs.canceledAt
        } ?: return null
        fun temporal(v: DslValue?) = v is DateVal || v is DateTimeVal
        if (key == "prominence") return if (value is StringVal && AttentionLevel.fromSerialized(value.value)?.isRenderTier == true) null
            else "Unrecognized prominence: use \"hidden\", \"dimmed\", or \"normal\"."
        if (key == "start" && value is DayTimeOffsetVal) return if (temporal(extractTaskConfig(line).attrs.due)) null
            else "relative .start also needs .due to be set"
        return if (temporal(value)) null else "Unrecognized $key: use a date or datetime" +
            (if (key == "start") ", or a due-relative day/time offset." else ".")
    }

    fun extractTaskConfig(lineText: String): TaskConfig {
        val glyph = lineText.trimStart().firstOrNull()?.takeIf { it in TASK_GLYPHS }
        // Fast path: the overwhelming majority of lines carry no directive. `findDirectives`
        // would return empty anyway, but only after we'd allocated an Executor + Environment
        // per line — and this runs per line on every save (via extractAttrs). Skip it.
        if ('{' !in lineText) return TaskConfig(glyph = glyph)

        var recurrence: Recurrence = Recurrence.None
        var stages: List<Stage> = emptyList()
        var hasEscalation = false
        var reactivatedAt: DslValue? = null
        var due: DslValue? = null
        var start: DslValue? = null
        var prominence: DslValue? = null
        var resolvedAt: DslValue? = null
        var canceledAt: DslValue? = null
        val executor = Executor()
        val env = Environment()

        for (found in DirectiveFinder.findDirectives(lineText)) {
            val expr = parse(found.sourceText) ?: continue
            when {
                expr is CallExpr && expr.name == "recur" ->
                    (eval(executor, env, expr) as? RecurVal)?.let { recurrence = toRecurrence(it) }
                expr is CallExpr && expr.name == "escalate" ->
                    (eval(executor, env, expr) as? EscalateVal)?.let { stages = toStages(it); hasEscalation = true }
                expr is Assignment -> {
                    val target = expr.target
                    if (target is PropertyAccess && target.target is CurrentNoteRef && target.property in ATTR_KEYS) {
                        val v = eval(executor, env, expr.value) ?: continue
                        when (target.property) {
                            "due" -> due = v
                            "start" -> start = v
                            "prominence" -> prominence = v
                            "resolved_at" -> resolvedAt = v
                            "canceled_at" -> canceledAt = v
                            "reactivated_at" -> reactivatedAt = v
                        }
                    }
                }
            }
        }
        return TaskConfig(recurrence, stages, TaskAttrs(due, start, prominence, resolvedAt, canceledAt, reactivatedAt), glyph, hasEscalation)
    }

    /**
     * The task-scheduling attribute values projected to a flat, Firestore-storable
     * map — the derived `NoteBranch.attrs` bag.
     * Temporal values become their ISO string (so `attrs.due` sorts / indexes); an
     * offset becomes its terse display form. Empty when the line has no attributes,
     * so the save layer can omit the field entirely. Only the occurrence *directive*
     * attributes are projected — not the glyph, recurrence, or escalate.
     */
    fun extractAttrs(lineText: String): Map<String, Any> {
        val a = extractTaskConfig(lineText).attrs
        return buildMap {
            a.due?.let { put("due", flattenAttr(it)) }
            a.start?.let { put("start", flattenAttr(it)) }
            a.prominence?.let { put("prominence", flattenAttr(it)) }
            a.resolvedAt?.let { put("resolved_at", flattenAttr(it)) }
            a.canceledAt?.let { put("canceled_at", flattenAttr(it)) }
            a.reactivatedAt?.let { put("reactivated_at", flattenAttr(it)) }
        }
    }

    /** DslValue → primitive: dates/times to their ISO string (sortable), else the display form. */
    private fun flattenAttr(v: DslValue): Any = when (v) {
        is DateTimeVal -> v.value
        is DateVal -> v.value
        is TimeVal -> v.value
        is StringVal -> v.value
        is NumberVal -> v.value
        is BooleanVal -> v.value
        else -> v.toDisplayString()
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
