import { describe, it, expect } from 'vitest'
import { bindArgs, type ArgSchema } from '../../../dsl/runtime/ArgSchema'
import { Arguments } from '../../../dsl/runtime/Arguments'
import {
  numberVal, stringVal, booleanVal, listVal, dateVal, UNDEFINED,
} from '../../../dsl/runtime/DslValue'

function args(positional: any[], named: Record<string, any> = {}): Arguments {
  return new Arguments(positional, new Map(Object.entries(named)))
}

describe('bindArgs', () => {
  describe('scalar→string coercion', () => {
    it('coerces a date passed where a string is expected (e.g. maybe_content: date)', () => {
      const schema: ArgSchema = { named: [{ name: 'maybe_content', type: 'string' }] }
      const bound = bindArgs('maybe_new', args([], { maybe_content: dateVal('2026-08-13') }), schema)
      expect(bound.named.get('maybe_content')).toEqual(stringVal('2026-08-13'))
    })

    it('does NOT coerce a number (a number where a string is expected stays a type error)', () => {
      const schema: ArgSchema = { named: [{ name: 'content', type: 'string' }] }
      expect(() => bindArgs('new', args([], { content: numberVal(42) }), schema)).toThrowError(/must be a string/)
    })

    it('still rejects a non-displayable value (e.g. boolean) where a string is expected', () => {
      const schema: ArgSchema = { named: [{ name: 'content', type: 'string' }] }
      expect(() => bindArgs('new', args([], { content: booleanVal(true) }), schema)).toThrowError(/must be a string/)
    })
  })

  describe('positional arity', () => {
    it('accepts exact count', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'a', type: 'number' }, { name: 'b', type: 'number' }],
      }
      const bound = bindArgs('add', args([numberVal(1), numberVal(2)]), schema)
      expect(bound.positional).toEqual([numberVal(1), numberVal(2)])
    })

    it('reports missing required positional by name', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'a', type: 'number' }, { name: 'b', type: 'number' }],
      }
      expect(() => bindArgs('add', args([numberVal(1)]), schema)).toThrowError(/requires 2 positional arguments, got 1 \(missing 'b'\)/)
    })

    it('rejects extra positionals when no rest declared', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'a', type: 'number' }],
      }
      expect(() => bindArgs('neg', args([numberVal(1), numberVal(2)]), schema))
        .toThrowError(/takes 1 positional argument, got 2/)
    })

    it('applies default for omitted optional positional', () => {
      const schema: ArgSchema = {
        positionals: [
          { name: 'a', type: 'number' },
          { name: 'b', type: 'number', default: numberVal(10) },
        ],
      }
      const bound = bindArgs('f', args([numberVal(1)]), schema)
      expect(bound.positional).toEqual([numberVal(1), numberVal(10)])
    })
  })

  describe('positional type checks', () => {
    it('reports wrong type with type name', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'days', type: 'number' }],
      }
      expect(() => bindArgs('add_days', args([stringVal('x')]), schema))
        .toThrowError(/argument 'days' must be a number, got string/)
    })

    it('accepts any kind for type "any"', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'v', type: 'any' }],
      }
      expect(bindArgs('f', args([stringVal('x')]), schema).positional[0]).toEqual(stringVal('x'))
      expect(bindArgs('f', args([UNDEFINED]), schema).positional[0]).toEqual(UNDEFINED)
    })

    it('accepts union member', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'v', type: { union: ['number', 'string'] } }],
      }
      expect(bindArgs('f', args([stringVal('x')]), schema).positional[0]).toEqual(stringVal('x'))
      expect(bindArgs('f', args([numberVal(1)]), schema).positional[0]).toEqual(numberVal(1))
    })

    it('rejects non-union value with type listed', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'v', type: { union: ['number', 'string'] } }],
      }
      expect(() => bindArgs('f', args([booleanVal(true)]), schema))
        .toThrowError(/must be a number or a string, got boolean/)
    })
  })

  describe('scalar to list coercion', () => {
    it('wraps a scalar T as a one-item list of T', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'items', type: { list: 'number' } }],
      }
      const bound = bindArgs('f', args([numberVal(42)]), schema)
      const list = bound.positional[0]!
      expect(list.kind).toBe('ListVal')
      expect((list as any).items).toEqual([numberVal(42)])
    })

    it('passes a list of T through unchanged', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'items', type: { list: 'number' } }],
      }
      const inputList = listVal([numberVal(1), numberVal(2)])
      const bound = bindArgs('f', args([inputList]), schema)
      expect(bound.positional[0]).toBe(inputList)
    })

    it('rejects scalar of wrong type for list of T', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'items', type: { list: 'number' } }],
      }
      expect(() => bindArgs('f', args([stringVal('x')]), schema))
        .toThrowError(/must be a list of a number, got string/)
    })

    it('rejects list with wrong item type', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'items', type: { list: 'number' } }],
      }
      expect(() => bindArgs('f', args([listVal([numberVal(1), stringVal('x')])]), schema))
        .toThrowError(/argument 'items' list item at index 1 must be a number, got string/)
    })

    it('accepts list of any for { list: "any" }', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'items', type: { list: 'any' } }],
      }
      const bound = bindArgs('f', args([listVal([numberVal(1), stringVal('x')])]), schema)
      expect((bound.positional[0] as any).items).toHaveLength(2)
    })
  })

  describe('rest (variadic)', () => {
    it('collects trailing positionals into rest', () => {
      const schema: ArgSchema = {
        rest: { name: 'parts', type: 'any' },
      }
      const bound = bindArgs('string', args([stringVal('a'), numberVal(1)]), schema)
      expect(bound.rest).toEqual([stringVal('a'), numberVal(1)])
      expect(bound.positional).toEqual([])
    })

    it('rest type-checks each item', () => {
      const schema: ArgSchema = {
        rest: { name: 'nums', type: 'number' },
      }
      expect(() => bindArgs('sum', args([numberVal(1), stringVal('x')]), schema))
        .toThrowError(/'nums' must be a number, got string/)
    })

    it('rest empty when no extra args', () => {
      const schema: ArgSchema = {
        positionals: [{ name: 'a', type: 'number' }],
        rest: { name: 'tail', type: 'number' },
      }
      const bound = bindArgs('f', args([numberVal(1)]), schema)
      expect(bound.rest).toEqual([])
    })
  })

  describe('named arguments', () => {
    it('binds named arg with declared type', () => {
      const schema: ArgSchema = {
        named: [{ name: 'path', type: 'string' }],
      }
      const bound = bindArgs('new', args([], { path: stringVal('a/b') }), schema)
      expect(bound.named.get('path')).toEqual(stringVal('a/b'))
    })

    it('applies named default when omitted', () => {
      const schema: ArgSchema = {
        named: [{ name: 'order', type: 'string', default: stringVal('ascending') }],
      }
      const bound = bindArgs('sort', args([], {}), schema)
      expect(bound.named.get('order')).toEqual(stringVal('ascending'))
    })

    it('null for optional named arg without default', () => {
      const schema: ArgSchema = {
        named: [{ name: 'where', type: 'lambda', optional: true }],
      }
      const bound = bindArgs('find', args([], {}), schema)
      expect(bound.named.get('where')).toBeNull()
    })

    it('reports missing required named', () => {
      const schema: ArgSchema = {
        named: [{ name: 'path', type: 'string' }],
      }
      expect(() => bindArgs('new', args([], {}), schema))
        .toThrowError(/missing required named argument 'path'/)
    })

    it('rejects unknown named by default', () => {
      const schema: ArgSchema = {
        named: [{ name: 'path', type: 'string' }],
      }
      expect(() => bindArgs('new', args([], { path: stringVal('p'), foo: numberVal(1) }), schema))
        .toThrowError(/does not accept named argument 'foo'/)
    })

    it('allows unknown named when allowUnknownNamed', () => {
      const schema: ArgSchema = {
        named: [{ name: 'path', type: 'string' }],
        allowUnknownNamed: true,
      }
      const bound = bindArgs('f', args([], { path: stringVal('p'), foo: numberVal(1) }), schema)
      expect(bound.named.get('path')).toEqual(stringVal('p'))
      expect(bound.named.has('foo')).toBe(false) // not bound, but accepted
    })

    it('type-checks named arg', () => {
      const schema: ArgSchema = {
        named: [{ name: 'days', type: 'number' }],
      }
      expect(() => bindArgs('f', args([], { days: stringVal('x') }), schema))
        .toThrowError(/named argument 'days' must be a number, got string/)
    })

    it('scalar-to-list coerces for named { list: T }', () => {
      const schema: ArgSchema = {
        named: [{ name: 'items', type: { list: 'string' } }],
      }
      const bound = bindArgs('f', args([], { items: stringVal('one') }), schema)
      const v = bound.named.get('items')
      expect(v?.kind).toBe('ListVal')
      expect((v as any).items).toEqual([stringVal('one')])
    })
  })
})

