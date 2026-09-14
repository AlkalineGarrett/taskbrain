import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

test.beforeEach(async () => { await clearFirestore() })

for (const embedded of [false, true]) {
  test('start gates and temporary reveal ' + (embedded ? 'in an embedded editor' : 'in the main editor'), async ({ page }) => {
    await page.clock.setFixedTime(new Date(2026, 0, 1))
    await gotoApp(page)
    const title = unique('attention')
    const noteId = await seedMultiLineNote(page, title + '\n☐ Future task {.start: parse_datetime("2026-01-01 00:01:00")}\n☐ Dim task {.prominence: "dimmed"}')
    await waitForNoteInStore(page, noteId)
    let openTitle = title
    if (embedded) {
      openTitle = unique('attention-host')
      const host = await seedMultiLineNote(page, openTitle + '\n{view(note(id: "' + noteId + '"))}')
      await waitForNoteInStore(page, host)
    }
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: title }).click()
    await page.getByTitle('Note menu').click()
    await page.getByText('Show future', { exact: true }).click()
    if (embedded) {
      await page.getByRole('button', { name: 'All notes' }).click()
      await page.getByRole('button', { name: openTitle }).click()
    }
    const url = page.url()
    const hidden = page.getByRole('button', { name: '1 future · Show', exact: true })
    await expect(hidden).toBeVisible()
    const row = embedded ? page.locator('[data-view-note-id="' + noteId + '"][data-view-line-index="2"]')
      : page.locator('[data-line-index="2"]')
    await expect(row.locator('[class*=lineContent]')).toHaveCSS('opacity', '0.4')
    await hidden.click()
    await expect(hidden).toHaveCount(0)
    await page.getByRole('button', { name: 'Hide', exact: true }).first().click()
    await expect(hidden).toBeVisible()
    await hidden.click()
    // Reveal is local display state, not a rewrite of the persisted start attribute.
    await expect.poll(() => page.evaluate(async id => {
      const { noteStore } = await import('/src/data/NoteStore.ts')
      return noteStore.getNote(id)?.text
    }, noteId)).toContain('.start: parse_datetime("2026-01-01 00:01:00")')
    await page.reload()
    await expect(hidden).toBeVisible()
    await page.clock.setFixedTime(new Date(2026, 0, 1, 0, 0, 59, 999))
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(hidden).toBeVisible()
    await page.clock.setFixedTime(new Date(2026, 0, 1, 0, 1))
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(hidden).toHaveCount(0)
    const task = embedded ? page.locator('[data-view-note-id="' + noteId + '"][data-view-line-index="2"] textarea')
      : page.locator('[data-line-index="2"] textarea')
    await expect(task).toHaveValue(/Future task/)
    await expect(page).toHaveURL(url)
  })
}
