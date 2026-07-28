import type { ReactNode } from 'react'
import { useAuth } from '@/hooks/useAuth'
import { LoginScreen } from '@/screens/LoginScreen'
import { getCachedUid } from '@/firebase/authCache'
import { LOADING } from '@/strings'

export function ProtectedRoute({ children }: { children: ReactNode }) {
  const { user, loading } = useAuth()

  if (loading) {
    // Optimistic paint: if the last session left a cached uid, render the app
    // immediately against the local cache instead of blocking on Firebase auth
    // restoration. NoteStore does the matching optimistic cache hydrate. If
    // auth then resolves signed-out, `loading` flips false with `user` null and
    // we fall through to LoginScreen below (and NoteStore discards the hydrate).
    if (getCachedUid()) {
      return <>{children}</>
    }
    return <div className="loading">{LOADING}</div>
  }

  if (!user) {
    return <LoginScreen />
  }

  return <>{children}</>
}
