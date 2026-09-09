package org.alkaline.taskbrain.ui.currentnote

import kotlinx.coroutines.delay

/** Wait for wall time, rechecking periodically for clock adjustments. Cancellation is cooperative. */
internal suspend fun awaitWallClockDeadline(deadline: Long, now: () -> Long = System::currentTimeMillis) {
    while (true) {
        val remaining = deadline - now()
        if (remaining <= 0) return
        delay(remaining.coerceAtMost(60_000L))
    }
}
