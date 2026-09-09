import { useState } from 'react'
import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { DirectiveEditingContext } from '@/editor/DirectiveEditingContext'
import { DirectiveLineContent } from '@/components/DirectiveLineContent'
import { directiveHash, directiveKey } from '@/dsl/directives/DirectiveFinder'

describe('directive occurrence editing', () => {
  it('opens only the clicked occurrence and uses occurrence identity for confirm, cache identity for refresh', () => {
    const edit = vi.fn()
    const refresh = vi.fn()
    function Fixture() {
      const [editingKey, setEditingKey] = useState<string | null>(null)
      return <DirectiveEditingContext.Provider value={{ editingKey, setEditingKey }}>
        {['a', 'b'].map(id => <div key={id} data-testid={id}>
          <DirectiveLineContent content="{1} {1}" lineId={id} results={new Map()} onDirectiveEdit={edit} onDirectiveRefresh={refresh} />
        </div>)}
      </DirectiveEditingContext.Provider>
    }
    render(<Fixture />)
    fireEvent.click(within(screen.getByTestId('b')).getAllByTitle('{1}')[1]!)
    expect(screen.getAllByRole('textbox')).toHaveLength(1)
    expect(within(screen.getByTestId('a')).queryByRole('textbox')).toBeNull()
    fireEvent.click(screen.getByTitle('Refresh'))
    expect(refresh).toHaveBeenCalledWith(directiveHash('{1}'), '{1}')
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '2' } })
    fireEvent.click(screen.getByTitle('Refresh'))
    expect(edit).toHaveBeenCalledWith(directiveKey('b', 4), '{2}')
    expect(refresh).toHaveBeenLastCalledWith(directiveHash('{2}'), '{2}')
    expect(screen.getAllByRole('textbox')).toHaveLength(1)
    fireEvent.click(screen.getByTitle('Confirm'))
    expect(edit).toHaveBeenCalledWith(directiveKey('b', 4), '{2}')
  })
})
