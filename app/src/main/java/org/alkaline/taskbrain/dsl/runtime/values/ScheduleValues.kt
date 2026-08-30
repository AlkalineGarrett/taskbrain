package org.alkaline.taskbrain.dsl.runtime.values

/**
 * Task-scheduling rule values (Phase 1 of `docs/unified-schedule.md`).
 *
 * These are the parsed *rules* a task line carries — the effectful `{recur(...)}`
 * and `{escalate(...)}` directives. In Phase 1 they are **inert**: executing the
 * directive returns one of these values and fires nothing; a future runner
 * (Phase 6+) consumes them. `extractTaskConfig` maps them onto the Phase-0
 * `Recurrence` / `Stage` types.
 *
 * Both mirror their web counterparts (`web/src/dsl/runtime/DslValue.ts`); the
 * serialized shapes are identical across platforms (pinned by the conformance corpus).
 */

/**
 * The parsed `{recur(...)}` rule. Exactly one of [rrule] (calendar RRULE) /
 * [after] (completion-anchored offset) is non-null — the anchor *source* is an
 * argument, not a different verb. Serialized `{ rrule, after }` where `after` is
 * an offset map (`{ days, timeMs }`) or null.
 */
data class RecurVal(val rrule: String?, val after: DayTimeOffsetVal?) : DslValue() {
    override val typeName: String = "recur"
    override fun toDisplayString(): String =
        rrule?.let { "recur($it)" } ?: "recur(after ${after?.toDisplayString()})"
    override fun serializeValue(): Any = mapOf(
        "rrule" to rrule,
        "after" to after?.let { offsetInnerMap(it) },
    )

    companion object {
        fun deserialize(map: Map<String, Any?>): RecurVal =
            RecurVal(map["rrule"] as String?, offsetFromMap(map["after"]))
    }
}

/**
 * The parsed `{escalate(...)}` curve. Each named device level is an optional
 * offset relative to `{.due}`. Serialized `{ top_n, bleed, alarm }` (each an
 * offset map or null).
 */
data class EscalateVal(
    val topN: DayTimeOffsetVal?,
    val bleed: DayTimeOffsetVal?,
    val alarm: DayTimeOffsetVal?,
) : DslValue() {
    override val typeName: String = "escalate"
    override fun toDisplayString(): String {
        val parts = buildList {
            topN?.let { add("top_n=${it.toDisplayString()}") }
            bleed?.let { add("bleed=${it.toDisplayString()}") }
            alarm?.let { add("alarm=${it.toDisplayString()}") }
        }
        return "escalate(${parts.joinToString(", ")})"
    }
    override fun serializeValue(): Any = mapOf(
        "top_n" to topN?.let { offsetInnerMap(it) },
        "bleed" to bleed?.let { offsetInnerMap(it) },
        "alarm" to alarm?.let { offsetInnerMap(it) },
    )

    companion object {
        fun deserialize(map: Map<String, Any?>): EscalateVal = EscalateVal(
            offsetFromMap(map["top_n"]),
            offsetFromMap(map["bleed"]),
            offsetFromMap(map["alarm"]),
        )
    }
}

/** The serialized inner shape of an offset (`{ days, timeMs }`) — [DslValue.serializeValue] is protected. */
private fun offsetInnerMap(o: DayTimeOffsetVal): Map<String, Any?> = mapOf("days" to o.days, "timeMs" to o.timeMs)

/** Reconstruct a [DayTimeOffsetVal] from its serialized inner map (`{ days, timeMs }`), or null. */
private fun offsetFromMap(raw: Any?): DayTimeOffsetVal? {
    @Suppress("UNCHECKED_CAST")
    val m = raw as Map<String, Any?>? ?: return null
    return DayTimeOffsetVal((m["days"] as Number).toInt(), (m["timeMs"] as Number).toLong())
}
