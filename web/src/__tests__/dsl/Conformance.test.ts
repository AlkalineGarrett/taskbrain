import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { note as makeNote } from "../factories"
import { Lexer } from '../../dsl/language/Lexer'
import { Parser } from '../../dsl/language/Parser'
import { Executor } from '../../dsl/runtime/Executor'
import { Environment } from '../../dsl/runtime/Environment'
import { serializeValue, toDisplayString } from '../../dsl/runtime/DslValue'

// Executes dsl-conformance/corpus.json.
// Shared corpus also exercised by app/src/test/java/org/alkaline/taskbrain/dsl/ConformanceTest.kt.
// Format documented in dsl-conformance/README.md.

interface ExpectedShape {
  type: string
  value: unknown
}

interface NoteLineSpec {
  content: string
  branchId: string
  parentBranchId?: string | null
}

interface NoteSpec {
  id: string
  path?: string
  content?: string
  /** Optional per-line structure (branchId + structural parent). Needed by
   *  builtins like `hopper` that walk a note's child tree; when omitted the
   *  note's `lines` defaults to a single line of the joined `content`. */
  lines?: NoteLineSpec[]
}

interface EnvSpec {
  mockedTime?: string
  currentNote?: NoteSpec
  notes?: NoteSpec[]
}

interface Case {
  name: string
  directive: string
  env?: EnvSpec
  expected: ExpectedShape
  /** How the value renders in a chip (toDisplayString); pinned so display can't drift by platform. */
  expectedDisplay?: string
}

interface DivergentCase {
  name: string
  directive: string
  reason: string
}

interface Corpus {
  cases: Case[]
  knownDivergent: DivergentCase[]
}

function parseMockedTime(iso: string): Date {
  // ISO `YYYY-MM-DDTHH:mm:ss` in local time. Both runners interpret it as local
  // wall-clock — date/time builtins reflect what the user sees on their clock,
  // and the corpus is read against a local-time mockedTime hook.
  const m = iso.match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})$/)
  if (!m) throw new Error(`Invalid mockedTime in corpus: ${iso}`)
  return new Date(+m[1]!, +m[2]! - 1, +m[3]!, +m[4]!, +m[5]!, +m[6]!)
}

function noteFromSpec(spec: NoteSpec) {
  return makeNote({
    id: spec.id,
    userId: 'conformance-user',
    path: spec.path ?? '',
    text: spec.content ?? '',
    ...(spec.lines
      ? { lines: spec.lines.map((l) => ({ content: l.content, branchId: l.branchId, parentBranchId: l.parentBranchId ?? null })) }
      : {}),
  })
}

function buildEnv(spec: Case['env']): Environment {
  // Use Environment.create with a context partial so mockedTime + currentNote
  // can both be set in a single root-env construction (the instance method
  // .withMockedTime exists but there's no instance .withCurrentNote, so chain
  // construction wouldn't compose).
  const ctx: Parameters<typeof Environment.create>[0] = {}
  if (spec?.mockedTime) ctx.mockedTime = parseMockedTime(spec.mockedTime)
  if (spec?.currentNote) ctx.currentNote = noteFromSpec(spec.currentNote)
  if (spec?.notes) ctx.notes = spec.notes.map(noteFromSpec)
  return Environment.create(ctx)
}

// Coerce integer-valued numbers so web's `42` compares equal to Android's
// `42.0` (Android NumberVal value is always Double; JSON parsing here gives
// number). Recurses through nested objects and arrays.
function normalize(value: unknown): unknown {
  if (typeof value === 'number') return Number.isInteger(value) ? value : value
  if (Array.isArray(value)) return value.map(normalize)
  if (value !== null && typeof value === 'object') {
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(value)) out[k] = normalize(v)
    return out
  }
  return value
}

const corpusPath = resolve(__dirname, '../../../../dsl-conformance/corpus.json')
const corpus = JSON.parse(readFileSync(corpusPath, 'utf-8')) as Corpus
// Guard against a corpus refactor accidentally emptying `cases` — Vitest would
// otherwise report 0 tests run instead of failing.
if (corpus.cases.length === 0) throw new Error('Conformance corpus has no `cases` — refusing to false-pass.')

describe('DSL conformance corpus', () => {
  for (const c of corpus.cases) {
    it(c.name, async () => {
      const tokens = new Lexer(c.directive).tokenize()
      const directive = new Parser(tokens, c.directive).parseDirective()
      const env = buildEnv(c.env)
      const result = new Executor().execute(directive, env)
      await env.awaitMutations()
      expect(env.getMutationErrors()).toEqual([])
      const actual = normalize(serializeValue(result))
      expect(actual).toEqual(normalize(c.expected))
      if (c.expectedDisplay !== undefined) expect(toDisplayString(result)).toBe(c.expectedDisplay)
    })
  }

  // Known-divergent cases are listed as skipped, not executed. Documented in docs/cross-platform-non-parity.md.
  for (const c of corpus.knownDivergent) {
    it.skip(`[divergent] ${c.name} — ${c.reason}`, () => {})
  }
})
