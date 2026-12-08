import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

test.beforeEach(async () => { await clearFirestore() })

/**
 * Phase 3 index smoke test (docs/unified-schedule.md): the derived `attrs` bag makes `.due`
 * queryable without reading content. Writes go through the app's real create and save paths; the
 * query is the shape a server-side "what's due" scan will use — owner filter, range and order on
 * `attrs.due` — and must return exactly the due lines, in due order. Date-only and datetime dues
 * are stored as ISO strings, so they sort chronologically as strings.
 *
 * Limitation: the emulator does not require composite indexes, so this proves the stored values
 * are queryable and correctly ordered, not that production has the (userId, attrs.due) index.
 */
test('attrs.due written by create and save is range-queryable in due order', async ({ page }) => {
  await gotoApp(page)
  const title = unique('due-query')
  const noteId = await seedMultiLineNote(page, [
    title,
    '☐ Late {.due: parse_date("2026-12-20")}',
    '☐ Early {.due: parse_datetime("2026-12-10 09:00")}',
    '☐ Gains a due on save',
    '☐ Middle {.due: parse_datetime("2026-12-15 08:30")}',
  ].join('\n'))
  await waitForNoteInStore(page, noteId)

  // Save path: add a due to the bare task through NoteRepository.saveNote (the editor's save call).
  await page.evaluate(async (id: string) => {
    const cfg = await import('/src/firebase/config.ts')
    const { NoteRepository } = await import('/src/data/NoteRepository.ts')
    const { noteStore } = await import('/src/data/NoteStore.ts')
    const lines = noteStore.getNote(id)!.lines!.map((l) =>
      l.content.endsWith('Gains a due on save') ? { ...l, content: l.content + ' {.due: parse_date("2026-12-12")}' } : l)
    await new NoteRepository(cfg.getDb(), cfg.auth).saveNote(id, lines, null)
  }, noteId)

  const uid = await page.evaluate(async () => (await import('/src/firebase/config.ts')).auth.currentUser!.uid)
  await expect.poll(() => dueOnOrAfter(uid, '2026-12-11')).toEqual([
    ['☐ Gains a due on save {.due: parse_date("2026-12-12")}', '2026-12-12'],
    ['☐ Middle {.due: parse_datetime("2026-12-15 08:30")}', '2026-12-15T08:30'],
    ['☐ Late {.due: parse_date("2026-12-20")}', '2026-12-20'],
  ].map(([content, due]) => [content, expect.stringMatching('^' + due)]))
})

/** (content, attrs.due) of the user's notes with attrs.due >= [from], ordered by attrs.due. */
async function dueOnOrAfter(uid: string, from: string): Promise<[string, string][]> {
  const res = await fetch('http://localhost:8080/v1/projects/adhd-prompter/databases/(default)/documents:runQuery', {
    method: 'POST',
    headers: { Authorization: 'Bearer owner', 'Content-Type': 'application/json' },
    body: JSON.stringify({
      structuredQuery: {
        from: [{ collectionId: 'notes' }],
        where: {
          compositeFilter: {
            op: 'AND',
            filters: [
              { fieldFilter: { field: { fieldPath: 'userId' }, op: 'EQUAL', value: { stringValue: uid } } },
              { fieldFilter: { field: { fieldPath: 'attrs.due' }, op: 'GREATER_THAN_OR_EQUAL', value: { stringValue: from } } },
            ],
          },
        },
        orderBy: [{ field: { fieldPath: 'attrs.due' }, direction: 'ASCENDING' }],
      },
    }),
  })
  if (!res.ok) throw new Error(`runQuery: ${res.status} ${await res.text()}`)
  const rows = (await res.json()) as { document?: { fields: Record<string, { stringValue?: string; mapValue?: { fields: Record<string, { stringValue?: string }> } }> } }[]
  return rows.flatMap((r) => r.document
    ? [[r.document.fields.content!.stringValue!, r.document.fields.attrs!.mapValue!.fields.due!.stringValue!] as [string, string]]
    : [])
}
