import { describe, it, expect } from 'vitest'
import { controllerWith } from './idStabilityHelpers'
import { resolveBranchIds } from '../../editor/resolveBranchIds'
import { isSentinelBranchId, isRealBranchId } from '../../data/BranchIdSentinel'
import { getIndentLevel } from '../../editor/IndentationUtils'

/**
 * Phase 6 characterization (editor layer). Post-flip (Phase 6 complete 2026-08-06)
 * regression pins for the editor operations the hierarchical-storage refactor
 * rewrote: depth now lives in `parentBranchId`, and `LineState.text` is tab-free.
 * They assert on the save-boundary projection (`resolveBranchIds` → NoteLine[]:
 * content + branchId), the structural indent level (`getIndentLevel`), branch-id
 * identity, and soft-delete tracking.
 *
 * Note the backspace-merge case feeds a line whose literal text is `\tA1` and
 * checks it survives an untouched-line merge verbatim — that's opaque content,
 * not depth encoding (depth would be in `parentBranchId`). The paste case asserts
 * tab-free content + structural indent levels, the post-flip representation.
 *
 * Cross-platform mirror: app/src/test/.../Phase6CharacterizationTest.kt.
 */
describe('Phase 6 characterization (editor layer)', () => {
  describe('backspace-merge of a line that has a child', () => {
    it('soft-deletes the merged line and leaves the child at its original indent (promotion happens at save)', () => {
      // Root (flush) / A (flush top-level item) / A1 (one tab, nested under A).
      const c = controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: 'A', branchIds: ['A'] },
        { text: '\tA1', branchIds: ['A1'] },
      )
      // Cursor at the start of line A, then backspace → merge A into Root.
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('A', 0)
      c.deleteBackward(c.state.lines[1]!.effectiveId)

      // Two lines remain: Root absorbed A's content; the child A1 is untouched.
      expect(c.state.lines).toHaveLength(2)
      expect(c.state.lines[0]!.text).toBe('RootA')
      expect(c.state.lines[0]!.branchIds[0]).toBe('root')
      // The child keeps its tab — the editor does NOT slurp it and does NOT
      // re-indent it. On save it reparents to Root (promotion); see the
      // save-layer test in NoteRepository.test.ts.
      expect(c.state.lines[1]!.text).toBe('\tA1')
      expect(c.state.lines[1]!.branchIds[0]).toBe('A1')

      // The merged-away line's id is tracked for soft-delete.
      const softDeleted = c.consumePendingSoftDeletes()
      expect(softDeleted.has('A')).toBe(true)

      // Save-boundary projection: Root keeps its id; A1 survives with its id.
      const noteLines = resolveBranchIds(
        c.state.lines.map((l) => l.text),
        c.state.lines.map((l) => l.branchIds),
      )
      expect(noteLines.map((n) => n.branchId)).toEqual(['root', 'A1'])
      expect(noteLines[1]!.content).toBe('\tA1')
    })
  })

  describe('multi-depth paste import', () => {
    it('assigns increasing depth to a tab-indented external block, anchored at the destination depth', () => {
      // Root + an empty top-level line to paste onto.
      const c = controllerWith(
        { text: 'Root', branchIds: ['root'] },
        { text: '', branchIds: ['empty'] },
      )
      c.state.focusedLineIndex = 1
      c.state.lines[1]!.updateFull('', 0)

      // External clipboard: a 3-level outline (tabs encode depth).
      c.paste('Item A\n\tItem B\n\t\tItem C')

      // Root is untouched; the three pasted lines land at depths 0/1/2. Post-flip,
      // text is tab-free — the imported indentation lives in parentBranchId, so
      // assert the structural indent levels rather than tabs in text.
      const texts = c.state.lines.map((l) => l.text)
      expect(texts).toEqual(['Root', 'Item A', 'Item B', 'Item C'])
      const levels = c.state.lines.map((_, i) => getIndentLevel(c.state.lines, i))
      expect(levels).toEqual([0, 0, 1, 2])

      // Root keeps its real id; pasted lines get fresh sentinels (no id reuse).
      expect(isRealBranchId(c.state.lines[0]!.branchIds[0]!)).toBe(true)
      expect(c.state.lines[0]!.branchIds[0]).toBe('root')
      for (let i = 1; i < c.state.lines.length; i++) {
        expect(isSentinelBranchId(c.state.lines[i]!.branchIds[0]!)).toBe(true)
      }

      // Save-boundary projection preserves the (now tab-free) content; depth is
      // carried structurally, not in the content string.
      const noteLines = resolveBranchIds(
        c.state.lines.map((l) => l.text),
        c.state.lines.map((l) => l.branchIds),
      )
      expect(noteLines.map((n) => n.content)).toEqual(['Root', 'Item A', 'Item B', 'Item C'])
    })
  })
})
