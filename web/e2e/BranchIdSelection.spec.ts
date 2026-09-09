import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

test.beforeEach(async () => { await clearFirestore() })

test('double-clicking a branch ID selects only the ID', async ({ page }) => {
  await gotoApp(page)
  const title = unique('id-selection')
  const id = await seedMultiLineNote(page, title + '\nChild')
  await waitForNoteInStore(page, id)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()

  const cell = page.locator('[class*="noteIdCell"]').filter({ has: page.locator('span', { hasText: id }) }).first()
  const idText = cell.locator('span').first()
  await expect(idText).toHaveText(id)
  await expect(cell.locator('[class*="lineNumber"]')).toHaveText('1')
  await idText.dblclick()
  await expect.poll(() => page.evaluate(() => window.getSelection()?.toString())).toBe(id)
})
