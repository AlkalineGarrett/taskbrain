import type { PatternVal, StringVal } from '../runtime/DslValue'
import { booleanVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'

export function getPatternFunctions(): BuiltinFunction[] {
  return [
    {
      name: 'matches',
      schema: {
        positionals: [
          { name: 'string', type: 'string' },
          { name: 'pattern', type: 'pattern' },
        ],
      },
      call: (bound) => booleanVal(bound.pos<PatternVal>(1).compiledRegex.test(bound.pos<StringVal>(0).value)),
    },
  ]
}
