/**
 * Persists the last-known signed-in userId so cold start can hydrate the local
 * Firestore cache (a query that needs only the uid for its filter, not a live
 * auth token) before Firebase Auth finishes restoring the session. Written on
 * every auth state change; read at boot by NoteStore.attach and ProtectedRoute.
 *
 * This is an optimistic paint hint only — the network pull, signal listener,
 * and all writes still wait for real auth. If auth resolves signed-out, the
 * optimistic hydrate is discarded and the login screen shows.
 */
const LAST_UID_KEY = 'lastKnownUid'

export function getCachedUid(): string | null {
  try {
    return localStorage.getItem(LAST_UID_KEY)
  } catch {
    return null
  }
}

export function setCachedUid(uid: string | null): void {
  try {
    if (uid) localStorage.setItem(LAST_UID_KEY, uid)
    else localStorage.removeItem(LAST_UID_KEY)
  } catch {
    /* localStorage unavailable (private mode / disabled) — optimistic paint
       just won't kick in; correctness is unaffected. */
  }
}
