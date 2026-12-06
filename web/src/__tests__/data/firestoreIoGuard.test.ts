import { readFileSync, readdirSync, statSync } from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'

/**
 * Every Firestore read/write goes through data/firestoreIo.ts, which records it in the usage
 * report as part of the call (docs/firestore-efficiency.md). Importing an I/O function from the
 * SDK anywhere else, or committing a batch directly, would bypass recording — this keeps that
 * from happening silently.
 */
const IO = ['getDocs', 'getDoc', 'getDocFromServer', 'getDocsFromServer', 'getDocFromCache', 'getDocsFromCache',
  'setDoc', 'updateDoc', 'deleteDoc', 'addDoc', 'onSnapshot', 'runTransaction', 'getCountFromServer']
const SRC = path.resolve(__dirname, '../..')
const ALLOWED = path.join(SRC, 'data', 'firestoreIo.ts')

function sourceFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const p = path.join(dir, name)
    if (statSync(p).isDirectory()) return name === '__tests__' ? [] : sourceFiles(p)
    return /\.tsx?$/.test(name) ? [p] : []
  })
}

describe('Firestore I/O goes through firestoreIo', () => {
  it('no other module imports SDK I/O functions or commits a batch itself', () => {
    const offenders: string[] = []
    for (const file of sourceFiles(SRC)) {
      if (file === ALLOWED) continue
      const text = readFileSync(file, 'utf8')
      for (const m of text.matchAll(/import\s*\{([^}]*)\}\s*from\s*'firebase\/firestore'/g)) {
        const names = m[1]!.split(',').map((s) => s.trim().split(/\s+as\s+/)[0]!.replace(/^type\s+/, ''))
        for (const name of names) if (IO.includes(name)) offenders.push(`${path.relative(SRC, file)}: imports ${name}`)
      }
      if (/\.commit\(\)/.test(text)) offenders.push(`${path.relative(SRC, file)}: calls .commit()`)
    }
    expect(offenders).toEqual([])
  })
})
