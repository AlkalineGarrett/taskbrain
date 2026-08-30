package org.alkaline.taskbrain.dsl.runtime.values

/**
 * Runtime values in Mindl.
 * Each subclass represents a different type of value that can result from evaluation.
 *
 * Adds DateVal, TimeVal, DateTimeVal.
 * Adds PatternVal for pattern matching, BooleanVal for matches().
 * Adds NoteVal and ListVal for find() function.
 */
sealed class DslValue {
    /**
     * Type identifier for serialization.
     */
    abstract val typeName: String

    /**
     * Convert to a display string for rendering results.
     */
    abstract fun toDisplayString(): String

    /**
     * Serialize to a Map for Firestore storage.
     */
    fun serialize(): Map<String, Any?> = mapOf(
        "type" to typeName,
        "value" to serializeValue()
    )

    protected abstract fun serializeValue(): Any?

    /**
     * A change-detection signature that EXCLUDES volatile metadata (the `updatedAt` /
     * `createdAt` that embedded-note serialization carries). Used by the directive
     * self-echo guard (`directiveResultsStableSignature`) so the Firestore echo of our
     * OWN write — which changes only the timestamp — compares equal and doesn't churn
     * `directiveResults` identity (the alarm-chip / embedded-view flicker).
     *
     * Default is the full serialized form, which is already stable for value types
     * that carry no timestamps (temporal, string, alarm, button, …). Types whose
     * `serializeValue` embeds a timestamp ([ViewVal], [NoteVal]) override this to omit
     * it. Every value type declares its own stable form, so the guard never has to
     * enumerate types.
     */
    open fun stableSignature(): Any? = serialize()

    companion object {
        /**
         * Deserialize a DslValue from a Firestore map.
         * @throws IllegalArgumentException for unknown types
         */
        fun deserialize(map: Map<String, Any?>): DslValue {
            val type = map["type"] as? String
                ?: throw IllegalArgumentException("Missing 'type' field in serialized DslValue")
            val value = map["value"]

            return when (type) {
                "undefined" -> UndefinedVal
                "number" -> NumberVal((value as Number).toDouble())
                "string" -> StringVal(value as String)
                "boolean" -> BooleanVal(value as Boolean)
                "date" -> DateVal(value as String)
                "time" -> TimeVal(value as String)
                "datetime" -> DateTimeVal(value as String)
                "day_time_offset" -> {
                    @Suppress("UNCHECKED_CAST")
                    val m = value as Map<String, Any?>
                    DayTimeOffsetVal((m["days"] as Number).toInt(), (m["timeMs"] as Number).toLong())
                }
                "pattern" -> {
                    // Patterns are stored as regex string; reconstruct PatternVal
                    val regexString = value as String
                    PatternVal.fromRegexString(regexString)
                }
                "note" -> {
                    @Suppress("UNCHECKED_CAST")
                    val noteMap = value as Map<String, Any?>
                    NoteVal.deserialize(noteMap)
                }
                "list" -> {
                    @Suppress("UNCHECKED_CAST")
                    val items = (value as List<Map<String, Any?>>).map { deserialize(it) }
                    ListVal(items)
                }
                "view" -> {
                    @Suppress("UNCHECKED_CAST")
                    val viewMap = value as Map<String, Any?>
                    ViewVal.deserialize(viewMap)
                }
                "link" -> {
                    @Suppress("UNCHECKED_CAST")
                    val linkMap = value as Map<String, Any?>
                    LinkVal.deserialize(linkMap)
                }
                "button" -> {
                    @Suppress("UNCHECKED_CAST")
                    val buttonMap = value as Map<String, Any?>
                    ButtonVal.deserialize(buttonMap)
                }
                "schedule" -> {
                    @Suppress("UNCHECKED_CAST")
                    val scheduleMap = value as Map<String, Any?>
                    ScheduleVal.deserialize(scheduleMap)
                }
                "recur" -> {
                    @Suppress("UNCHECKED_CAST")
                    RecurVal.deserialize(value as Map<String, Any?>)
                }
                "escalate" -> {
                    @Suppress("UNCHECKED_CAST")
                    EscalateVal.deserialize(value as Map<String, Any?>)
                }
                "alarm" -> {
                    @Suppress("UNCHECKED_CAST")
                    val alarmMap = value as Map<String, Any?>
                    AlarmVal.deserialize(alarmMap)
                }
                else -> throw IllegalArgumentException("Unknown DslValue type: $type")
            }
        }
    }
}
