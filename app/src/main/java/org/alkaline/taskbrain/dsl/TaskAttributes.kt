package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.dsl.runtime.values.DslValue

/**
 * The task-scheduling attributes (`{.due: …}` etc.; docs/unified-schedule.md): the ONE list of
 * them. Recognition (inert setProperty), extraction into [TaskAttrs], the stored `attrs` bag,
 * display validation and occurrence advancement all derive from this table, so adding an
 * attribute is one entry here plus its [TaskAttrs] field (TaskAttributesTest checks both).
 *
 * [perOccurrence]: belongs to one occurrence of a recurring task and is cleared when the task
 * advances to its next occurrence. Mirrors web `TASK_ATTRIBUTES` (dsl/taskAttributes.ts).
 */
enum class TaskAttribute(
    val key: String,
    val perOccurrence: Boolean,
    val get: (TaskAttrs) -> DslValue?,
    val with: (TaskAttrs, DslValue) -> TaskAttrs,
) {
    DUE("due", false, { it.due }, { a, v -> a.copy(due = v) }),
    START("start", false, { it.start }, { a, v -> a.copy(start = v) }),
    PROMINENCE("prominence", true, { it.prominence }, { a, v -> a.copy(prominence = v) }),
    RESOLVED_AT("resolved_at", true, { it.resolvedAt }, { a, v -> a.copy(resolvedAt = v) }),
    CANCELED_AT("canceled_at", true, { it.canceledAt }, { a, v -> a.copy(canceledAt = v) }),
    REACTIVATED_AT("reactivated_at", true, { it.reactivatedAt }, { a, v -> a.copy(reactivatedAt = v) });

    companion object {
        private val byKey = entries.associateBy { it.key }

        /** The attribute for a directive key (`resolved_at`), or null for a non-task property. */
        fun of(key: String): TaskAttribute? = byKey[key]
    }
}
