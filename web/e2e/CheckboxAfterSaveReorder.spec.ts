import { test, expect, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

/**
 * B2 regression ("tapping one box toggles a sibling"): a save that reorders lines must leave
 * every row's checkbox bound to its own line. Completing Ping and saving advances it into
 * FUTURE, above Active task; Active task's checkbox must then toggle Active task, not Ping.
 */
test.beforeEach(async () => { await clearFirestore() })

const row = (page: Page, text: string) => page.locator('[data-line-index]').filter({ hasText: text }).first()
const glyph = async (page: Page, text: string) => (await row(page, text).locator('[class*="_prefix_"]').first().innerText()).trim()

test("a checkbox toggles its own line after a save reorders lines", async ({ page }) => {
  await gotoApp(page)
  const title = unique('reorder')
  const id = await seedMultiLineNote(page, `${title}\n☐ Active task\n☐ Ping {recur(after: "1d")}`)
  await waitForNoteInStore(page, id)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()

  await row(page, 'Ping').locator('[class*="_prefix_"]').first().click()
  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await waitForSaved(page)
  // Ping advanced to tomorrow (FUTURE) and now sits above Active task.
  await expect(page.locator('[data-line-index="1"]')).toContainText('Ping')

  await row(page, 'Active task').locator('[class*="_prefix_"]').first().click()
  await expect.poll(() => glyph(page, 'Active task')).toBe('☑')
  expect(await glyph(page, 'Ping')).toBe('↺☐')
})
