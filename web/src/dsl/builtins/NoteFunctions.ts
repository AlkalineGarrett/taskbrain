import type { NoteBranch } from '@/data/Note'
import { firstLineOf } from '@/data/Note'
import { isLive } from '@/data/NoteState'
import type { DslValue, LambdaVal, ListVal, NoteVal, StringVal } from '../runtime/DslValue'
import { linkVal, listVal, noteVal, stringVal, viewVal } from '../runtime/DslValue'
import { typeName } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import type { Environment } from '../runtime/Environment'
import { ExecutionException } from '../runtime/ExecutionException'
import { findDirectives } from '../directives/DirectiveFinder'

export function getNoteFunctions(): BuiltinFunction[] {
  return [findFunction, noteByIdFunction, newFunction, maybeNewFunction, viewFunction, linkFunction]
}

const linkFunction: BuiltinFunction = {
  name: 'link',
  schema: { positionals: [{ name: 'note', type: 'note' }] },
  call: (bound) => {
    const note = bound.pos<NoteVal>(0).note
    return linkVal(note.id, firstLineOf(note.selfLine))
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
        matchesFilter(nameArg, note.selfLine.split('\n')[0] ?? '') &&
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

function renderNoteContent(viewedNote: NoteBranch, env: Environment): string {
  const content = viewedNote.selfLine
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

function evaluateWhereLambda(lambda: LambdaVal | null, note: NoteBranch, env: Environment): boolean {
  if (!lambda) return true
  const executor = env.getExecutor()
  if (!executor) throw new ExecutionException("'find' where: requires an executor in the environment")
  const result = executor.invokeLambda(lambda, [noteVal(note)])
  if (result.kind !== 'BooleanVal') throw new ExecutionException(`'find' where: lambda must return a boolean, got ${typeName(result)}`)
  return result.value
}
