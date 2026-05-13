import type { LambdaVal } from '../runtime/DslValue'
import { UNDEFINED, stringVal, toDisplayString } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

export function getStringFunctions(): BuiltinFunction[] {
  return [
    stringFunction,
    maybeFunction,
    runFunction,
  ]
}

const stringFunction: BuiltinFunction = {
  name: 'string',
  schema: { rest: { name: 'parts', type: 'any' } },
  call: (bound) => stringVal(bound.rest.map(toDisplayString).join('')),
}

const maybeFunction: BuiltinFunction = {
  name: 'maybe',
  schema: { positionals: [{ name: 'value', type: 'any' }] },
  call: (bound) => {
    const val = bound.positional[0]!
    return val.kind === 'UndefinedVal' ? stringVal('') : val
  },
}

const runFunction: BuiltinFunction = {
  name: 'run',
  schema: { positionals: [{ name: 'deferred', type: 'any' }] },
  call: (bound, env) => {
    const val = bound.positional[0]!
    if (val.kind !== 'LambdaVal') return val
    const executor = env.getExecutor()
    if (!executor) throw new ExecutionException("'run' requires an executor context")
    const lambda = val as LambdaVal
    return executor.invokeLambda(lambda, lambda.params.map(() => UNDEFINED))
  },
}
