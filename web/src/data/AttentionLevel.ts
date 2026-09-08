/**
 * A task's attention level — the codomain of the unified schedule model
 * (`docs/unified-schedule.md`). A task's demand on your attention over time is a
 * step-function whose values are these six ordered levels.
 *
 * The numeric values encode the order (`Hidden < Dimmed < Normal < DeviceTopN <
 * DeviceBleed < DeviceAlarm`); compare with `<` / `>`. The boundary is
 * **Normal**:
 *
 * - **render tier** (`<= Normal`): a pure render state, computed cross-platform from `now` with no runner.
 *
 * `serializeAttentionLevel` is the canonical text form (for `{.prominence: "..."}`
 * attributes and history records); it round-trips via `attentionLevelFromSerialized`.
 * Pure attention-level primitive shared by task parsing and schedule mapping.
 *
 * Cross-platform mirror: app/src/main/java/org/alkaline/taskbrain/data/AttentionLevel.kt.
 */
export enum AttentionLevel {
  Hidden = 0,
  Dimmed = 1,
  Normal = 2,
  DeviceTopN = 3,
  DeviceBleed = 4,
  DeviceAlarm = 5,
}

/** `> Normal` — escalates onto device / OS surfaces; needs a runner to fire. */
export function isDeviceTier(level: AttentionLevel): boolean {
  return level > AttentionLevel.Normal
}

/** `<= Normal` — a pure render state, a function of `now`; no runner needed. */
export function isRenderTier(level: AttentionLevel): boolean {
  return level <= AttentionLevel.Normal
}

const SERIALIZED: Record<AttentionLevel, string> = {
  [AttentionLevel.Hidden]: 'hidden',
  [AttentionLevel.Dimmed]: 'dimmed',
  [AttentionLevel.Normal]: 'normal',
  [AttentionLevel.DeviceTopN]: 'device_top_n',
  [AttentionLevel.DeviceBleed]: 'device_bleed',
  [AttentionLevel.DeviceAlarm]: 'device_alarm',
}

const BY_SERIALIZED: Record<string, AttentionLevel> = Object.fromEntries(
  (Object.entries(SERIALIZED) as [string, string][]).map(([k, v]) => [v, Number(k) as AttentionLevel]),
)

/** The canonical text form — e.g. `AttentionLevel.DeviceTopN` → `"device_top_n"`. */
export function serializeAttentionLevel(level: AttentionLevel): string {
  return SERIALIZED[level]
}

/** Parse the canonical text form; undefined for an unknown string. */
export function attentionLevelFromSerialized(value: string): AttentionLevel | undefined {
  return BY_SERIALIZED[value]
}
