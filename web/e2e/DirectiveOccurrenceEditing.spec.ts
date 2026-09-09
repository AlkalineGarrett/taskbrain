import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved, waitForNoteInStoreContaining } from './support'

test.beforeEach(async () => { await clearFirestore() })

test('editing the second identical directive changes only that occurrence', async ({ page }) => {
  await gotoApp(page)
  const title = unique('directive-occurrence')
  const id = await seedMultiLineNote(page, title + '\n☐ {1} {1}\n☐ {1}')
  await waitForNoteInStore(page, id)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()
  const chips = page.locator('[data-directive-range][title="{1}"]')
  await expect(chips).toHaveCount(3)
  await chips.nth(1).click()
  const edit = page.locator('input[class*="editInput"]')
  await expect(edit).toHaveCount(1)
  await edit.fill('2')
  await edit.press('Enter')
  await expect(edit).toHaveCount(0)
  await expect(page.locator('[data-directive-range][title="{2}"]')).toHaveCount(1)
  await expect(chips).toHaveCount(2)
  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await waitForSaved(page)
  await waitForNoteInStoreContaining(page, title + '\n☐ {1} {2}\n☐ {1}')
})

for (const action of ['Confirm', 'Refresh'] as const) {
  test('correcting a parse error with ' + action + ' retains the correction', async ({ page }) => {
    await gotoApp(page)
    const title = unique('directive-correction')
    const id = await seedMultiLineNote(page, title + '\n☐ {<1>}')
    await waitForNoteInStore(page, id)
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: title }).click()
    await page.locator('[data-directive-range][title="{<1>}"]').click()
    const edit = page.locator('input[class*="editInput"]')
    await edit.fill('1')
    await page.getByTitle(action, { exact: true }).click()
    await expect(page.locator('[data-directive-range][title="{1}"]')).toHaveCount(1)
    if (action === 'Refresh') await page.getByTitle('Cancel', { exact: true }).click()
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await waitForSaved(page)
    await waitForNoteInStoreContaining(page, title + '\n☐ {1}')
    await page.reload()
    await expect(page.locator('[data-directive-range][title="{1}"]')).toHaveCount(1)
  })
}
