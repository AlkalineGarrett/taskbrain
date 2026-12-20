import { BandCaret } from '@/components/BandCaret'
import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { Auth } from 'firebase/auth'
import type { Firestore } from 'firebase/firestore'
import { displaySettingsStore } from '@/data/DisplaySettingsStore'
import { noteStore } from '@/data/NoteStore'
import { EditorState } from '@/editor/EditorState'
import { EditorController } from '@/editor/EditorController'
import { useCompletedLineDisplay } from '@/hooks/useCompletedLineDisplay'
import { CompletedPlaceholderRow } from '@/components/CompletedPlaceholderRow'

const io = vi.hoisted(() => ({
  authChanged: vi.fn((_auth: unknown, _callback: unknown) => vi.fn()),
  setDoc: vi.fn(async () => {}),
  onSnapshot: vi.fn(() => vi.fn()),
}))
vi.mock('firebase/auth', async importOriginal => ({ ...await importOriginal<typeof import('firebase/auth')>(), onAuthStateChanged: io.authChanged }))
vi.mock('firebase/firestore', async importOriginal => ({
  ...await importOriginal<typeof import('firebase/firestore')>(),
  doc: (_db: unknown, ...path: string[]) => path.join('/'),
  onSnapshot: io.onSnapshot, setDoc: io.setDoc,
}))
afterEach(() => { act(() => displaySettingsStore.clearAccount()); vi.restoreAllMocks() })

it('caret clicks update the rendered band after delayed sign-in, without changing content or waiting for sync', async () => {
  vi.spyOn(noteStore, 'getBranch').mockReturnValue(undefined)
  const auth = { currentUser: null } as Auth
  displaySettingsStore.attach({} as Firestore, auth)
  const authCallback = io.authChanged.mock.calls.at(-1)![1] as (user: { uid: string } | null) => void
  const state = new EditorState()
  state.initFromNoteLines([
    { text: 'Title', branchIds: ['root'] },
    { text: '☐ Deferred {.prominence: "hidden"}', branchIds: ['task'], parentBranchId: 'root' },
  ])
  const controller = new EditorController(state)
  const original = state.text
  // A pending server acknowledgement must not delay the optimistic display update.
  io.setDoc.mockImplementation(() => new Promise(() => {}))
  function Fixture() {
    const display = useCompletedLineDisplay(state, controller)
    return <>{display.displayItems.map(item => {
      const index = item.type === 'visible' ? item.realIndex : item.startIndex
      const header = display.bandHeaders.get(index)
      return <div key={index}>
        {item.type === 'placeholder' && <CompletedPlaceholderRow
          count={item.count} scheduled indentLevel={0} isSelected={false} branchIdText=""
          onGutterDragStart={() => {}} onGutterDragUpdate={() => {}}
          onToggle={() => display.expandBand(index, index)} />}
        {header && <BandCaret band={header.band} expanded onToggle={() => state.setBandCollapsed(index, true, header.band)} />}
        {item.type === 'visible' && <span>{state.lines[index]!.text}</span>}
      </div>
    })}</>
  }
  render(<Fixture />)
  act(() => authCallback({ uid: 'restored-user' }))
  expect(screen.queryByText('☐ Deferred {.prominence: "hidden"}')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'Expand hidden band' }))
  expect(screen.getByText('☐ Deferred {.prominence: "hidden"}')).toBeInTheDocument()
  fireEvent.click(screen.getByRole('button', { name: 'Collapse hidden band' }))
  expect(screen.queryByText('☐ Deferred {.prominence: "hidden"}')).toBeNull()
  expect(screen.getByRole('button', { name: 'Expand hidden band' })).toHaveAttribute('aria-expanded', 'false')
  fireEvent.click(screen.getByRole('button', { name: 'Expand hidden band' }))
  expect(screen.getByText('☐ Deferred {.prominence: "hidden"}')).toBeInTheDocument()
  expect(screen.queryByText('(1 hidden)')).toBeNull()
  expect(screen.getByRole('button', { name: 'Collapse hidden band' })).toHaveAttribute('aria-expanded', 'true')
  expect(state.text).toBe(original)
  expect(io.setDoc).toHaveBeenLastCalledWith('users/restored-user/displaySettings/default/contexts/root', { root: { hidden: 'expanded' } }, { merge: true })
})
