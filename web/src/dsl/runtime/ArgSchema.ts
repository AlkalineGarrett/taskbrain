import type { DslValue } from './DslValue'
import { typeName, stringVal, toDisplayString } from './DslValue'
import type { Arguments } from './Arguments'
import { ExecutionException } from './ExecutionException'

/**
 * Declarative type specifier for a schema argument.
 *
 * Scalar type names map 1:1 to `typeName(DslValue)`. The two structured
 * forms are language-level:
 *  - `{ list: T }`  — accepts a ListVal whose items are T. A bare T is
 *    auto-promoted to a one-item list (the scalar→list coercion rule).
 *  - `{ union: [T, U, ...] }` — accepts any of the listed types. No
 *    coercion is applied; the value passes through unchanged.
 *
 * `'any'` accepts every DslValue and is the typed equivalent of the
 * old `args.require(i, name)` callsite.
 */
export type ArgType =
  | 'any'
  | 'number' | 'string' | 'boolean'
  | 'date' | 'time' | 'datetime' | 'day_time_offset'
  | 'pattern' | 'lambda' | 'note'
  | 'view' | 'list' | 'undefined'
  | 'button' | 'schedule' | 'alarm'
  | { list: ArgType }
  | { union: ArgType[] }

export interface PositionalSpec {
  readonly name: string
  readonly type: ArgType
  /** If present, the position is optional and the default is used when omitted. */
  readonly default?: DslValue
}

export interface NamedSpec {
  readonly name: string
  readonly type: ArgType
  /** If present, the arg is optional and the default is used when omitted. */
  readonly default?: DslValue
  /** If true, the arg is optional and missing values are exposed as null. */
  readonly optional?: boolean
}

export interface ArgSchema {
  /** Fixed-arity positional arguments. */
  readonly positionals?: readonly PositionalSpec[]
  /** Variadic tail: trailing positionals beyond `positionals.length` all match this type. */
  readonly rest?: { readonly name?: string; readonly type: ArgType }
  /** Named arguments. */
  readonly named?: readonly NamedSpec[]
  /** When true, named args not in `named` pass through silently. Default: false (reject). */
  readonly allowUnknownNamed?: boolean
}

/**
 * The validated, coerced, defaulted arguments produced by `bindArgs`.
 *
 * `positional` is in declared order, with defaults filled in for omitted
 * optional positions. `rest` contains only the trailing variadic items
 * (empty if `schema.rest` is not declared). `named.get(name)` returns the
 * value (possibly the default); `optional` named args without a default
 * are stored as `null`.
 */
export interface BoundArgs {
  readonly positional: readonly DslValue[]
  readonly rest: readonly DslValue[]
  readonly named: ReadonlyMap<string, DslValue | null>
  /** Typed positional accessor — the schema's type guarantee justifies the cast. */
  pos<T extends DslValue>(index: number): T
  /** Typed named accessor — returns null for optional-without-default. */
  nm<T extends DslValue>(name: string): T | null
}

const EMPTY_NAMED: ReadonlyMap<string, DslValue | null> = new Map()

/**
 * Apply a schema to raw arguments. Throws ExecutionException with a uniform
 * message format on any validation failure. The returned `BoundArgs` is safe
 * to consume by index/name; type casts via `pos<T>` / `nm<T>` are justified
 * by the schema declaration.
 *
 * Scalar→list coercion: when a position or named arg is declared
 * `{ list: T }` and the caller passes a `T` (not a ListVal), the binder
 * wraps it as a one-item list before exposing it.
 */
export function bindArgs(funcName: string, args: Arguments, schema: ArgSchema): BoundArgs {
  const positionals = schema.positionals ?? []
  const declared = positionals.length
  const hasRest = schema.rest !== undefined
  const given = args.positional.length

  // ---- Positional arity ----
  if (given < declared) {
    // Walk the missing slots until we find one that isn't optional.
    for (let i = given; i < declared; i++) {
      const spec = positionals[i]!
      if (spec.default === undefined) {
        const needWord = declared === 1 ? 'argument' : 'arguments'
        throw new ExecutionException(
          `'${funcName}' requires ${declared} positional ${needWord}, got ${given} (missing '${spec.name}')`,
        )
      }
    }
  }
  if (!hasRest && given > declared) {
    const word = declared === 1 ? 'argument' : 'arguments'
    throw new ExecutionException(
      `'${funcName}' takes ${declared} positional ${word}, got ${given}`,
    )
  }

  // ---- Positional values + coercion ----
  const boundPositional: DslValue[] = new Array(declared)
  for (let i = 0; i < declared; i++) {
    const spec = positionals[i]!
    const raw = args.positional[i]
    boundPositional[i] = raw === undefined
      ? spec.default!
      : coerceAndCheck(funcName, raw, spec.type, `argument '${spec.name}'`)
  }

  // ---- Rest ----
  let boundRest: DslValue[]
  if (hasRest && given > declared) {
    const restSpec = schema.rest!
    const label = restSpec.name ? `argument '${restSpec.name}'` : 'rest argument'
    boundRest = new Array(given - declared)
    for (let i = declared; i < given; i++) {
      boundRest[i - declared] = coerceAndCheck(funcName, args.positional[i]!, restSpec.type, label)
    }
  } else {
    boundRest = []
  }

  // ---- Named ----
  const declaredNamed = schema.named ?? []
  const givenNamed = args.named
  let boundNamed: ReadonlyMap<string, DslValue | null>
  if (declaredNamed.length === 0 && givenNamed.size === 0) {
    boundNamed = EMPTY_NAMED
  } else {
    if (!schema.allowUnknownNamed && givenNamed.size > 0) {
      for (const givenName of givenNamed.keys()) {
        if (!declaredNamed.some((s) => s.name === givenName)) {
          throw new ExecutionException(`'${funcName}' does not accept named argument '${givenName}'`)
        }
      }
    }
    const m = new Map<string, DslValue | null>()
    for (const spec of declaredNamed) {
      const raw = givenNamed.get(spec.name)
      if (raw === undefined) {
        if (spec.default !== undefined) m.set(spec.name, spec.default)
        else if (spec.optional) m.set(spec.name, null)
        else throw new ExecutionException(`'${funcName}' missing required named argument '${spec.name}'`)
        continue
      }
      m.set(spec.name, coerceAndCheck(funcName, raw, spec.type, `named argument '${spec.name}'`))
    }
    boundNamed = m
  }

  return {
    positional: boundPositional,
    rest: boundRest,
    named: boundNamed,
    pos<T extends DslValue>(index: number): T {
      return boundPositional[index] as T
    },
    nm<T extends DslValue>(name: string): T | null {
      return (boundNamed.get(name) ?? null) as T | null
    },
  }
}

/**
 * Apply scalar→list coercion if needed, then type-check. Returns the
 * (possibly coerced) value. Throws on type mismatch.
 */
function coerceAndCheck(funcName: string, raw: DslValue, type: ArgType, label: string): DslValue {
  if (typeof type === 'object' && 'list' in type) {
    if (raw.kind !== 'ListVal') {
      if (matchesType(raw, type.list)) return { kind: 'ListVal', items: [raw] }
      throw new ExecutionException(typeError(funcName, label, type, raw))
    }
    for (let i = 0; i < raw.items.length; i++) {
      const item = raw.items[i]!
      if (!matchesType(item, type.list)) {
        throw new ExecutionException(
          `'${funcName}' ${label} list item at index ${i} must be ${describeType(type.list)}, got ${typeName(item)}`,
        )
      }
    }
    return raw
  }

  // A temporal value (date/time/datetime) passed where a string is expected
  // coerces to its string form — so `{maybe_new(maybe_content: date)}` and
  // `{new(path: date)}` work without an explicit `string(...)`. Numbers are NOT
  // coerced: a number where a string is expected (e.g. `parse_date(5)`) is a
  // likely mistake and stays a type error.
  if (
    type === 'string' &&
    (raw.kind === 'DateVal' || raw.kind === 'TimeVal' || raw.kind === 'DateTimeVal')
  ) {
    return stringVal(toDisplayString(raw))
  }

  if (!matchesType(raw, type)) {
    throw new ExecutionException(typeError(funcName, label, type, raw))
  }
  return raw
}

function matchesType(val: DslValue, type: ArgType): boolean {
  if (type === 'any') return true
  if (typeof type === 'object') {
    if ('list' in type) return val.kind === 'ListVal'
    if ('union' in type) return type.union.some((t) => matchesType(val, t))
  }
  return typeName(val) === type
}

function describeType(type: ArgType): string {
  if (type === 'any') return 'a value'
  if (typeof type === 'object') {
    if ('list' in type) return `a list of ${describeType(type.list)}`
    if ('union' in type) return type.union.map(describeType).join(' or ')
  }
  return `a ${type}`
}

function typeError(funcName: string, label: string, type: ArgType, got: DslValue): string {
  return `'${funcName}' ${label} must be ${describeType(type)}, got ${typeName(got)}`
}
