import type { NumberVal } from '../runtime/DslValue'
import { numberVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

const binaryNumberSchema = {
  positionals: [
    { name: 'a', type: 'number' as const },
    { name: 'b', type: 'number' as const },
  ],
} as const

export function getArithmeticFunctions(): BuiltinFunction[] {
  return [
    { name: 'add', schema: binaryNumberSchema, call: (bound) => {
      return numberVal(bound.pos<NumberVal>(0).value + bound.pos<NumberVal>(1).value)
    }},
    { name: 'sub', schema: binaryNumberSchema, call: (bound) => {
      return numberVal(bound.pos<NumberVal>(0).value - bound.pos<NumberVal>(1).value)
    }},
    { name: 'mul', schema: binaryNumberSchema, call: (bound) => {
      return numberVal(bound.pos<NumberVal>(0).value * bound.pos<NumberVal>(1).value)
    }},
    { name: 'div', schema: binaryNumberSchema, call: (bound) => {
      const b = bound.pos<NumberVal>(1).value
      if (b === 0) throw new ExecutionException('Division by zero')
      return numberVal(bound.pos<NumberVal>(0).value / b)
    }},
    { name: 'mod', schema: binaryNumberSchema, call: (bound) => {
      const b = bound.pos<NumberVal>(1).value
      if (b === 0) throw new ExecutionException('Modulo by zero')
      return numberVal(bound.pos<NumberVal>(0).value % b)
    }},
    {
      name: 'neg',
      schema: { positionals: [{ name: 'a', type: 'number' }] },
      call: (bound) => numberVal(-bound.pos<NumberVal>(0).value),
    },
  ]
}
