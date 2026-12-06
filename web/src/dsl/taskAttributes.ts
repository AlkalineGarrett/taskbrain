import type { TaskAttrs } from './taskConfig'

/**
 * The task-scheduling attributes (`{.due: …}` etc.; docs/unified-schedule.md): the ONE list of
 * them. Recognition (inert setProperty), extraction into `TaskAttrs`, the stored `attrs` bag,
 * display validation and occurrence advancement all derive from this table, so adding an
 * attribute is one row here plus its `TaskAttrs` field (the compile check below enforces both).
 *
 * `perOccurrence`: belongs to one occurrence of a recurring task and is cleared when the task
 * advances to its next occurrence. Mirrors Android `TaskAttributes`.
 */
export const TASK_ATTRIBUTES = [
  { key: 'due', field: 'due', perOccurrence: false },
  { key: 'start', field: 'start', perOccurrence: false },
  { key: 'prominence', field: 'prominence', perOccurrence: true },
  { key: 'resolved_at', field: 'resolvedAt', perOccurrence: true },
  { key: 'canceled_at', field: 'canceledAt', perOccurrence: true },
  { key: 'reactivated_at', field: 'reactivatedAt', perOccurrence: true },
] as const satisfies readonly { key: string; field: keyof TaskAttrs; perOccurrence: boolean }[]

export type TaskAttribute = (typeof TASK_ATTRIBUTES)[number]
export type TaskAttributeKey = TaskAttribute['key']

// Every TaskAttrs field has a row.
type Unlisted = Exclude<keyof TaskAttrs, TaskAttribute['field']>
const everyFieldListed: [Unlisted] extends [never] ? true : Unlisted = true
void everyFieldListed

const byKey = new Map<string, TaskAttribute>(TASK_ATTRIBUTES.map((a) => [a.key, a]))

/** The attribute for a directive key (`resolved_at`), or undefined for a non-task property. */
export function taskAttribute(key: string): TaskAttribute | undefined {
  return byKey.get(key)
}
