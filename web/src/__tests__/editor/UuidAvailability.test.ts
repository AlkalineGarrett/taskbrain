import { afterEach, expect, it, vi } from 'vitest'
import { EditorState } from '@/editor/EditorState'
import { LineState } from '@/editor/LineState'
import { DeletionSource, newDeletionBatchId } from '@/data/DeletionSource'

const cryptoWithOnlyRandomValues = { getRandomValues: globalThis.crypto.getRandomValues.bind(globalThis.crypto) }
afterEach(() => vi.unstubAllGlobals())

it('opens an editor and allocates stable distinct line identities without crypto.randomUUID', () => {
  vi.stubGlobal('crypto', cryptoWithOnlyRandomValues)
  const editor = new EditorState()
  expect(editor.lines.length).toBeGreaterThan(0)
  const first = new LineState('one')
  const second = new LineState('two')
  expect(first.tempId).not.toBe(second.tempId)
  expect(first.tempId).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
  const id = first.effectiveId
  first.text = 'edited'
  expect(first.effectiveId).toBe(id)
})

it('creates deletion batches without crypto.randomUUID, preserving the wire format', () => {
  vi.stubGlobal('crypto', cryptoWithOnlyRandomValues)
  const first = newDeletionBatchId(DeletionSource.WHOLE_NOTE)
  expect(first).toMatch(/^whole-note_[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
  expect(newDeletionBatchId(DeletionSource.WHOLE_NOTE)).not.toBe(first)
})
