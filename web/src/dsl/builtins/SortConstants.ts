import { stringVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'

export const ASCENDING = 'ascending'
export const DESCENDING = 'descending'

export function getSortConstants(): BuiltinFunction[] {
  return [
    { name: 'ascending', schema: {}, call: () => stringVal(ASCENDING) },
    { name: 'descending', schema: {}, call: () => stringVal(DESCENDING) },
  ]
}
