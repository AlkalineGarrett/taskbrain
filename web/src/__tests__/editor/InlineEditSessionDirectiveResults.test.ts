import { describe, it, expect } from 'vitest'
import { InlineEditSession } from '../../editor/InlineEditSession'
import { linesFromContent } from './inlineEditSessionTestHelpers'
import type { DirectiveResult } from '../../dsl/directives/DirectiveResult'

/**
 * The session-owned directive-results store (web parity for embedded directive
 * edit/refresh — before this, embedded results were computed only in
 * ViewDirectiveRenderer's parent memo, which a session-local edit couldn't update).
 *
 * Load-bearing contract, pinned here:
 *  - `seedDirectiveResults(source)` adopts the parent's per-note computation as the
 *    baseline, but is a NO-OP when handed the SAME source object again (so a re-render
 *    doesn't clobber a just-applied edit/refresh override) — and DOES replace the
 *    baseline for a genuinely new source (an external change re-executed the `{view}`).
 *  - `updateDirectiveResult(key, result)` overrides exactly one entry.
 */
const result = (tag: string): DirectiveResult => ({
  result: null,
  executedAt: null,
  error: tag,
  warning: null,
  collapsed: true,
})

describe('InlineEditSession directive-results store', () => {
  const session = () => new InlineEditSession('n1', linesFromContent('n1', '{r} hi'))

  it('seeds the display baseline from the parent computation', () => {
    const s = session()
    s.seedDirectiveResults(new Map([['k', result('base')]]))
    expect(s.directiveResults.get('k')?.error).toBe('base')
  })

  it('re-seeding the SAME source object is a no-op, preserving an override', () => {
    const s = session()
    const src = new Map([['k', result('base')]])
    s.seedDirectiveResults(src)
    s.updateDirectiveResult('k', result('edited'))
    // A subsequent render re-seeds with the identical source ref — must NOT clobber.
    s.seedDirectiveResults(src)
    expect(s.directiveResults.get('k')?.error).toBe('edited')
  })

  it('a NEW source object replaces the baseline, discarding a stale override', () => {
    const s = session()
    s.seedDirectiveResults(new Map([['k', result('base')]]))
    s.updateDirectiveResult('k', result('edited'))
    // External change → fresh parent computation (new Map) supersedes the override.
    s.seedDirectiveResults(new Map([['k', result('fresh')]]))
    expect(s.directiveResults.get('k')?.error).toBe('fresh')
  })

  it('updateDirectiveResult overrides one entry and leaves others intact', () => {
    const s = session()
    s.seedDirectiveResults(new Map([['a', result('A')], ['b', result('B')]]))
    s.updateDirectiveResult('a', result('A2'))
    expect(s.directiveResults.get('a')?.error).toBe('A2')
    expect(s.directiveResults.get('b')?.error).toBe('B')
  })

  it('seeding undefined yields an empty store', () => {
    const s = session()
    s.seedDirectiveResults(undefined)
    expect(s.directiveResults.size).toBe(0)
  })
})
