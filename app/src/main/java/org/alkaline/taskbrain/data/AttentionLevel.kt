package org.alkaline.taskbrain.data

/**
 * A task's attention level — the codomain of the unified schedule model
 * (`docs/unified-schedule.md`). A task's demand on your attention over time is a
 * step-function whose values are these six ordered levels.
 *
 * The order is meaningful (`HIDDEN < DIMMED < NORMAL < DEVICE_TOP_N <
 * DEVICE_BLEED < DEVICE_ALARM`); compare with `<` / `>` (enums are `Comparable`
 * by declaration order). The boundary is **NORMAL**:
 *
 *  - **render tier** (`<= NORMAL`): a pure render state, computed cross-platform
 *    from `now` with no runner. See [isRenderTier].
 *  - **device tier** (`> NORMAL`): escapes the app onto device / OS surfaces and
 *    needs an OS wake-up to escalate (Android for the proactive part). See
 *    [isDeviceTier]. The three device levels replace the old alarm presentation
 *    stages (NOTIFICATION / LOCK_SCREEN / SOUND_ALARM).
 *
 * [serialized] is the canonical text form (for `{.prominence: "..."}` attributes
 * and history records); it round-trips via [fromSerialized]. Phase 0 primitive —
 * pure, wired to nothing.
 *
 * Cross-platform mirror: web/src/data/AttentionLevel.ts.
 */
enum class AttentionLevel(val serialized: String) {
    HIDDEN("hidden"),
    DIMMED("dimmed"),
    NORMAL("normal"),
    DEVICE_TOP_N("device_top_n"),
    DEVICE_BLEED("device_bleed"),
    DEVICE_ALARM("device_alarm");

    /** `> NORMAL` — escalates onto device / OS surfaces; needs a runner to fire. */
    val isDeviceTier: Boolean get() = this > NORMAL

    /** `<= NORMAL` — a pure render state, a function of `now`; no runner needed. */
    val isRenderTier: Boolean get() = this <= NORMAL

    companion object {
        private val BY_SERIALIZED = entries.associateBy { it.serialized }

        /** Parse the canonical text form; null for an unknown string. */
        fun fromSerialized(value: String): AttentionLevel? = BY_SERIALIZED[value]
    }
}
