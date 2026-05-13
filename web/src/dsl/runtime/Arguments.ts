import type {
  DslValue,
  StringVal,
  BooleanVal,
} from './DslValue'
import { typeName } from './DslValue'
import { ExecutionException } from './ExecutionException'

/**
 * Raw container for the positional and named arguments to a function call.
 *
 * Builtin functions don't see this directly — the executor binds them through
 * `bindArgs` (see ArgSchema) and the call body operates on a `BoundArgs`.
 * This class is still used by value-method dispatch (see MethodHandler /
 * NoteMethodHandler), which is not schema-driven.
 */
export class Arguments {
  constructor(
    readonly positional: DslValue[],
    readonly named: Map<string, DslValue> = new Map(),
  ) {}

  get size(): number {
    return this.positional.length
  }

  getPositional(index: number): DslValue | null {
    return this.positional[index] ?? null
  }

  getNamed(name: string): DslValue | null {
    return this.named.get(name) ?? null
  }

  require(index: number, paramName: string = `argument ${index}`): DslValue {
    const val = this.positional[index]
    if (val === undefined) throw new ExecutionException(`Missing required ${paramName}`)
    return val
  }

  requireExactCount(count: number, funcName: string): void {
    if (this.size !== count) {
      throw new ExecutionException(`'${funcName}' requires ${count} arguments, got ${this.size}`)
    }
  }

  requireString(index: number, funcName: string, paramName: string = `argument ${index + 1}`): StringVal {
    const arg = this.positional[index]
    if (arg === undefined) throw new ExecutionException(`'${funcName}' missing ${paramName}`)
    if (arg.kind !== 'StringVal') {
      throw new ExecutionException(`'${funcName}' ${paramName} must be a string, got ${typeName(arg)}`)
    }
    return arg
  }

  requireBoolean(index: number, funcName: string, paramName: string = `argument ${index + 1}`): BooleanVal {
    const arg = this.positional[index]
    if (arg === undefined) throw new ExecutionException(`'${funcName}' missing ${paramName}`)
    if (arg.kind !== 'BooleanVal') {
      throw new ExecutionException(`'${funcName}' ${paramName} must be a boolean, got ${typeName(arg)}`)
    }
    return arg
  }
}
