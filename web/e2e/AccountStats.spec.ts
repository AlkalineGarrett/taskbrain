import { test, expect, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

/** Admin → Account Firestore data → Calculate runs real server queries against the emulator. */
test.beforeEach(async () => { await clearFirestore() })

async function documentCount(page: Page): Promise<number> {
  const section = page.getByRole('region', { name: 'Account Firestore data' })
  await section.getByRole('button', { name: 'Calculate' }).click()
  const value = section.locator('dt:text("Documents") + dd')
  await expect(value).not.toHaveText('Not measured')
  await expect(section.getByRole('button', { name: 'Calculate' })).toBeEnabled()
  return Number((await value.textContent())!.replace(/[^0-9]/g, ''))
}

test('a saved line adds at least one document to the account count', async ({ page }) => {
  await gotoApp(page)
  const first = await seedMultiLineNote(page, `${unique('stats')}\nline one`)
  await waitForNoteInStore(page, first)
  await page.getByRole('button', { name: 'Admin' }).click()
  const before = await documentCount(page)
  expect(before).toBeGreaterThanOrEqual(2)

  const second = await seedMultiLineNote(page, `${unique('stats-more')}\nline two`)
  await waitForNoteInStore(page, second)
  expect(await documentCount(page)).toBeGreaterThanOrEqual(before + 2)
})
