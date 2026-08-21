import type { Note } from "@/data/Note"
import type { NoteOperations } from '../runtime/NoteOperations'
import type { DirectiveDependencies } from './DirectiveDependencies'
import type { DirectiveResult } from '../directives/DirectiveResult'
import { directiveResultSuccess, directiveResultFailure } from '../directives/DirectiveResult'
import { DirectiveCacheManager } from './DirectiveCache'
import { EditSessionManager, InvalidationReason } from './EditSessionManager'
import { analyze, analysisToPartialDependencies, EMPTY_ANALYSIS, type DirectiveAnalysis } from './DependencyAnalyzer'
import { EMPTY_DEPENDENCIES, mergeDependencies } from './DirectiveDependencies'
import { classifyError, errorFromKind, type DirectiveError } from './DirectiveError'
import { cachedResultSuccess, cachedResultError } from './CachedDirectiveResult'
import type { CachedDirectiveResult } from './CachedDirectiveResult'
import { computeContentHashes } from './ContentHasher'
import { computeMetadataHashes } from './MetadataHasher'
import { Lexer } from '../language/Lexer'
import { Parser } from '../language/Parser'
import { executeDirectiveWithMutations } from '../directives/DirectiveExecutor'
import type { NoteMutation } from '../runtime/NoteMutation'
import { directiveHash } from '../directives/DirectiveFinder'
import { deserializeValue } from '../runtime/DslValue'

const GLOBAL_CACHE_PLACEHOLDER = '__global__'

export interface CachedExecutionResult {
  result: DirectiveResult
  cacheHit: boolean
  dependencies: DirectiveDependencies
  mutations: NoteMutation[]
}

/**
 * Integrates directive caching with execution.
 */
export class CachedDirectiveExecutor {
  constructor(
    private readonly cacheManager: DirectiveCacheManager = new DirectiveCacheManager(),
    private readonly editSessionManager?: EditSessionManager,
  ) {}

  execute(
    sourceText: string,
    notes: Note[],
    currentNote: Note | null,
    noteOperations?: NoteOperations,
    viewStack: string[] = [],
  ): CachedExecutionResult {
    // Step 1: Parse and analyze. A parse failure yields an EMPTY analysis (see
    // analyzeDirective), so an unparseable directive flows through the SAME cache-check
    // + cache-on-execute path as any other and isn't re-parsed on every recompute.
    const { cacheKey, analysis } = this.analyzeDirective(sourceText)
    const baseDependencies = analysisToPartialDependencies(analysis)
    const isMutating = analysis.isMutating
    const noteId = currentNote?.id ?? GLOBAL_CACHE_PLACEHOLDER

    // Step 2: Suppress staleness during inline editing
    const shouldSuppressStaleness =
      currentNote?.id != null &&
      this.editSessionManager?.shouldSuppressInvalidation(currentNote.id) === true

    // Step 3: Mutating directives never re-execute from cache
    if (isMutating) {
      const cached = this.cacheManager.get(cacheKey, noteId)
      if (cached) {
        return {
          result: this.cachedToDirectiveResult(cached),
          cacheHit: true,
          dependencies: cached.dependencies,
          mutations: [],
        }
      }
    }

    // Step 4: Check cache
    const cached = shouldSuppressStaleness
      ? this.cacheManager.get(cacheKey, noteId)
      : this.cacheManager.getIfValid(cacheKey, noteId, notes, currentNote)

    if (cached) {
      return {
        result: this.cachedToDirectiveResult(cached),
        cacheHit: true,
        dependencies: cached.dependencies,
        mutations: [],
      }
    }

    // Step 5: Cache miss - execute and cache
    return this.executeFreshWithCaching(
      sourceText, notes, currentNote, noteOperations, viewStack,
      cacheKey, baseDependencies,
    )
  }

  /**
   * Analyze a directive to get its cache key and dependencies.
   *
   * The cache key is directiveHash(sourceText) — it needs no successful parse — so a
   * parse failure returns EMPTY_ANALYSIS (no dependencies) rather than null: the
   * resulting error is deterministic and gets cached like any other, instead of
   * re-lexing/re-parsing the broken directive on every recompute.
   */
  private analyzeDirective(sourceText: string): { cacheKey: string; analysis: DirectiveAnalysis } {
    const cacheKey = directiveHash(sourceText) // same key as DirectiveFinder
    try {
      const tokens = new Lexer(sourceText).tokenize()
      const directive = new Parser(tokens, sourceText).parseDirective()
      return { cacheKey, analysis: analyze(directive.expression) }
    } catch {
      return { cacheKey, analysis: EMPTY_ANALYSIS }
    }
  }

  private executeFreshWithCaching(
    sourceText: string,
    notes: Note[],
    currentNote: Note | null,
    noteOperations: NoteOperations | undefined,
    viewStack: string[],
    cacheKey: string,
    baseDependencies: DirectiveDependencies,
  ): CachedExecutionResult {
    const { result, mutations } = executeDirectiveWithMutations(sourceText, notes, currentNote, noteOperations, viewStack)
    const noteId = currentNote?.id ?? GLOBAL_CACHE_PLACEHOLDER

    // Enrich dependencies with viewed note IDs
    let finalDependencies = baseDependencies
    if (result.result) {
      // deserializeValue imported at top level
      try {
        const val = deserializeValue(result.result)
        if (val?.kind === 'ViewVal') {
          const viewedIds = new Set<string>(val.notes.map((n: Note) => n.id))
          finalDependencies = mergeDependencies(finalDependencies, {
            ...EMPTY_DEPENDENCIES,
            firstLineNotes: viewedIds,
            nonFirstLineNotes: viewedIds,
          })
        }
      } catch {
        // Ignore deserialization errors
      }
    }

    // Build and store cached result
    const isComputed = result.result !== null && result.error === null
    if (isComputed || this.classifyResultError(result)?.isDeterministic) {
      const cached = this.buildCachedResult(result, finalDependencies, notes)
      this.cacheManager.put(cacheKey, noteId, cached)
    }

    return { result, cacheHit: false, dependencies: finalDependencies, mutations }
  }

  /**
   * Classify a failed result into a DirectiveError. Prefers the typed errorKind tagged at
   * the throw site; only falls back to matching the message string when the origin left
   * the kind untyped. Returns null when the result isn't an error.
   */
  private classifyResultError(result: DirectiveResult): DirectiveError | null {
    if (result.result !== null && result.error === null) return null
    const message = result.error
    if (message === null) return null
    return result.errorKind !== undefined ? errorFromKind(result.errorKind, message) : classifyError(message)
  }

  private buildCachedResult(
    result: DirectiveResult,
    dependencies: DirectiveDependencies,
    notes: Note[],
  ): CachedDirectiveResult {
    const contentHashes = new Map<string, { firstLineHash: string | null; nonFirstLineHash: string | null }>()

    for (const noteId of dependencies.firstLineNotes) {
      const note = notes.find((n) => n.id === noteId)
      if (note) {
        const existing = contentHashes.get(noteId) ?? { firstLineHash: null, nonFirstLineHash: null }
        contentHashes.set(noteId, { ...existing, ...computeContentHashes(note, true, false) })
      }
    }
    for (const noteId of dependencies.nonFirstLineNotes) {
      const note = notes.find((n) => n.id === noteId)
      if (note) {
        const existing = contentHashes.get(noteId) ?? { firstLineHash: null, nonFirstLineHash: null }
        contentHashes.set(noteId, { ...existing, ...computeContentHashes(note, false, true) })
      }
    }

    const metadataHashes = computeMetadataHashes(notes, dependencies)

    if (result.result !== null && result.error === null) {
      // deserializeValue imported at top level
      try {
        const val = deserializeValue(result.result)
        if (val) return cachedResultSuccess(val, dependencies, contentHashes, metadataHashes)
      } catch {
        // Fall through to error
      }
    }

    // Same typed-kind-preferred classification as the caching gate above.
    const error = this.classifyResultError(result) ?? classifyError(result.error ?? 'Unknown error')
    return cachedResultError(error, dependencies, contentHashes, metadataHashes)
  }

  private cachedToDirectiveResult(cached: CachedDirectiveResult): DirectiveResult {
    if (cached.result) {
      return directiveResultSuccess(cached.result)
    }
    return directiveResultFailure(cached.error?.message ?? 'Invalid cached result')
  }

  invalidateForChangedNotes(changedNoteIds: Set<string>): void {
    if (this.editSessionManager) {
      for (const noteId of changedNoteIds) {
        this.editSessionManager.requestInvalidation(noteId, InvalidationReason.CONTENT_CHANGED)
      }
    } else {
      for (const noteId of changedNoteIds) {
        this.cacheManager.clearNote(noteId)
      }
    }
  }

  clearAll(): void {
    this.cacheManager.clearAll()
  }
}

/**
 * Factory for creating CachedDirectiveExecutor with standard configurations.
 */
export function createInMemoryExecutor(): CachedDirectiveExecutor {
  return new CachedDirectiveExecutor(new DirectiveCacheManager())
}

export function createWithEditSupport(): CachedDirectiveExecutor {
  const cacheManager = new DirectiveCacheManager()
  const editSessionManager = new EditSessionManager(cacheManager)
  return new CachedDirectiveExecutor(cacheManager, editSessionManager)
}
