import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { DirectiveChip } from '@/components/DirectiveChip'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'

// A resolved button directive (serialized ButtonVal — see DslValue.serializeValue).
const buttonResult: DirectiveResult = {
  result: { type: 'button', value: { label: 'Run it' } },
  executedAt: null,
  error: null,
  warning: null,
  collapsed: true,
}

describe('DirectiveChip button edit affordance (web ↔ Android parity)', () => {
  it('the pencil opens the edit path (onClick) without running the action', () => {
    const onClick = vi.fn()
    const onButtonClick = vi.fn()
    render(
      <DirectiveChip
        sourceText="{button(...)}"
        result={buttonResult}
        onClick={onClick}
        onButtonClick={onButtonClick}
      />,
    )
    // The pencil is a separate target from the button body (which runs the action).
    fireEvent.click(screen.getByLabelText('Edit button'))
    expect(onClick).toHaveBeenCalledTimes(1)
    expect(onButtonClick).not.toHaveBeenCalled()
  })

  it('clicking the button body runs the action, not the edit path', () => {
    const onClick = vi.fn()
    const onButtonClick = vi.fn().mockResolvedValue(undefined)
    render(
      <DirectiveChip
        sourceText="{button(...)}"
        result={buttonResult}
        onClick={onClick}
        onButtonClick={onButtonClick}
      />,
    )
    fireEvent.click(screen.getByText('▶ Run it'))
    expect(onButtonClick).toHaveBeenCalledTimes(1)
    expect(onClick).not.toHaveBeenCalled()
  })
})
