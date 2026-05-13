import type { DslValue, BooleanVal } from '../runtime/DslValue'
import { booleanVal, dateVal, timeVal, dateTimeVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

const twoAny = {
  positionals: [
    { name: 'a', type: 'any' as const },
    { name: 'b', type: 'any' as const },
  ],
} as const

const twoBool = {
  positionals: [
    { name: 'a', type: 'boolean' as const },
    { name: 'b', type: 'boolean' as const },
  ],
} as const

export function getComparisonFunctions(): BuiltinFunction[] {
  return [
    {
      name: 'if',
      schema: {
        positionals: [
          { name: 'condition', type: 'boolean' },
          { name: 'then', type: 'any' },
          { name: 'else', type: 'any' },
        ],
      },
      call: (bound) => bound.pos<BooleanVal>(0).value ? bound.positional[1]! : bound.positional[2]!,
    },
    { name: 'eq', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) === 0) },
    { name: 'ne', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) !== 0) },
    { name: 'gt', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) > 0) },
    { name: 'lt', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) < 0) },
    { name: 'gte', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) >= 0) },
    { name: 'lte', schema: twoAny, call: (b) => booleanVal(compareValues(b.positional[0]!, b.positional[1]!) <= 0) },
    { name: 'and', schema: twoBool, call: (b) => booleanVal(b.pos<BooleanVal>(0).value && b.pos<BooleanVal>(1).value) },
    { name: 'or', schema: twoBool, call: (b) => booleanVal(b.pos<BooleanVal>(0).value || b.pos<BooleanVal>(1).value) },
    {
      name: 'not',
      schema: { positionals: [{ name: 'a', type: 'boolean' }] },
      call: (b) => booleanVal(!b.pos<BooleanVal>(0).value),
    },
  ]
}

/**
 * Compare two DslValues. Handles string coercion to temporal types.
 */
export function compareValues(a: DslValue, b: DslValue): number {
  const [normA, normB] = normalizeForComparison(a, b)

  if (normA.kind === 'NumberVal' && normB.kind === 'NumberVal') return cmp(normA.value, normB.value)
  if (normA.kind === 'StringVal' && normB.kind === 'StringVal') return normA.value < normB.value ? -1 : normA.value > normB.value ? 1 : 0
  if (normA.kind === 'BooleanVal' && normB.kind === 'BooleanVal') return cmp(Number(normA.value), Number(normB.value))
  if (normA.kind === 'DateVal' && normB.kind === 'DateVal') return normA.value < normB.value ? -1 : normA.value > normB.value ? 1 : 0
  if (normA.kind === 'TimeVal' && normB.kind === 'TimeVal') return normA.value < normB.value ? -1 : normA.value > normB.value ? 1 : 0
  if (normA.kind === 'DateTimeVal' && normB.kind === 'DateTimeVal') return normA.value < normB.value ? -1 : normA.value > normB.value ? 1 : 0

  throw new ExecutionException(`Cannot compare ${a.kind} with ${b.kind}`)
}

function cmp(a: number, b: number): number {
  return a < b ? -1 : a > b ? 1 : 0
}

function normalizeForComparison(a: DslValue, b: DslValue): [DslValue, DslValue] {
  if (a.kind === 'DateVal' && b.kind === 'StringVal') return [a, parseAsDate(b.value)]
  if (a.kind === 'StringVal' && b.kind === 'DateVal') return [parseAsDate(a.value), b]
  if (a.kind === 'TimeVal' && b.kind === 'StringVal') return [a, parseAsTime(b.value)]
  if (a.kind === 'StringVal' && b.kind === 'TimeVal') return [parseAsTime(a.value), b]
  if (a.kind === 'DateTimeVal' && b.kind === 'StringVal') return [a, parseAsDateTime(b.value)]
  if (a.kind === 'StringVal' && b.kind === 'DateTimeVal') return [parseAsDateTime(a.value), b]
  return [a, b]
}

function parseAsDate(str: string): DslValue {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(str)) throw new ExecutionException(`Cannot parse '${str}' as a date`)
  return dateVal(str)
}

function parseAsTime(str: string): DslValue {
  if (!/^\d{2}:\d{2}(:\d{2})?$/.test(str)) throw new ExecutionException(`Cannot parse '${str}' as a time`)
  return timeVal(str.length === 5 ? `${str}:00` : str)
}

function parseAsDateTime(str: string): DslValue {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?$/.test(str)) {
    throw new ExecutionException(`Cannot parse '${str}' as a datetime`)
  }
  return dateTimeVal(str.length === 16 ? `${str}:00` : str)
}
