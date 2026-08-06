import { describe, it, expect } from 'vitest'
import { Lexer } from '../../../dsl/language/Lexer'
import { Parser } from '../../../dsl/language/Parser'
import { Executor } from '../../../dsl/runtime/Executor'
import { Environment } from '../../../dsl/runtime/Environment'
import type { DslValue, NoteVal, ViewVal } from '../../../dsl/runtime/DslValue'
import { serializeValue, deserializeValue, viewVal } from '../../../dsl/runtime/DslValue'
import { note } from '../../factories'

/**
 * `hopper(<note-ref>, n)` — Phase 7 Step 1 (builtin only). Returns a synthesized
 * note: the referenced note's label line (line 0) followed by the first N
 * UNCHECKED direct children, each with its full subtree, carrying the real
 * backing branchIds.
 *
 * Direct children of the root render at tab-depth 0 (per the flip's
 * tab-convention: root and top-level both 0); grandchildren carry one tab.
 */
function execute(source: string, env: Environment): DslValue {
  const tokens = new Lexer(source).tokenize()
  const directive = new Parser(tokens, source).parseDirective()
  return new Executor().execute(directive, env)
}

/** A note "Tasks" with children A (unchecked), B (checked), C (unchecked, with a
 *  grandchild C1). Real branchIds; parentBranchId reflects the structure. */
function tasksNote() {
  return note({
    id: 'n1',
    path: 'tasks',
    text: 'Tasks\n☐ A\n☑ B\n☐ C\n\t☐ C1',
    lines: [
      { content: 'Tasks', branchId: 'n1', parentBranchId: null },
      { content: '☐ A', branchId: 'a', parentBranchId: 'n1' },
      { content: '☑ B', branchId: 'b', parentBranchId: 'n1' },
      { content: '☐ C', branchId: 'c', parentBranchId: 'n1' },
      { content: '\t☐ C1', branchId: 'c1', parentBranchId: 'c' },
    ],
  })
}

function envWith(...notes: ReturnType<typeof note>[]): Environment {
  return Environment.create({ notes })
}

describe('hopper builtin', () => {
  it('takes the first N unchecked direct children with their subtrees, keeping the label + real ids', () => {
    const result = execute('[hopper(note(id: "n1"), n: 2)]', envWith(tasksNote()))
    expect(result.kind).toBe('NoteVal')
    const { note: n } = result as NoteVal
    // Label + A (unchecked) + C (unchecked) with its grandchild C1; B (checked) dropped.
    expect(n.text).toBe('Tasks\n☐ A\n☐ C\n\t☐ C1')
    expect(n.lines!.map((l) => l.branchId)).toEqual(['n1', 'a', 'c', 'c1'])
    // Structural chain is preserved (real backing pointers, not rewritten).
    expect(n.lines!.map((l) => l.parentBranchId)).toEqual([null, 'n1', 'n1', 'c'])
    // The synthesized note keeps the referenced note's identity + label.
    expect(n.id).toBe('n1')
    expect(n.path).toBe('tasks')
  })

  it('defaults n to 1', () => {
    const result = execute('[hopper(note(id: "n1"))]', envWith(tasksNote()))
    const { note: n } = result as NoteVal
    expect(n.text).toBe('Tasks\n☐ A')
    expect(n.lines!.map((l) => l.branchId)).toEqual(['n1', 'a'])
  })

  it('skips checked children when selecting the first N', () => {
    // n=1 must skip B (checked) even though it is the FIRST child after A... here
    // A is unchecked so it is chosen; make A checked to prove skipping.
    const n1 = note({
      id: 'n1',
      text: 'Tasks\n☑ A\n☐ B',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☑ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '☐ B', branchId: 'b', parentBranchId: 'n1' },
      ],
    })
    const result = execute('[hopper(note(id: "n1"), n: 1)]', envWith(n1))
    const { note: n } = result as NoteVal
    expect(n.text).toBe('Tasks\n☐ B')
    expect(n.lines!.map((l) => l.branchId)).toEqual(['n1', 'b'])
  })

  it('renders label only when there are no unchecked children (empty hopper)', () => {
    const n1 = note({
      id: 'n1',
      text: 'Tasks\n☑ A\n☑ B',
      lines: [
        { content: 'Tasks', branchId: 'n1', parentBranchId: null },
        { content: '☑ A', branchId: 'a', parentBranchId: 'n1' },
        { content: '☑ B', branchId: 'b', parentBranchId: 'n1' },
      ],
    })
    const result = execute('[hopper(note(id: "n1"))]', envWith(n1))
    const { note: n } = result as NoteVal
    expect(n.text).toBe('Tasks')
    expect(n.lines!.map((l) => l.branchId)).toEqual(['n1'])
  })

  it('caps at the number of unchecked children when n exceeds them', () => {
    const result = execute('[hopper(note(id: "n1"), n: 10)]', envWith(tasksNote()))
    const { note: n } = result as NoteVal
    // Both unchecked children (A, C+C1); B still dropped.
    expect(n.text).toBe('Tasks\n☐ A\n☐ C\n\t☐ C1')
  })

  it('marks the synthesized note (so the view renders it read-only)', () => {
    const result = execute('[hopper(note(id: "n1"))]', envWith(tasksNote()))
    expect((result as NoteVal).note.synthesized).toBe(true)
  })

  it('the synthesized flag survives ViewVal serialization (cold-start read-only)', () => {
    const result = execute('[hopper(note(id: "n1"))]', envWith(tasksNote())) as NoteVal
    // view(hopper(...)) wraps the NoteVal into a ViewVal; serialize + deserialize
    // (the directive-result cache round-trip) must preserve `synthesized`, else a
    // cold-started hopper would render editable and be clobberable.
    const view = viewVal([result.note])
    const restored = deserializeValue(serializeValue(view)) as ViewVal
    expect(restored.notes[0]!.synthesized).toBe(true)
  })

  it('treats a plain (checkbox-less) child as actionable', () => {
    const n1 = note({
      id: 'n1',
      text: 'Notes\nplain line\n☑ done',
      lines: [
        { content: 'Notes', branchId: 'n1', parentBranchId: null },
        { content: 'plain line', branchId: 'p', parentBranchId: 'n1' },
        { content: '☑ done', branchId: 'd', parentBranchId: 'n1' },
      ],
    })
    const result = execute('[hopper(note(id: "n1"))]', envWith(n1))
    const { note: n } = result as NoteVal
    expect(n.text).toBe('Notes\nplain line')
  })
})
