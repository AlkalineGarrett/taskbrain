import type { NoteBranch } from '@/data/Note'
import type { NoteOperations } from '../runtime/NoteOperations'
import type { NoteMutation } from '../runtime/NoteMutation'
import type { DirectiveResult } from './DirectiveResult'
import { directiveResultSuccess, directiveResultFailure, directiveResultWarning, DirectiveWarningType } from './DirectiveResult'
import { findDirectives, directiveKey } from './DirectiveFinder'
import { Lexer } from '../language/Lexer'
import { Parser } from '../language/Parser'
import { Executor } from '../runtime/Executor'
import { Environment } from '../runtime/Environment'
import { ExecutionException } from '../runtime/ExecutionException'
import type { OnceCache } from '../runtime/OnceCache'
import { IdempotencyAnalyzer } from '../language'

export interface DirectiveExecutionResult {
  result: DirectiveResult
  mutations: NoteMutation[]
  /**
   * Settles when async writes triggered by evaluation complete; resolves to
   * the errors that occurred during those writes (empty if all succeeded).
   * Null when evaluation never started (parse error, non-idempotent directive).
   */
  awaitMutations: (() => Promise<Error[]>) | null
}

/**
 * Execute a single directive and return its result along with any mutations.
 *
 * Synchronous: produces the directive's value immediately. Async note writes
 * issued during evaluation (path/name assignment, `.append`, `new`, `maybe_new`)
 * run in the background; await `awaitMutations` to wait for them to commit
 * and surface any errors.
 */
export function executeDirectiveWithMutations(
  sourceText: string,
  notes: NoteBranch[],
  currentNote: NoteBranch | null,
  noteOperations?: NoteOperations,
  viewStack: string[] = [],
  onceCache?: OnceCache,
  lineNoteId?: string,
): DirectiveExecutionResult {
  try {
    const lexer = new Lexer(sourceText)
    const tokens = lexer.tokenize()
    const parser = new Parser(tokens, sourceText)
    const directive = parser.parseDirective()

    const idempotencyResult = IdempotencyAnalyzer.analyze(directive.expression)
    if (!idempotencyResult.isIdempotent) {
      return { result: directiveResultFailure(idempotencyResult.nonIdempotentReason ?? 'Non-idempotent directive'), mutations: [], awaitMutations: null }
    }

    const mutationResult = IdempotencyAnalyzer.checkUnwrappedMutations(directive.expression)
    if (!mutationResult.isIdempotent) {
      return { result: directiveResultFailure(mutationResult.nonIdempotentReason ?? 'Unwrapped mutation'), mutations: [], awaitMutations: null }
    }

    const env = Environment.create({
      notes,
      currentNote: currentNote ?? undefined,
      noteOperations,
      viewStack,
      onceCache,
      lineNoteId,
    })
    const executor = new Executor()
    const result = executor.execute(directive, env)
    const mutations = env.getMutations()
    const awaitMutations = async () => {
      await env.awaitMutations()
      return env.getMutationErrors()
    }

    if (result.kind === 'LambdaVal') {
      return { result: directiveResultWarning(DirectiveWarningType.NO_EFFECT_LAMBDA), mutations, awaitMutations }
    }
    if (result.kind === 'PatternVal') {
      return { result: directiveResultWarning(DirectiveWarningType.NO_EFFECT_PATTERN), mutations, awaitMutations }
    }

    return { result: directiveResultSuccess(result), mutations, awaitMutations }
  } catch (e) {
    const message = e instanceof ExecutionException ? e.message : (e instanceof Error ? e.message : String(e))
    return { result: directiveResultFailure(message ?? 'Unknown error'), mutations: [], awaitMutations: null }
  }
}

/**
 * Execute a single directive and return its result (without mutations).
 */
export function executeDirective(
  sourceText: string,
  notes: NoteBranch[],
  currentNote: NoteBranch | null,
  noteOperations?: NoteOperations,
  viewStack: string[] = [],
): DirectiveResult {
  return executeDirectiveWithMutations(sourceText, notes, currentNote, noteOperations, viewStack).result
}

export interface AllDirectivesResult {
  results: Map<string, DirectiveResult>
  mutations: NoteMutation[]
}

/**
 * Execute all directives in a note's content and return results keyed by position,
 * along with any mutations collected during execution.
 */
export function executeAllDirectives(
  content: string,
  notes: NoteBranch[],
  currentNote: NoteBranch | null,
  noteOperations?: NoteOperations,
  lineIds: string[] = [],
): AllDirectivesResult {
  const results = new Map<string, DirectiveResult>()
  const allMutations: NoteMutation[] = []
  const lines = content.split('\n')

  for (let lineIndex = 0; lineIndex < lines.length; lineIndex++) {
    const directives = findDirectives(lines[lineIndex]!)
    const lineId = lineIds[lineIndex] ?? `tmp:${lineIndex}`
    for (const directive of directives) {
      const key = directiveKey(lineId, directive.startOffset)
      const { result, mutations } = executeDirectiveWithMutations(
        directive.sourceText, notes, currentNote, noteOperations,
      )
      results.set(key, result)
      allMutations.push(...mutations)
    }
  }

  return { results, mutations: allMutations }
}

