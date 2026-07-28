import { describe, it, expect, beforeEach, vi } from 'vitest'
import { render, screen } from '@testing-library/react'

const { useAuthMock } = vi.hoisted(() => ({ useAuthMock: vi.fn() }))

vi.mock('@/hooks/useAuth', () => ({ useAuth: useAuthMock }))
vi.mock('@/screens/LoginScreen', () => ({ LoginScreen: () => <div>LOGIN SCREEN</div> }))
vi.mock('@/strings', () => ({ LOADING: 'Loading…' }))

import { ProtectedRoute } from '@/components/ProtectedRoute'

const CHILD = <div>PROTECTED CONTENT</div>

describe('ProtectedRoute — optimistic pre-auth render', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
  })

  it('renders children immediately while auth is loading IF a uid is cached', () => {
    localStorage.setItem('lastKnownUid', 'user-1')
    useAuthMock.mockReturnValue({ user: null, loading: true })
    render(<ProtectedRoute>{CHILD}</ProtectedRoute>)
    expect(screen.getByText('PROTECTED CONTENT')).toBeTruthy()
  })

  it('shows the loading state while auth is loading when there is no cached uid', () => {
    useAuthMock.mockReturnValue({ user: null, loading: true })
    render(<ProtectedRoute>{CHILD}</ProtectedRoute>)
    expect(screen.getByText('Loading…')).toBeTruthy()
    expect(screen.queryByText('PROTECTED CONTENT')).toBeNull()
  })

  it('falls to the login screen when auth resolves signed-out (even with a stale cached uid)', () => {
    localStorage.setItem('lastKnownUid', 'user-1')
    useAuthMock.mockReturnValue({ user: null, loading: false })
    render(<ProtectedRoute>{CHILD}</ProtectedRoute>)
    expect(screen.getByText('LOGIN SCREEN')).toBeTruthy()
    expect(screen.queryByText('PROTECTED CONTENT')).toBeNull()
  })

  it('renders children when auth resolves signed-in', () => {
    useAuthMock.mockReturnValue({ user: { uid: 'user-1' }, loading: false })
    render(<ProtectedRoute>{CHILD}</ProtectedRoute>)
    expect(screen.getByText('PROTECTED CONTENT')).toBeTruthy()
  })
})
