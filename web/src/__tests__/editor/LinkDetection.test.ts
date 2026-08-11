import { describe, it, expect } from 'vitest'
import { findUrls, hasUrls } from '../../editor/LinkDetection'

describe('findUrls', () => {
  it('finds a bare https URL', () => {
    expect(findUrls('see https://example.com here')).toEqual([
      { start: 4, end: 23, url: 'https://example.com' },
    ])
  })

  it('finds an http URL', () => {
    expect(findUrls('http://example.com')).toEqual([
      { start: 0, end: 18, url: 'http://example.com' },
    ])
  })

  it('trims a trailing sentence period', () => {
    const [u] = findUrls('go to https://example.com.')
    expect(u!.url).toBe('https://example.com')
  })

  it('trims trailing punctuation but keeps path/query', () => {
    const [u] = findUrls('https://example.com/path?q=1, then')
    expect(u!.url).toBe('https://example.com/path?q=1')
  })

  it('strips an unbalanced closing paren but keeps balanced ones', () => {
    const [u] = findUrls('(https://en.wikipedia.org/wiki/Foo_(bar))')
    expect(u!.url).toBe('https://en.wikipedia.org/wiki/Foo_(bar)')
  })

  it('finds multiple URLs with correct offsets', () => {
    const text = 'a http://one.com b https://two.com c'
    const spans = findUrls(text)
    expect(spans.map((s) => s.url)).toEqual(['http://one.com', 'https://two.com'])
    expect(text.slice(spans[0]!.start, spans[0]!.end)).toBe('http://one.com')
    expect(text.slice(spans[1]!.start, spans[1]!.end)).toBe('https://two.com')
  })

  it('ignores a scheme with no host', () => {
    expect(findUrls('https:// nothing')).toEqual([])
  })

  it('ignores non-http schemes and bare domains', () => {
    expect(findUrls('ftp://x.com email foo@bar.com visit example.com')).toEqual([])
  })

  it('returns empty for plain text', () => {
    expect(findUrls('hello world, no links')).toEqual([])
  })
})

describe('hasUrls', () => {
  it('is true when a URL is present', () => {
    expect(hasUrls('check https://x.com')).toBe(true)
  })

  it('is false for plain text', () => {
    expect(hasUrls('no links here')).toBe(false)
  })

  it('is false for a bare domain', () => {
    expect(hasUrls('example.com is not linkified')).toBe(false)
  })
})
