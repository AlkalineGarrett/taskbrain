import type { Note, NoteLine } from "@/data/Note"
import { firstLineOf, extractSubtree } from '@/data/Note'
import { isLive } from '@/data/NoteState'
import { isCheckedLine } from '@/data/checkbox'
import type { DslValue, LambdaVal, ListVal, NoteVal, NumberVal, StringVal } from '../runtime/DslValue'
import { linkVal, listVal, noteVal, numberVal, stringVal, viewVal } from '../runtime/DslValue'
import { typeName } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import type { Environment } from '../runtime/Environment'
import { ExecutionException } from '../runtime/ExecutionException'
import { findDirectives } from '../directives/DirectiveFinder'

export function getNoteFunctions(): BuiltinFunction[] {
  return [findFunction, noteByIdFunction, branchByIdFunction, newFunction, maybeNewFunction, viewFunction, linkFunction, hopperFunction]
}

/**
 * `hopper(<note-ref>, n: 1)` — a focused view onto the next N actionable items of
 * a note. Returns a synthesized note whose first line is the referenced note's
 * label (its line 0) followed by the first N UNCHECKED direct children, each with
 * its full subtree. Every synthesized line carries the REAL backing branchId
 * (it's a filtered subset of the note's own lines, not a copy), so labels, depth,
 * and deep-links come for free and edits could route back to the real docs.
 *
 * Phase 7 Step 1: this is the builtin only. `[view(hopper(...))]` rendering +
 * boundary-enforced editing are separate follow-ups — see `docs/hopper.md`.
 */
const hopperFunction: BuiltinFunction = {
  name: 'hopper',
  schema: {
    positionals: [{ name: 'note', type: 'note' }],
    named: [{ name: 'n', type: 'number', default: numberVal(1) }],
  },
  call: (bound) => {
    const note = bound.pos<NoteVal>(0).note
    const n = bound.nm<NumberVal>('n')!.value
    return noteVal(synthesizeHopper(note, n))
  },
}

/** Build the filtered subset note. Pure over the referenced note's own lines. */
function synthesizeHopper(note: Note, n: number): Note {
  const lines = note.lines
  // Reconstruction healed (lines null) or an empty note: keep just the label
  // line so the hopper still renders its title with no children. The view layer
  // surfaces the empty case as "(nothing to do)".
  if (!lines || lines.length === 0) {
    const rootContent = firstLineOf(note.text)
    return { ...note, text: rootContent, lines: [{ content: rootContent, branchId: note.id, parentBranchId: null }], synthesized: true }
  }

  const root = lines[0]!
  // Index children by their structural parent (document / pre-order preserved).
  const childrenByParent = new Map<string, NoteLine[]>()
  for (const l of lines) {
    const p = l.parentBranchId ?? null
    if (p == null) continue
    const arr = childrenByParent.get(p)
    if (arr) arr.push(l)
    else childrenByParent.set(p, [l])
  }

  const directChildren = childrenByParent.get(root.branchId) ?? []
  const unchecked = directChildren.filter((l) => !isCheckedLine(l.content))
  const taken = unchecked.slice(0, Math.max(0, n))

  // Each taken child brings its whole subtree (descendants regardless of their
  // own checked state — only DIRECT children are filtered).
  const subtree: NoteLine[] = []
  const collect = (line: NoteLine): void => {
    subtree.push(line)
    for (const c of childrenByParent.get(line.branchId) ?? []) collect(c)
  }
  for (const child of taken) collect(child)

  const synthLines = [root, ...subtree]
  return {
    ...note,
    text: synthLines.map((l) => l.content).join('\n'),
    lines: synthLines,
    synthesized: true,
  }
}

const linkFunction: BuiltinFunction = {
  name: 'link',
  schema: { positionals: [{ name: 'note', type: 'note' }] },
  call: (bound) => {
    const note = bound.pos<NoteVal>(0).note
    return linkVal(note.id, firstLineOf(note.text))
  },
}

const noteByIdFunction: BuiltinFunction = {
  name: 'note',
  schema: { named: [{ name: 'id', type: 'string' }] },
  call: (bound, env) => {
    const id = bound.nm<StringVal>('id')!.value
    const note = env.getNoteById(id)
    if (!note || !isLive(note.state)) throw new ExecutionException(`Invalid note: ${id}`)
    return noteVal(note)
  },
}

/**
 * `branch(id: "<branchId>")` — resolve ANY branch (a root note OR a child deep
 * in a note's tree) into a note projection rooted at that branch's subtree, with
 * the branch's REAL parent/root preserved for save-back.
 *
 * `note(id:)` is conceptually root-only; `branch(id:)` is the general addresser.
 * Composes with `view`/`hopper` unchanged — `hopper` just reads `note.lines`.
 * See `extractSubtree` and `docs/hopper.md`.
 */
const branchByIdFunction: BuiltinFunction = {
  name: 'branch',
  schema: { named: [{ name: 'id', type: 'string' }] },
  call: (bound, env) => {
    const id = bound.nm<StringVal>('id')!.value
    const notes = env.getNotes()
    if (!notes) throw new ExecutionException(`Invalid branch: ${id}`)
    for (const note of notes) {
      if (!isLive(note.state)) continue
      const subtree = extractSubtree(note, id)
      if (subtree) return noteVal(subtree)
    }
    throw new ExecutionException(`Invalid branch: ${id}`)
  },
}

const findFunction: BuiltinFunction = {
  name: 'find',
  schema: {
    named: [
      { name: 'path', type: { union: ['string', 'pattern'] }, optional: true },
      { name: 'name', type: { union: ['string', 'pattern'] }, optional: true },
      { name: 'where', type: 'lambda', optional: true },
    ],
  },
  call: (bound, env) => {
    const pathArg = bound.named.get('path')
    const nameArg = bound.named.get('name')
    const whereArg = bound.nm<LambdaVal>('where')

    const notes = env.getNotes()
    if (!notes || notes.length === 0) return listVal([])

    const currentNoteId = env.getCurrentNoteRaw()?.id

    const filtered = notes.filter((note) => {
      if (!isLive(note.state)) return false
      if (currentNoteId && note.id === currentNoteId) return false
      return (
        matchesFilter(pathArg, note.path) &&
        matchesFilter(nameArg, note.text.split('\n')[0] ?? '') &&
        evaluateWhereLambda(whereArg, note, env)
      )
    })

    return listVal(filtered.map(noteVal))
  },
}

const newFunction: BuiltinFunction = {
  name: 'new',
  isDynamic: true,
  schema: {
    named: [
      { name: 'path', type: 'string' },
      { name: 'content', type: 'string', default: stringVal('') },
    ],
  },
  call: async (bound, env) => {
    const path = bound.nm<StringVal>('path')!.value
    const content = bound.nm<StringVal>('content')!.value

    const ops = env.getNoteOperations()
    if (!ops) throw new ExecutionException("'new' requires note operations to be available")

    const exists = await ops.noteExistsAtPath(path)
    if (exists) throw new ExecutionException(`Note already exists at path: ${path}`)

    const note = await ops.createNote(path, content)
    return noteVal(note)
  },
}

const maybeNewFunction: BuiltinFunction = {
  name: 'maybe_new',
  isDynamic: true,
  schema: {
    named: [
      { name: 'path', type: 'string' },
      { name: 'maybe_content', type: 'string', default: stringVal('') },
    ],
  },
  call: async (bound, env) => {
    const path = bound.nm<StringVal>('path')!.value
    const maybeContent = bound.nm<StringVal>('maybe_content')!.value

    const ops = env.getNoteOperations()
    if (!ops) throw new ExecutionException("'maybe_new' requires note operations to be available")

    const existing = await ops.findByPath(path)
    if (existing) return noteVal(existing)

    const note = await ops.createNote(path, maybeContent)
    return noteVal(note)
  },
}

const viewFunction: BuiltinFunction = {
  name: 'view',
  schema: { positionals: [{ name: 'notes', type: { list: 'note' } }] },
  call: (bound, env) => {
    const allNotes = bound.pos<ListVal>(0).items.map((item) => (item as NoteVal).note)

    const currentNoteId = env.getCurrentNoteRaw()?.id
    const notes = currentNoteId ? allNotes.filter((n) => n.id !== currentNoteId) : allNotes

    for (const note of notes) {
      if (env.isInViewStack(note.id)) {
        const currentPath = env.getViewStackPath()
        const cycleInfo = currentPath.length === 0 ? note.id : `${currentPath} → ${note.id}`
        throw new ExecutionException(`Circular view dependency: ${cycleInfo}`)
      }
    }

    const renderedContents = notes.map((note) => renderNoteContent(note, env))
    return viewVal(notes, renderedContents)
  },
}

function renderNoteContent(viewedNote: Note, env: Environment): string {
  const content = viewedNote.text
  const directives = findDirectives(content)
  if (directives.length === 0) return content

  const viewStack = [...env.getViewStack(), viewedNote.id]
  const cachedExecutor = env.getCachedExecutor()
  const allNotes = env.getNotes() ?? []

  let result = ''
  let lastEnd = 0

  for (const directive of directives) {
    if (directive.startOffset > lastEnd) {
      result += content.substring(lastEnd, directive.startOffset)
    }

    let displayValue: string
    if (cachedExecutor) {
      const cachedResult = cachedExecutor.executeCached(
        directive.sourceText,
        allNotes,
        viewedNote,
        env.getNoteOperations(),
        viewStack,
      )
      displayValue = cachedResult.errorMessage ? directive.sourceText : (cachedResult.displayValue ?? directive.sourceText)
    } else {
      // Fallback: keep directive source text (full execution requires Executor import which would be circular)
      displayValue = directive.sourceText
    }

    result += displayValue
    lastEnd = directive.endOffset
  }

  if (lastEnd < content.length) {
    result += content.substring(lastEnd)
  }

  return result
}

function matchesFilter(filter: DslValue | null | undefined, value: string): boolean {
  if (!filter) return true
  if (filter.kind === 'StringVal') return value === filter.value
  if (filter.kind === 'PatternVal') return filter.compiledRegex.test(value)
  throw new Error('unreachable: schema enforces string or pattern')
}

function evaluateWhereLambda(lambda: LambdaVal | null, note: Note, env: Environment): boolean {
  if (!lambda) return true
  const executor = env.getExecutor()
  if (!executor) throw new ExecutionException("'find' where: requires an executor in the environment")
  const result = executor.invokeLambda(lambda, [noteVal(note)])
  if (result.kind !== 'BooleanVal') throw new ExecutionException(`'find' where: lambda must return a boolean, got ${typeName(result)}`)
  return result.value
}
