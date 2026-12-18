import type { Note } from "@/data/Note"
import type { NoteOperations } from '../runtime/NoteOperations'
import type { NoteMutation } from '../runtime/NoteMutation'
import type { DirectiveResult } from './DirectiveResult'
import { directiveResultSuccess, directiveResultFailure, directiveResultWarning, DirectiveWarningType, DirectiveErrorKind } from './DirectiveResult'
import { findDirectives, directiveKey, onceAwareKey } from './DirectiveFinder'
import { Lexer, LexerException } from '../language/Lexer'
import { Parser } from '../language/Parser'
import { ParseException } from '../language/ParseException'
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
  notes: Note[],
  currentNote: Note | null,
  noteOperations?: NoteOperations,
  viewStack: string[] = [],
  onceCache?: OnceCache,
  lineBranchId?: string,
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
      lineBranchId,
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
    // Tag lex/parse failures with a typed kind at the origin (where we hold the actual
    // exception) so the cache classifies them by type, not by matching the message string.
    const errorKind = (e instanceof LexerException || e instanceof ParseException)
      ? DirectiveErrorKind.Syntax
      : undefined
    return { result: directiveResultFailure(message ?? 'Unknown error', true, errorKind), mutations: [], awaitMutations: null }
  }
}

/**
 * Execute a button directive's ACTION (its action lambda's body), returning the
 * mutations it produced. A button directive only evaluates to a `ButtonVal` at
 * render time — the action is a lambda that is NOT run then; this is what a click
 * invokes. Mirrors Android's `NoteDirectiveManager.executeButton`.
 *
 * `liveEditorForCurrentNote` is set so a content mutation (`.append`, property
 * set) to the OPEN note is NOT persisted here — the editor applies + saves it, so
 * there's a single writer (see `NoteMethodHandler.handleAppend`).
 */
export function executeButtonAction(
  sourceText: string,
  notes: Note[],
  currentNote: Note | null,
  noteOperations?: NoteOperations,
): { mutations: NoteMutation[]; awaitMutations: () => Promise<Error[]> } {
  const empty = { mutations: [] as NoteMutation[], awaitMutations: async () => [] as Error[] }
  try {
    const tokens = new Lexer(sourceText).tokenize()
    const directive = new Parser(tokens, sourceText).parseDirective()
    const env = Environment.create({
      notes,
      currentNote: currentNote ?? undefined,
      noteOperations,
      liveEditorForCurrentNote: true,
    })
    const executor = new Executor()
    const button = executor.execute(directive, env)
    if (button.kind !== 'ButtonVal') return empty
    // Evaluate the action lambda's body in the same env so its mutations land in
    // this env's mutation list (Android evaluates action.body the same way).
    executor.evaluate(button.action.body, env)
    return {
      mutations: env.getMutations(),
      awaitMutations: async () => {
        await env.awaitMutations()
        return env.getMutationErrors()
      },
    }
  } catch (e) {
    // Surface rather than swallow (docs/error-handling.md): a button whose action
    // throws synchronously (parse/eval) would otherwise do nothing with no signal.
    console.error(`[button] action failed for ${JSON.stringify(sourceText)}:`, e)
    return empty
  }
}

/**
 * Results for a read-only line that isn't an editor line, so isn't in the editor's directive
 * results — a completed recurring occurrence row. Evaluated like a live line (same notes, host
 * note as the current note) but with no note operations, so nothing can mutate; keyed the way the
 * line renderer (segmentLine) reads them. Android: DirectiveFinder.executeReadOnlyLineDirectives.
 */
export function executeReadOnlyLineDirectives(
  content: string,
  notes: Note[],
  currentNote: Note | null,
  lineBranchId?: string,
): Map<string, DirectiveResult> {
  const results = new Map<string, DirectiveResult>()
  for (const directive of findDirectives(content)) {
    const key = onceAwareKey(directive.sourceText, lineBranchId)
    if (!results.has(key)) results.set(key, executeDirective(directive.sourceText, notes, currentNote))
  }
  return results
}

/**
 * Execute a single directive and return its result (without mutations).
 */
export function executeDirective(
  sourceText: string,
  notes: Note[],
  currentNote: Note | null,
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
  notes: Note[],
  currentNote: Note | null,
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

