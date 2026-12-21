package org.alkaline.taskbrain.ui.currentnote

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Whether the user is interacting with the note — a finger down, or a scroll/fling in progress — so
 * background work that costs whole frames can wait it out. Building a large view's embedded editors
 * costs ~120ms a frame on a Galaxy A06 (debug); doing it under a scroll made scrolling stutter.
 */
class EditorInteraction(private val now: () -> Long = SystemClock::uptimeMillis) {
    /** Set by the editor's scroll container (NoteTextField). */
    val scrolling = MutableStateFlow(false)

    /** Uptime the user last became idle; null while busy. Maintained by [observe]. */
    private val idleSince = MutableStateFlow<Long?>(0L)

    /** Tracks [fingerDown] + [scrolling] for [awaitIdle]; run for the screen's lifetime. */
    suspend fun observe(fingerDown: StateFlow<Boolean>?) {
        val busy = if (fingerDown == null) scrolling else combine(fingerDown, scrolling) { down, scroll -> down || scroll }
        busy.collect { isBusy -> idleSince.value = if (isBusy) null else now() }
    }

    /**
     * Returns once the user has been idle for [SETTLE_MS] — at once when they haven't touched the
     * note recently. A bare "not busy right now" let work slip into the gaps between swipes, so each
     * new gesture started under a frame of it.
     */
    suspend fun awaitIdle() {
        while (true) {
            val since = idleSince.value ?: idleSince.first { it != null }!!
            val remaining = SETTLE_MS - (now() - since)
            if (remaining <= 0) return
            delay(remaining)
        }
    }

    internal companion object {
        const val SETTLE_MS = 600L
    }
}
