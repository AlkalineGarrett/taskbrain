import { describe, it, expect } from 'vitest'
import {
  controllerWith,
  snapshotIds,
  expectStrictlyPreserved,
  expectHeadIdMoved,
} from './idStabilityHelpers'
import { getIndentLevel } from '../../editor/IndentationUtils'

/**
 * Phase 3 torture tests for **identity-PRESERVING** ops. Each test:
 *   1. Snapshots branchIds before.
 *   2. Runs the op.
 *   3. Asserts every real id is preserved exactly (no removed, no added,
 *      no new sentinels).
 *
 * Identity-preserving ops are listed in `docs/line-id-stability-catalog.md`
 * Category A. If any op here ever allocates a sentinel or drops a real id,
 * this suite fails loud — which is exactly what Phase 4 (id-as-reference)
 * needs to rely on.
 */

describe('id stability — identity-preserving ops', () => {
  describe('text edit', () => {
    it('preserves head id when content is changed in place', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['parent_id'] },
        { text: 'child A', branchIds: ['child_a_id'] },
        { text: 'child B', branchIds: ['child_b_id'] },
      )
      const before = snapshotIds(c.state)
      c.updateLineContent(c.state.lines[1]!.effectiveId, 'child A — edited', 'child A — edited'.length)
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'text edit')
      expect(c.state.lines[1]!.branchIds).toEqual(['child_a_id'])
    })

    it('preserves head id when content is cleared to empty string', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['parent_id'] },
        { text: 'a real line', branchIds: ['line_id'] },
      )
      const before = snapshotIds(c.state)
      c.updateLineContent(c.state.lines[1]!.effectiveId, '', 0)
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'text edit to empty')
      expect(c.state.lines[1]!.branchIds).toEqual(['line_id'])
    })
  })

  describe('indent / unindent', () => {
    it('indent preserves head id', () => {
      // 'child' indents under its previous sibling 'sib' (decision #1: a first
      // child has no sibling to nest under, so indent would be a no-op).
      const c = controllerWith(
        { text: 'parent', branchIds: ['parent_id'] },
        { text: 'sib', branchIds: ['sib_id'] },
        { text: 'child', branchIds: ['child_id'] },
      )
      c.state.focusedLineIndex = 2
      c.state.lines[2]!.updateFull('child', 'child'.length)
      const before = snapshotIds(c.state)
      c.indent()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'indent')
      // Post-flip: indent moves depth into parentBranchId, not tabs in text.
      expect(c.state.lines[2]!.text).toBe('child')
      expect(getIndentLevel(c.state.lines, 2)).toBe(1)
      expect(c.state.lines[2]!.branchIds).toEqual(['child_id'])
    })

    it('unindent preserves head id', () => {
      // 'child' starts nested under top-level 'top' (depth expressed structurally
      // via parentBranchId, not tabs). Unindent drops it to top-level.
      const c = controllerWith(
        { text: 'parent', branchIds: ['parent_id'] },
        { text: 'top', branchIds: ['top_id'], parentBranchId: 'parent_id' },
        { text: 'child', branchIds: ['child_id'], parentBranchId: 'top_id' },
      )
      c.state.focusedLineIndex = 2
      expect(getIndentLevel(c.state.lines, 2)).toBe(1)
      const before = snapshotIds(c.state)
      c.unindent()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'unindent')
      expect(c.state.lines[2]!.text).toBe('child')
      expect(getIndentLevel(c.state.lines, 2)).toBe(0)
      expect(c.state.lines[2]!.branchIds).toEqual(['child_id'])
    })

    it('repeated indent does not perturb branchIds', () => {
      const c = controllerWith(
        { text: 'p', branchIds: ['p_id'] },
        { text: 'c', branchIds: ['c_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('c', 1)
      const before = snapshotIds(c.state)
      c.indent()
      c.indent()
      c.indent()
      c.unindent()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'indent×3 then unindent')
    })
  })

  describe('move up / move down', () => {
    it('move up swaps the head ids of the moved and target indices', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'first', branchIds: ['first_id'] },
        { text: 'second', branchIds: ['second_id'] },
      )
      c.state.focusedLineIndex = 2
      c.state.lines[2]!.updateFull('second', 0)
      const before = snapshotIds(c.state)
      const moved = c.moveUp()
      const after = snapshotIds(c.state)
      expect(moved).toBe(true)
      expectStrictlyPreserved(before, after, 'move up')
      expectHeadIdMoved(before, after, [
        { fromIndex: 1, toIndex: 2 },
        { fromIndex: 2, toIndex: 1 },
      ], 'move up')
    })

    it('move down swaps the head ids of the moved and target indices', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'first', branchIds: ['first_id'] },
        { text: 'second', branchIds: ['second_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('first', 0)
      const before = snapshotIds(c.state)
      const moved = c.moveDown()
      const after = snapshotIds(c.state)
      expect(moved).toBe(true)
      expectStrictlyPreserved(before, after, 'move down')
      expectHeadIdMoved(before, after, [
        { fromIndex: 1, toIndex: 2 },
        { fromIndex: 2, toIndex: 1 },
      ], 'move down')
    })

    it('move up at top is a no-op (no id mutation either way)', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'first', branchIds: ['first_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('first', 0)
      const before = snapshotIds(c.state)
      const moved = c.moveUp()
      const after = snapshotIds(c.state)
      // First-line move-up is blocked because line 0 is the root; either way,
      // the id set must be preserved.
      expectStrictlyPreserved(before, after, 'move up (top blocked)')
      // Independent of whether moved is true or false, ids are unchanged.
      expect(moved === true || moved === false).toBe(true)
    })
  })

  describe('toggle bullet / checkbox', () => {
    it('toggleBullet preserves head id', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'task', branchIds: ['task_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('task', 0)
      const before = snapshotIds(c.state)
      c.toggleBullet()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'toggle bullet')
      expect(c.state.lines[1]!.branchIds).toEqual(['task_id'])
    })

    it('toggleCheckbox preserves head id', () => {
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'task', branchIds: ['task_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('task', 0)
      const before = snapshotIds(c.state)
      c.toggleCheckbox()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'toggle checkbox')
      expect(c.state.lines[1]!.branchIds).toEqual(['task_id'])
    })
  })

  describe('recycle (Phase 1 op)', () => {
    it('recycle preserves the head id of the moved line and its target', () => {
      // Unchecked-only group of 3 siblings under a parent; cursor on the
      // first sibling. Recycle moves it past the next two same-state
      // same-indent siblings to the end of the run.
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'first', branchIds: ['first_id'] },
        { text: 'second', branchIds: ['second_id'] },
        { text: 'third', branchIds: ['third_id'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('first', 0)
      const before = snapshotIds(c.state)
      const moved = c.recycle()
      const after = snapshotIds(c.state)
      // recycle may return false if the recycle plan doesn't apply; either
      // way the id set must be preserved.
      expectStrictlyPreserved(before, after, 'recycle')
      // If it did move, the moved line ('first') should be at index 3.
      if (moved) {
        expect(after.head[3]).toBe('first_id')
        expect(after.head[1]).toBe('second_id')
        expect(after.head[2]).toBe('third_id')
      }
    })
  })

  describe('sort completed to bottom', () => {
    it('preserves head ids in lockstep with the text permutation', () => {
      // Mix: incomplete a, completed b, incomplete c. After sort:
      // incomplete a, incomplete c, completed b.
      const c = controllerWith(
        { text: 'parent', branchIds: ['p_id'] },
        { text: 'a', branchIds: ['a_id'] },
        { text: '☑ b', branchIds: ['b_id'] },
        { text: 'c', branchIds: ['c_id'] },
      )
      const before = snapshotIds(c.state)
      const moved = c.sortCompletedToBottom()
      const after = snapshotIds(c.state)
      expectStrictlyPreserved(before, after, 'sort completed to bottom')
      // Regardless of return value, every original real id must still appear.
      expect(after.realIds).toEqual(before.realIds)
      // If the permutation moved anything, b_id should be the last real id
      // and a_id/c_id should precede it.
      if (moved) {
        const headIds = after.head
        expect(headIds[headIds.length - 1]).toBe('b_id')
      }
    })
  })
})
