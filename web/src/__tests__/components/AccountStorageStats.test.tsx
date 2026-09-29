import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { AccountStorageStats } from '@/components/AccountStorageStats'

const io = vi.hoisted(() => ({
  user: { uid: 'me' } as { uid: string } | null,
  auth: { currentUser: { uid: 'me' } as { uid: string } | null },
  measure: vi.fn(), reader: vi.fn(() => ({})), db: vi.fn(async () => ({})),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: io.user }) }))
vi.mock('@/firebase/config', () => ({ auth: io.auth, getDbAsync: io.db }))
vi.mock('@/data/FirestoreAccountStats', async importOriginal => ({
  ...await importOriginal<typeof import('@/data/FirestoreAccountStats')>(),
  measureAccount: io.measure, firestoreInventoryReader: io.reader,
}))
beforeEach(() => {
  io.user = { uid: 'me' }; io.auth.currentUser = io.user
  io.measure.mockReset(); io.reader.mockClear(); io.db.mockReset().mockResolvedValue({})
})
afterEach(() => vi.restoreAllMocks())

it('does no reads on mount and shows count, bytes and measurement time after an explicit calculation', async () => {
  io.measure.mockResolvedValue({ documentCount: 12, documentBytes: 1024, measuredAt: 1000 })
  render(<AccountStorageStats />)
  expect(io.db).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', { name: 'Calculate' }))
  expect(await screen.findByText('12')).toBeTruthy()
  expect(screen.getByText('1 KiB (1,024 bytes)')).toBeTruthy()
  expect(screen.getByText(/Measured/)).toBeTruthy()
  expect(io.measure).toHaveBeenCalledWith({}, 'me', expect.any(Function))
})

it('prevents duplicate scans and shows failures without partial totals', async () => {
  let reject!: (error: Error) => void
  io.measure.mockReturnValue(new Promise((_, fail) => { reject = fail }))
  render(<AccountStorageStats />)
  const button = screen.getByRole('button', { name: 'Calculate' })
  fireEvent.click(button); fireEvent.click(button)
  await waitFor(() => expect(io.measure).toHaveBeenCalledTimes(1))
  await act(async () => reject(new Error('permission-denied')))
  expect(screen.getByRole('alertdialog').textContent).toContain('permission-denied')
  expect(screen.getAllByText('Not measured')).toHaveLength(2)
  expect(screen.getByRole('button', { name: 'Calculate' })).not.toBeDisabled()
})

it('does not reveal an old account result after switching accounts', async () => {
  let resolve!: (value: unknown) => void
  io.measure.mockReturnValue(new Promise(done => { resolve = done }))
  const view = render(<AccountStorageStats />)
  fireEvent.click(screen.getByRole('button', { name: 'Calculate' }))
  await waitFor(() => expect(io.measure).toHaveBeenCalledTimes(1))
  io.user = { uid: 'other' }; io.auth.currentUser = io.user
  view.rerender(<AccountStorageStats />)
  await act(async () => resolve({ documentCount: 123, documentBytes: 999, measuredAt: 1000 }))
  expect(screen.queryByText('123')).toBeNull()
  expect(screen.getAllByText('Not measured')).toHaveLength(2)
})

it('disables calculation while signed out', () => {
  io.user = null; io.auth.currentUser = null
  render(<AccountStorageStats />)
  expect(screen.getByRole('button', { name: 'Calculate' })).toBeDisabled()
})

it('shows progress and cancels a pending connection without displaying an error', async () => {
  io.db.mockReturnValue(new Promise(() => {}))
  render(<AccountStorageStats />)
  fireEvent.click(screen.getByRole('button', { name: 'Calculate' }))
  expect(screen.getByRole('status').textContent).toBe('Connecting…')
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
  await waitFor(() => expect(screen.getByRole('button', { name: 'Calculate' })).not.toBeDisabled())
  expect(screen.queryByRole('alertdialog')).toBeNull()
  expect(io.measure).not.toHaveBeenCalled()
})
