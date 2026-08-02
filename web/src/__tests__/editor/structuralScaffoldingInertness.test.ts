import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import type { EditorController } from '../../editor/EditorController'

/**
 * Phase 6 SAFETY INVARIANT: during dual-write, tabs are the authoritative
 * representation — `planSave` and render both read them, and `parentBranchId` is
 * scaffolding. The whole "a drift is a signal, not data loss" claim rests on that
 * scaffolding being **inert**: no user-visible behavior, and nothing that reaches
 * Firestore, may depend on the value of `parentBranchId`.
 *
 * These tests enforce it by corrupting every pointer and asserting the observable
 * result (line text, i.e. the tabs that get saved) is byte-identical to a clean
 * run. Two corruption shapes, because they push the one consumer opposite ways:
 *   - all-distinct  → no two lines look like siblings
 *   - all-identical → every line looks like a sibling of every other
 *
 * If this ever fails, a drifted pointer can change what gets saved, and the
 * real-data diagnostic is no longer safe to run on real notes.
 */
function corruptDistinct(c: EditorController): void {
  c.state.lines.forEach((l, i) => { l.parentBranchId = `__drift_${i}__` })
}

function corruptIdentical(c: EditorController): void {
  c.state.lines.forEach((l) => { l.parentBranchId = '__drift_same__' })
}

/** Runs `op` on a fresh controller, optionally corrupting pointers first. */
function textsAfter(
  build: () => EditorController,
  op: (c: EditorController) => void,
  corrupt?: (c: EditorController) => void,
): string[] {
  const c = build()
  corrupt?.(c)
  op(c)
  return c.state.lines.map((l) => l.text)
}

/** Asserts an op's saved shape (line text = tabs) ignores pointer corruption. */
function expectInert(
  name: string,
  build: () => EditorController,
  op: (c: EditorController) => void,
): void {
  const clean = textsAfter(build, op)
  expect(textsAfter(build, op, corruptDistinct), `${name}: distinct-pointer corruption changed saved text`).toEqual(clean)
  expect(textsAfter(build, op, corruptIdentical), `${name}: identical-pointer corruption changed saved text`).toEqual(clean)
}

describe('Phase 6 scaffolding inertness — parentBranchId must not affect saved text', () => {
  it('indent under a real previous sibling', () => {
    expectInert(
      'indent with sibling',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'A', branchIds: ['a'] },
        { text: 'B', branchIds: ['b'] },
      ),
      (c) => {
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.indentInternal()
      },
    )
  })

  it('indent of a first child (must stay a no-op)', () => {
    expectInert(
      'first-child indent',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'A', branchIds: ['a'] },
      ),
      (c) => {
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        c.state.indentInternal()
      },
    )
  })

  it('unindent', () => {
    expectInert(
      'unindent',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'A', branchIds: ['a'] },
        { text: '\tB', branchIds: ['b'] },
      ),
      (c) => {
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.state.unindentInternal()
      },
    )
  })

  it('move down', () => {
    expectInert(
      'moveDown',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'A', branchIds: ['a'] },
        { text: '\tA1', branchIds: ['a1'] },
        { text: 'B', branchIds: ['b'] },
      ),
      (c) => {
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.moveDown()
      },
    )
  })

  it('split', () => {
    expectInert(
      'splitLine',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'Parent', branchIds: ['p'] },
        { text: '\tC', branchIds: ['c'] },
      ),
      (c) => {
        c.state.focusedLineIndex = 1
        c.state.lines[1]!.cursorPosition = 2
        c.splitLine(c.state.lines[1]!.effectiveId)
      },
    )
  })

  it('merge to previous line', () => {
    expectInert(
      'mergeToPreviousLine',
      () => controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'P', branchIds: ['p'] },
        { text: '\tC', branchIds: ['c'] },
      ),
      (c) => { c.mergeToPreviousLine(1) },
    )
  })

  it('sort completed to bottom', () => {
    expectInert(
      'sortCompletedToBottom',
      () => controllerWith(
        { text: 'parent', branchIds: ['p'] },
        { text: 'a', branchIds: ['a'] },
        { text: '☑ b', branchIds: ['b'] },
        { text: 'c', branchIds: ['c'] },
      ),
      (c) => { c.sortCompletedToBottom() },
    )
  })
})
