import { readFileSync } from 'node:fs'
import path from 'node:path'
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest'
import { deleteApp, initializeApp, type FirebaseApp } from 'firebase/app'
import {
  collection, collectionGroup, connectFirestoreEmulator, deleteDoc, deleteField, doc, getDoc, getDocs,
  getFirestore, query, setDoc, terminate, updateDoc, where, type Firestore,
} from 'firebase/firestore'
import { occurrenceToDoc } from '@/data/LineHistoryRepository'

/**
 * The PRODUCTION rules (firestore.rules — not the permissive emulator file), loaded into a
 * dedicated project id on the shared emulator so the dev project's rules are untouched. Docs are
 * seeded through the emulator's admin path (bypasses rules); every assertion goes through the
 * real client SDK as an allowlisted user, an outsider, or signed out.
 */
const PROJECT = 'taskbrain-rules-test'
const HOST = '127.0.0.1'
const PORT = 8080
const BASE = `http://${HOST}:${PORT}`
const OWNER = 'USER_ID_1' // the allowlist placeholders in firestore.rules
const OTHER = 'USER_ID_2'
const STRANGER = 'not-allowlisted'

const apps: FirebaseApp[] = []
function client(uid: string | null): Firestore {
  const app = initializeApp({ projectId: PROJECT, apiKey: 'fake' }, `rules-${uid}-${apps.length}`)
  apps.push(app)
  const db = getFirestore(app)
  connectFirestoreEmulator(db, HOST, PORT, uid ? { mockUserToken: { sub: uid, user_id: uid } } : undefined)
  return db
}

const toValue = (v: unknown): unknown =>
  v === null ? { nullValue: null }
    : typeof v === 'string' ? { stringValue: v }
    : typeof v === 'number' ? { integerValue: String(v) }
    : Array.isArray(v) ? { arrayValue: { values: v.map(toValue) } }
    : (() => { throw new Error(`unsupported seed value ${JSON.stringify(v)}`) })()

/** Write a doc as the emulator admin (rules bypassed). */
async function seed(docPath: string, data: Record<string, unknown>): Promise<void> {
  const fields = Object.fromEntries(Object.entries(data).map(([k, v]) => [k, toValue(v)]))
  const res = await fetch(`${BASE}/v1/projects/${PROJECT}/databases/(default)/documents/${docPath}`, {
    method: 'PATCH', headers: { Authorization: 'Bearer owner', 'Content-Type': 'application/json' },
    body: JSON.stringify({ fields }),
  })
  if (!res.ok) throw new Error(`seed ${docPath}: ${res.status} ${await res.text()}`)
}

const allowed = (p: Promise<unknown>) => expect(p).resolves.not.toThrow()
const denied = (p: Promise<unknown>) => expect(p).rejects.toMatchObject({ code: 'permission-denied' })

let owner: Firestore, other: Firestore, stranger: Firestore, anon: Firestore

beforeAll(async () => {
  const rules = readFileSync(path.resolve(__dirname, '../../firestore.rules'), 'utf8')
  const res = await fetch(`${BASE}/emulator/v1/projects/${PROJECT}:securityRules`, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ rules: { files: [{ name: 'firestore.rules', content: rules }] } }),
  }).catch((e: unknown) => { throw new Error(`Firestore emulator not reachable at ${BASE} (scripts/test-env-up.sh): ${String(e)}`) })
  if (!res.ok) throw new Error(`loading rules: ${res.status} ${await res.text()}`)
  owner = client(OWNER); other = client(OTHER); stranger = client(STRANGER); anon = client(null)
})

beforeEach(async () => {
  await fetch(`${BASE}/emulator/v1/projects/${PROJECT}/databases/(default)/documents`, { method: 'DELETE' })
})

afterAll(async () => {
  await Promise.all(apps.map(async (app) => { await terminate(getFirestore(app)); await deleteApp(app) }))
})

describe('notes', () => {
  it('create: only an allowlisted user, only as themselves', async () => {
    await allowed(setDoc(doc(owner, 'notes/n1'), { userId: OWNER, content: 'x' }))
    await denied(setDoc(doc(owner, 'notes/n2'), { userId: OTHER, content: 'x' }))
    await denied(setDoc(doc(owner, 'notes/n3'), { content: 'no owner' }))
    await denied(setDoc(doc(stranger, 'notes/n4'), { userId: STRANGER, content: 'x' }))
    await denied(setDoc(doc(anon, 'notes/n5'), { userId: OWNER, content: 'x' }))
  })

  it('get: own note or a missing doc; never another user\'s', async () => {
    await seed('notes/mine', { userId: OWNER, content: 'x' })
    await seed('notes/theirs', { userId: OTHER, content: 'y' })
    await allowed(getDoc(doc(owner, 'notes/mine')))
    await allowed(getDoc(doc(owner, 'notes/missing')))
    await denied(getDoc(doc(owner, 'notes/theirs')))
    await denied(getDoc(doc(stranger, 'notes/mine')))
  })

  it('list: only filtered to the caller\'s userId', async () => {
    await seed('notes/mine', { userId: OWNER, content: 'x' })
    await seed('notes/theirs', { userId: OTHER, content: 'y' })
    const mine = await getDocs(query(collection(owner, 'notes'), where('userId', '==', OWNER)))
    expect(mine.docs.map((d) => d.id)).toEqual(['mine'])
    await denied(getDocs(collection(owner, 'notes')))
  })

  it('update / delete: own note only', async () => {
    await seed('notes/mine', { userId: OWNER, content: 'x' })
    await seed('notes/theirs', { userId: OTHER, content: 'y' })
    await allowed(updateDoc(doc(owner, 'notes/mine'), { content: 'edited', parentNoteId: null, rootNoteId: null }))
    await denied(updateDoc(doc(owner, 'notes/theirs'), { content: 'edited' }))
    await denied(deleteDoc(doc(owner, 'notes/theirs')))
    await allowed(deleteDoc(doc(owner, 'notes/mine')))
  })
})

describe('an update cannot hand a doc to another account', () => {
  it('notes: userId can\'t be changed or removed; ordinary merge updates still work', async () => {
    await seed('notes/mine', { userId: OWNER, content: 'x' })
    await denied(updateDoc(doc(owner, 'notes/mine'), { userId: OTHER }))
    await denied(updateDoc(doc(owner, 'notes/mine'), { userId: deleteField() }))
    await allowed(setDoc(doc(owner, 'notes/mine'), { content: 'merged' }, { merge: true }))
  })

  it('directiveResults: userId can\'t be changed; a legacy doc can be claimed by its writer', async () => {
    await seed('notes/n/directiveResults/mine', { userId: OWNER, result: 'a' })
    await seed('notes/n/directiveResults/legacy', { result: 'b' })
    await denied(updateDoc(doc(owner, 'notes/n/directiveResults/mine'), { userId: OTHER }))
    await denied(updateDoc(doc(owner, 'notes/n/directiveResults/legacy'), { userId: OTHER }))
    await allowed(setDoc(doc(owner, 'notes/n/directiveResults/legacy'), { userId: OWNER, result: 'c' }))
  })

  it('lineHistory: userId can\'t be changed', async () => {
    await seed('lineHistory/b1/occurrences/mine', { userId: OWNER, branchId: 'b1', anchorMs: 1 })
    await denied(updateDoc(doc(owner, 'lineHistory/b1/occurrences/mine'), { userId: OTHER }))
    await allowed(updateDoc(doc(owner, 'lineHistory/b1/occurrences/mine'), { glyph: '☑' }))
  })
})

describe('notes/{id}/directiveResults', () => {
  it('own results and legacy (no userId) results are accessible; another user\'s are not', async () => {
    await seed('notes/n/directiveResults/mine', { userId: OWNER, result: 'a' })
    await seed('notes/n/directiveResults/legacy', { result: 'b' })
    await seed('notes/n/directiveResults/theirs', { userId: OTHER, result: 'c' })
    await allowed(setDoc(doc(owner, 'notes/n/directiveResults/new'), { userId: OWNER, result: 'd' }))
    await denied(setDoc(doc(owner, 'notes/n/directiveResults/forged'), { userId: OTHER, result: 'd' }))
    await allowed(getDoc(doc(owner, 'notes/n/directiveResults/mine')))
    await allowed(getDoc(doc(owner, 'notes/n/directiveResults/legacy')))
    await denied(getDoc(doc(owner, 'notes/n/directiveResults/theirs')))
    await allowed(getDocs(collection(owner, 'notes/n/directiveResults')))
    await denied(getDocs(collection(stranger, 'notes/n/directiveResults')))
  })
})

describe('lineHistory occurrences', () => {
  const entry = { branchId: 'b1', anchorMs: 1000, glyph: '☑', due: '2026-12-10T09:00:00', resolvedAt: null }

  it('the app\'s own occurrence doc (occurrenceToDoc) can be created; a forged or unowned one cannot', async () => {
    await allowed(setDoc(doc(owner, 'lineHistory/b1/occurrences/o1'), occurrenceToDoc(entry, OWNER)))
    await denied(setDoc(doc(owner, 'lineHistory/b1/occurrences/o2'), occurrenceToDoc(entry, OTHER)))
    const { userId: _omitted, ...unowned } = occurrenceToDoc(entry, OWNER)
    await denied(setDoc(doc(owner, 'lineHistory/b1/occurrences/o3'), unowned))
  })

  it('get / delete: own only; list: any allowlisted user; collection group: filtered to the caller', async () => {
    await seed('lineHistory/b1/occurrences/mine', { userId: OWNER, branchId: 'b1', anchorMs: 1 })
    await seed('lineHistory/b1/occurrences/theirs', { userId: OTHER, branchId: 'b1', anchorMs: 2 })
    await allowed(getDoc(doc(owner, 'lineHistory/b1/occurrences/mine')))
    await denied(getDoc(doc(owner, 'lineHistory/b1/occurrences/theirs')))
    await denied(deleteDoc(doc(owner, 'lineHistory/b1/occurrences/theirs')))
    await allowed(getDocs(collection(owner, 'lineHistory/b1/occurrences')))
    await denied(getDocs(collection(stranger, 'lineHistory/b1/occurrences')))
    const mine = await getDocs(query(collectionGroup(owner, 'occurrences'), where('userId', '==', OWNER)))
    expect(mine.docs.map((d) => d.id)).toEqual(['mine'])
    await denied(getDocs(collectionGroup(owner, 'occurrences')))
  })
})

describe('users/{userId}', () => {
  it('the user doc and everything under it: own path only', async () => {
    await allowed(setDoc(doc(owner, `users/${OWNER}`), { lastWrite: 1 }, { merge: true }))
    await allowed(setDoc(doc(owner, `users/${OWNER}/alarms/a1`), { x: 1 }))
    await allowed(setDoc(doc(owner, `users/${OWNER}/deep/d/nested/n`), { x: 1 }))
    await allowed(getDocs(collection(owner, `users/${OWNER}/alarms`)))
    await denied(setDoc(doc(owner, `users/${OTHER}`), { lastWrite: 1 }))
    await denied(getDoc(doc(owner, `users/${OTHER}/alarms/a1`)))
    await denied(setDoc(doc(stranger, `users/${STRANGER}/alarms/a1`), { x: 1 }))
  })
})

describe('everything else', () => {
  it('is denied by default', async () => {
    await denied(setDoc(doc(owner, 'somethingElse/x'), { userId: OWNER }))
    await denied(getDocs(collection(owner, 'somethingElse')))
  })
})
