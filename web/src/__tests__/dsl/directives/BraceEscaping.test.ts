import { describe, it, expect } from 'vitest'
import { findDirectives } from '../../../dsl/directives/DirectiveFinder'

describe('findDirectives - brace escaping', () => {
  it('should skip escaped opening braces {{', () => {
    const result = findDirectives('text {{ more')
    expect(result).toHaveLength(0)
  })

  it('should skip escaped closing braces }}', () => {
    const result = findDirectives('text }} more')
    expect(result).toHaveLength(0)
  })

  it('should find directive after escaped braces', () => {
    const result = findDirectives('{{ {real} }}')
    expect(result).toHaveLength(1)
    expect(result[0]!.sourceText).toBe('{real}')
  })

  it('should handle escaped braces at start', () => {
    const result = findDirectives('{{escaped}} {real}')
    expect(result).toHaveLength(1)
    expect(result[0]!.sourceText).toBe('{real}')
  })

  it('should handle only escaped braces', () => {
    const result = findDirectives('{{hello}}')
    expect(result).toHaveLength(0)
  })

  it('should not confuse single brace with escaped', () => {
    const result = findDirectives('{normal}')
    expect(result).toHaveLength(1)
    expect(result[0]!.sourceText).toBe('{normal}')
  })

  it('should handle mixed escaped and real directives', () => {
    const result = findDirectives('{{literal}} {dir1} text {dir2}')
    expect(result).toHaveLength(2)
    expect(result[0]!.sourceText).toBe('{dir1}')
    expect(result[1]!.sourceText).toBe('{dir2}')
  })

  it('should handle nested braces inside directive normally', () => {
    // Inside a directive, braces are tracked normally (no escaping)
    const result = findDirectives('{once{inner}}')
    expect(result).toHaveLength(1)
    expect(result[0]!.sourceText).toBe('{once{inner}}')
  })
})
