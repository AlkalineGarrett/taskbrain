import type { DslValue } from '../runtime/DslValue'
import { deserializeValue, serializeValue, toDisplayString } from '../runtime/DslValue'

export enum DirectiveWarningType {
  NO_EFFECT_LAMBDA = 'Uncalled lambda has no effect',
  NO_EFFECT_PATTERN = 'Unused pattern has no effect',
}

/**
 * The category of a directive failure, tagged at the ORIGIN (the code that holds the
 * actual exception) rather than re-derived later by keyword-matching the message string.
 * The cache maps this to its richer `DirectiveError` — the single source of truth for
 * whether the failure is cacheable (deterministic) — via `errorFromKind`.
 *
 * Only failures whose category is certain at the throw site are tagged; everything else
 * leaves `errorKind` undefined and the cache falls back to string classification. Grow
 * this enum as more origins gain typed categories. (Distinct from the cache's
 * `ClassifiedErrorKind`, which is the classifier's fuller output taxonomy.)
 */
export enum DirectiveErrorKind {
  /** Lex/parse failure. */
  Syntax = 'Syntax',
}

/**
 * Execution-error markers for an unresolvable note/branch reference. Produced by
 * the `note()` / `branch()` builtins (`dsl/builtins/NoteFunctions.ts`) and
 * recognized here so a broken view/hopper (e.g. `{view(hopper(note(id: "gone")))}`)
 * shows a clean `[invalid note]` instead of the raw `Invalid note: <id>` (or, on
 * Android, the doubly-prefixed `Execution error: Invalid note: <id>`).
 */
export const INVALID_NOTE_ERROR = 'Invalid note:'
export const INVALID_BRANCH_ERROR = 'Invalid branch:'

/**
 * User-facing label for a broken note/branch reference. Parentheses (not the
 * `[empty view]` square brackets) — brackets read as directive source the user
 * typed, but this is a rendered status, not literal text.
 */
export const INVALID_NOTE_DISPLAY = '(invalid note)'

/** True when an execution error is an unresolvable note/branch reference. */
export function isInvalidReferenceError(error: string): boolean {
  return error.includes(INVALID_NOTE_ERROR) || error.includes(INVALID_BRANCH_ERROR)
}

/**
 * The error string cleaned for display: an unresolvable reference collapses to the
 * friendly `[invalid note]`; every other error passes through unchanged. Null when
 * the result has no error.
 */
export function directiveResultDisplayError(dr: DirectiveResult | null | undefined): string | null {
  if (!dr?.error) return null
  return isInvalidReferenceError(dr.error) ? INVALID_NOTE_DISPLAY : dr.error
}

/**
 * Represents a directive execution result.
 * Stored in Firestore at: notes/{noteId}/directiveResults/{directiveHash}
 */
export interface DirectiveResult {
  result: Record<string, unknown> | null // Serialized DslValue
  executedAt: unknown | null
  error: string | null
  warning: DirectiveWarningType | null
  collapsed: boolean
  /**
   * Typed category of `error`, set at the throw site when known (see DirectiveErrorKind).
   * In-memory only — not persisted (like `warning`, it's absent from the Firestore write
   * map); it lets the cache classify a fresh failure without string-matching.
   */
  errorKind?: DirectiveErrorKind
}

export function directiveResultToValue(dr: DirectiveResult): DslValue | null {
  if (!dr.result) return null
  try {
    return deserializeValue(dr.result as Record<string, unknown>)
  } catch {
    return null
  }
}

/** Returns true if the directive result resolved to a ViewVal. */
export function isViewResult(dr: DirectiveResult | null | undefined): boolean {
  if (!dr?.result) return false
  return directiveResultToValue(dr)?.kind === 'ViewVal'
}

export function directiveResultToDisplayString(dr: DirectiveResult, fallback: string = '...'): string {
  if (dr.error) return isInvalidReferenceError(dr.error) ? INVALID_NOTE_DISPLAY : `Error: ${dr.error}`
  if (dr.warning) return `Warning: ${dr.warning}`
  if (dr.result) {
    const val = directiveResultToValue(dr)
    return val ? toDisplayString(val) : 'null'
  }
  return fallback
}

export function isComputed(dr: DirectiveResult): boolean {
  return dr.result !== null && dr.error === null
}

export function directiveResultSuccess(value: DslValue, collapsed: boolean = true): DirectiveResult {
  return {
    result: serializeValue(value) as Record<string, unknown>,
    executedAt: null,
    error: null,
    warning: null,
    collapsed,
  }
}

export function directiveResultFailure(
  errorMessage: string,
  collapsed: boolean = true,
  errorKind?: DirectiveErrorKind,
): DirectiveResult {
  return { result: null, executedAt: null, error: errorMessage, warning: null, collapsed, errorKind }
}

export function directiveResultWarning(warningType: DirectiveWarningType, collapsed: boolean = true): DirectiveResult {
  return { result: null, executedAt: null, error: null, warning: warningType, collapsed }
}
