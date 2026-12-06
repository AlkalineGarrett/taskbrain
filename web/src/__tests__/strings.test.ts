import { readFileSync } from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'

/** Every `android(key, text)` in strings.ts has the same text as that key in Android's strings.xml. */
const ROOT = path.resolve(__dirname, '../../..')
const decode = (s: string) => s.replace(/\\u([0-9a-fA-F]{4})/g, (_, h: string) => String.fromCharCode(parseInt(h, 16))).replace(/\\'/g, "'")

function androidStrings(): Map<string, string> {
  const xml = new DOMParser().parseFromString(readFileSync(path.join(ROOT, 'app/src/main/res/values/strings.xml'), 'utf8'), 'application/xml')
  const out = new Map<string, string>()
  for (const el of Array.from(xml.getElementsByTagName('string'))) {
    let text = el.textContent ?? ''
    if (text.startsWith('"') && text.endsWith('"')) text = text.slice(1, -1)
    out.set(el.getAttribute('name')!, text.replace(/\\'/g, "'").replace(/\\"/g, '"').replace(/\\n/g, '\n'))
  }
  return out
}

describe('strings shared with Android', () => {
  it('match strings.xml', () => {
    const android = androidStrings()
    const source = readFileSync(path.join(ROOT, 'web/src/strings.ts'), 'utf8')
    const pairs = [...source.matchAll(/android\('(\w+)', '((?:[^'\\]|\\.)*)'\)/g)]
    expect(pairs.length).toBeGreaterThan(100)
    const mismatches = pairs.flatMap(([, key, raw]) => {
      const web = decode(raw!)
      const xml = android.get(key!)
      return xml === web ? [] : [`${key}: web ${JSON.stringify(web)} vs Android ${xml === undefined ? '(missing)' : JSON.stringify(xml)}`]
    })
    expect(mismatches).toEqual([])
  })
})
