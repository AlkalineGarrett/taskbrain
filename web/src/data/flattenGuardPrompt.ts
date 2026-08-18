/**
 * Holds the current flatten-guard detection awaiting the user's decision, and routes
 * save failures into it. Mirror of the Android `FlattenGuardPrompt` state on
 * CurrentNoteViewModel. A module-level observable (like `flattenGuardStore`) so every
 * save site — main batch, inline session, unmount flush — can funnel into one dialog
 * regardless of which hook caught the error.
 */
import type { FlattenDetection } from './flattenGuard'
import { FlattenGuardAbortError } from './flattenGuard'

export interface FlattenGuardPromptState {
  detection: FlattenDetection
  /** Non-null only for the SAVE context: re-run the save bypassing the guard. */
  onSaveAnyway: (() => void) | null
}

class FlattenGuardPromptStore {
  private state: FlattenGuardPromptState | null = null
  private listeners = new Set<() => void>()

  show(detection: FlattenDetection, onSaveAnyway: (() => void) | null): void {
    // One dialog per note: if a prompt for the same note is already showing, keep it
    // (a single flatten action is detected at several points — live op, save, echo).
    if (this.state != null && this.state.detection.noteId === detection.noteId) return
    this.state = { detection, onSaveAnyway }
    this.notify()
  }

  dismiss(): void {
    this.state = null
    this.notify()
  }

  subscribe = (cb: () => void): (() => void) => {
    this.listeners.add(cb)
    return () => {
      this.listeners.delete(cb)
    }
  }

  getSnapshot = (): FlattenGuardPromptState | null => this.state

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const flattenGuardPromptStore = new FlattenGuardPromptStore()

/**
 * If `e` is a flatten-guard abort, open the prompt (with an optional save-anyway
 * retry) and return true (handled — the caller should NOT set a generic error).
 * Otherwise return false so the caller falls back to its normal error handling.
 */
export function handleFlattenSaveError(e: unknown, retryWithBypass: (() => void) | null): boolean {
  const detection = e instanceof FlattenGuardAbortError ? e.detection : null
  if (detection == null) return false
  flattenGuardPromptStore.show(detection, retryWithBypass)
  return true
}
