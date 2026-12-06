import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

test.beforeEach(async () => { await clearFirestore() })

/**
 * Live arrival (docs/task-prominence.md): a FUTURE line moves down into ACTIVE when its start
 * passes, in the open editor, without navigation, a save, or a content change. Uses the default
 * collapse settings (FUTURE expanded) and a controlled clock; arrival is observed on the focus
 * catch-up path. FUTURE sorts by due when present, so the arriving line (later due, earlier
 * start) sits above another FUTURE line and visibly moves below it on arrival.
 */
for (const embedded of [false, true]) {
  test('a future task arrives in ACTIVE without a write ' + (embedded ? 'in an embedded editor' : 'in the main editor'), async ({ page }) => {
    await page.clock.setFixedTime(new Date(2026, 0, 1))
    await gotoApp(page)
    const title = unique('attention')
    const arriving = '☐ Arriving task {.due: parse_date("2099-12-31")} {.start: parse_datetime("2026-01-01 00:01:00")}'
    const far = '☐ Far task {.start: parse_datetime("2099-01-01 09:00")}'
    const noteId = await seedMultiLineNote(page, `${title}\n${arriving}\n${far}\n☐ Dim task {.prominence: "dimmed"}`)
    await waitForNoteInStore(page, noteId)
    let openTitle = title
    if (embedded) {
      openTitle = unique('attention-host')
      const host = await seedMultiLineNote(page, openTitle + '\n{view(note(id: "' + noteId + '"))}')
      await waitForNoteInStore(page, host)
    }
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: openTitle }).click()
    const url = page.url()
    const row = (index: number) => embedded
      ? page.locator('[data-view-note-id="' + noteId + '"][data-view-line-index="' + index + '"]')
      : page.locator('[data-line-index="' + index + '"]')
    const noteText = () => page.evaluate(async (id) => {
      const { noteStore } = await import('/src/data/NoteStore.ts')
      return noteStore.getNote(id)?.text
    }, noteId)
    const before = await noteText()

    await expect(row(1)).toContainText('Arriving task')
    await expect(row(2)).toContainText('Far task')
    await expect(row(3)).toContainText('Dim task')
    await expect(row(3).locator('[class*=lineContent]')).toHaveCSS('opacity', '0.4')

    await page.clock.setFixedTime(new Date(2026, 0, 1, 0, 0, 59, 999))
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(row(1)).toContainText('Arriving task')

    await page.clock.setFixedTime(new Date(2026, 0, 1, 0, 1))
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(row(1)).toContainText('Far task')
    await expect(row(2)).toContainText('Arriving task')
    await expect(row(3)).toContainText('Dim task')

    await expect(page).toHaveURL(url)
    await waitForSaved(page)
    expect(await noteText()).toBe(before)
  })
}
