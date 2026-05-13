import { stringVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'

function charConstant(name: string, value: string): BuiltinFunction {
  return {
    name,
    schema: {},
    call: () => stringVal(value),
  }
}

export function getCharacterConstants(): BuiltinFunction[] {
  return [
    charConstant('qt', '"'),
    charConstant('nl', '\n'),
    charConstant('tab', '\t'),
    charConstant('ret', '\r'),
  ]
}
