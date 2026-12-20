import type { Directive, Expression } from '../language/Expression'
import { containsDynamicCalls } from '../language/DynamicCallAnalyzer'
import type { DslValue, LambdaVal } from './DslValue'
import {
  numberVal,
  stringVal,
  lambdaVal,
  compilePattern,
  typeName,
  UNDEFINED,
} from './DslValue'
import { Arguments } from './Arguments'
import { bindArgs } from './ArgSchema'
import { Environment } from './Environment'
import { ExecutionException } from './ExecutionException'
import { BuiltinRegistry } from './BuiltinRegistry'
import { normalize } from '../cache/AstNormalizer'
import { callMethod } from './MethodHandler'
import * as NotePropertyHandler from './NotePropertyHandler'
import { callNoteMethod } from './NoteMethodHandler'
import { taskAttribute } from '../taskAttributes'

/**
 * Evaluates DSL expressions and produces runtime values.
 *
 * Evaluation is synchronous. Async note writes (NotePropertyHandler.setProperty,
 * NoteMethodHandler.callNoteMethod, async builtins like `new`/`maybe_new`) are
 * issued during evaluation but their Promises are routed through env.trackMutation —
 * errors land in env.getMutationErrors() and callers that need to wait for writes
 * to commit can `await env.awaitMutations()`.
 */
export class Executor {
  execute(directive: Directive, env: Environment = Environment.create()): DslValue {
    const execEnv = this.createExecutionEnvironment(env)
    const result = this.evaluate(directive.expression, execEnv)
    this.validateTemporalResult(result, directive.expression, directive.startPosition)
    return result
  }

  evaluate(expr: Expression, env: Environment): DslValue {
    switch (expr.kind) {
      case 'NumberLiteral': return numberVal(expr.value)
      case 'StringLiteral': return stringVal(expr.value)
      case 'CallExpr': return this.evaluateCall(expr, env)
      case 'PatternExpr': return compilePattern(expr.elements)
      case 'CurrentNoteRef': return this.evaluateCurrentNoteRef(expr, env)
      case 'PropertyAccess': return this.evaluatePropertyAccess(expr, env)
      case 'Assignment': return this.evaluateAssignment(expr, env)
      case 'StatementList': return this.evaluateStatementList(expr, env)
      case 'VariableRef': return this.evaluateVariableRef(expr, env)
      case 'MethodCall': return this.evaluateMethodCall(expr, env)
      case 'LambdaExpr': return this.evaluateLambda(expr, env)
      case 'LambdaInvocation': return this.evaluateLambdaInvocation(expr, env)
      case 'OnceExpr': return this.evaluateOnce(expr, env)
      case 'RefreshExpr': return this.evaluateRefresh(expr, env)
    }
  }

  invokeLambda(lambda: LambdaVal, args: DslValue[]): DslValue {
    const localEnv = (lambda.capturedEnv as Environment).child()
    lambda.params.forEach((param, i) => {
      localEnv.define(param, args[i]!)
    })
    return this.evaluate(lambda.body, localEnv)
  }

  // ---- Private evaluation methods ----

  private createExecutionEnvironment(baseEnv: Environment): Environment {
    if (baseEnv.getExecutor()) return baseEnv
    return baseEnv.withExecutor(this)
  }

  private validateTemporalResult(result: DslValue, expr: Expression, position: number): void {
    if (!containsDynamicCalls(expr)) return
    if (result.kind === 'DateVal' || result.kind === 'TimeVal' || result.kind === 'DateTimeVal') {
      if (expr.kind !== 'OnceExpr' && expr.kind !== 'RefreshExpr') {
        throw new ExecutionException(
          `Bare ${typeName(result)} value is not allowed. Use once{${typeName(result)}} to capture a snapshot, or refresh{...} to specify when to update.`,
          position,
        )
      }
    }
  }

  private evaluateLambda(expr: Expression & { kind: 'LambdaExpr' }, env: Environment): DslValue {
    return lambdaVal(expr.params, expr.body, env.capture())
  }

  private evaluateLambdaInvocation(expr: Expression & { kind: 'LambdaInvocation' }, env: Environment): DslValue {
    const lv = this.evaluateLambda(expr.lambda, env) as LambdaVal
    const argValues = expr.args.map((a) => this.evaluate(a, env))
    if (argValues.length !== lv.params.length) {
      throw new ExecutionException(`Lambda requires ${lv.params.length} argument(s), got ${argValues.length}`, expr.position)
    }
    if (expr.namedArgs.length > 0) {
      throw new ExecutionException('Named arguments not supported for lambda invocation', expr.position)
    }
    return this.invokeLambda(lv, argValues)
  }

  private evaluateOnce(expr: Expression & { kind: 'OnceExpr' }, env: Environment): DslValue {
    const normalized = normalize(expr.body)
    const lineBranchId = env.getLineBranchId()
    const cacheKey = lineBranchId ? `${lineBranchId}:${normalized}` : normalized
    const cache = env.getOrCreateOnceCache()
    const cached = cache.get(cacheKey)
    if (cached) return cached
    const result = this.evaluate(expr.body, env)
    cache.put(cacheKey, result)
    return result
  }

  private evaluateRefresh(expr: Expression & { kind: 'RefreshExpr' }, env: Environment): DslValue {
    return this.evaluate(expr.body, env)
  }

  private evaluateCurrentNoteRef(expr: Expression & { kind: 'CurrentNoteRef' }, env: Environment): DslValue {
    const note = env.getCurrentNote()
    if (!note) throw new ExecutionException('No current note in context (use {.} only within a note)', expr.position)
    return note
  }

  private evaluatePropertyAccess(expr: Expression & { kind: 'PropertyAccess' }, env: Environment): DslValue {
    const target = this.evaluate(expr.target, env)
    if (target.kind === 'NoteVal') return NotePropertyHandler.getProperty(target, expr.property, env)
    throw new ExecutionException(`Cannot access property '${expr.property}' on ${typeName(target)}`, expr.position)
  }

  private evaluateAssignment(expr: Expression & { kind: 'Assignment' }, env: Environment): DslValue {
    const value = this.evaluate(expr.value, env)

    if (expr.target.kind === 'VariableRef') {
      env.define(expr.target.name, value)
    } else if (expr.target.kind === 'PropertyAccess') {
      // `{.due: …}` etc. are inert attributes of the line's own task (NotePropertyHandler.setProperty):
      // they need no note, so a line rendered outside one (a completed occurrence) doesn't error.
      if (expr.target.target.kind === 'CurrentNoteRef' && taskAttribute(expr.target.property)) return value
      const targetObj = this.evaluate(expr.target.target, env)
      if (targetObj.kind === 'NoteVal') {
        env.trackMutation(NotePropertyHandler.setProperty(targetObj, expr.target.property, value, env))
      } else {
        throw new ExecutionException(`Cannot assign to property '${expr.target.property}' on ${typeName(targetObj)}`, expr.position)
      }
    } else if (expr.target.kind === 'CurrentNoteRef') {
      throw new ExecutionException('Cannot assign directly to current note. Use property assignment like {.path: value}', expr.position)
    } else {
      throw new ExecutionException('Invalid assignment target', expr.position)
    }

    return value
  }

  private evaluateStatementList(expr: Expression & { kind: 'StatementList' }, env: Environment): DslValue {
    let result: DslValue = stringVal('')
    for (const statement of expr.statements) {
      result = this.evaluate(statement, env)
    }
    return result
  }

  private evaluateVariableRef(expr: Expression & { kind: 'VariableRef' }, env: Environment): DslValue {
    const val = env.get(expr.name)
    if (val === null) throw new ExecutionException(`Undefined variable '${expr.name}'`, expr.position)
    return val
  }

  private evaluateMethodCall(expr: Expression & { kind: 'MethodCall' }, env: Environment): DslValue {
    const target = this.evaluate(expr.target, env)
    const positionalArgs = expr.args.map((a) => this.evaluate(a, env))
    const namedArgs = new Map(expr.namedArgs.map((na) => [na.name, this.evaluate(na.value, env)]))
    const args = new Arguments(positionalArgs, namedArgs)

    if (target.kind === 'NoteVal') {
      const result = callNoteMethod(target, expr.methodName, args, env, expr.position)
      // callNoteMethod is async; the resolved DslValue isn't available synchronously.
      // Track the Promise for error surfacing and write completion; return the
      // pre-mutation NoteVal as the directive's sync result.
      env.trackMutation(result)
      return target
    }
    return callMethod(target, expr.methodName, args, expr.position)
  }

  private evaluateCall(expr: Expression & { kind: 'CallExpr' }, env: Environment): DslValue {
    const variableValue = env.get(expr.name)
    if (variableValue !== null) {
      if (variableValue.kind === 'LambdaVal') {
        const argValues = expr.args.map((a) => this.evaluate(a, env))
        if (argValues.length !== variableValue.params.length) {
          throw new ExecutionException(`Lambda requires ${variableValue.params.length} argument(s), got ${argValues.length}`, expr.position)
        }
        if (expr.namedArgs.length > 0) {
          throw new ExecutionException('Named arguments not supported for lambda invocation', expr.position)
        }
        return this.invokeLambda(variableValue, argValues)
      }
      if (expr.args.length === 0 && expr.namedArgs.length === 0) return variableValue
      throw new ExecutionException(`Cannot call ${typeName(variableValue)} as a function`, expr.position)
    }

    const fn = BuiltinRegistry.get(expr.name)
    if (!fn) throw new ExecutionException(`Unknown function or variable '${expr.name}'`, expr.position)

    const positionalValues = expr.args.map((a) => this.evaluate(a, env))
    const namedValues = new Map(expr.namedArgs.map((na) => [na.name, this.evaluate(na.value, env)]))
    const rawArgs = new Arguments(positionalValues, namedValues)
    const bound = bindArgs(expr.name, rawArgs, fn.schema)

    let result: DslValue | Promise<DslValue>
    try {
      result = fn.call(bound, env)
    } catch (e) {
      if (e instanceof ExecutionException) throw e
      throw new ExecutionException(`Error in '${expr.name}': ${(e as Error).message}`, expr.position)
    }
    if (result instanceof Promise) {
      // Async builtin (e.g., `new`, `maybe_new`). Track for error surfacing and
      // write completion; return UNDEFINED as the sync placeholder.
      env.trackMutation(result.catch((e) => {
        if (e instanceof ExecutionException) throw e
        throw new ExecutionException(`Error in '${expr.name}': ${(e as Error).message}`, expr.position)
      }))
      return UNDEFINED
    }
    return result
  }
}
