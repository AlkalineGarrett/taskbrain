import { readFileSync } from 'fs'
import { resolve } from 'path'
import { describe, expect, it } from 'vitest'
import { classifyError } from '@/dsl/cache/DirectiveError'

// Shared with Android (DirectiveErrorClassificationTest.kt): both platforms must classify
// every message the same way, since classification decides cache-vs-retry.
const { cases } = JSON.parse(readFileSync(resolve(__dirname, '../../../../dsl-conformance/error-classification.json'), 'utf-8')) as
  { cases: { message: string; kind: string; deterministic: boolean }[] }

describe('directive error classification (shared corpus)', () => {
  it('has cases', () => expect(cases.length).toBeGreaterThan(0))
  it.each(cases)('$message -> $kind', ({ message, kind, deterministic }) => {
    const error = classifyError(message)
    expect([error.kind, error.isDeterministic]).toEqual([kind, deterministic])
  })
})
