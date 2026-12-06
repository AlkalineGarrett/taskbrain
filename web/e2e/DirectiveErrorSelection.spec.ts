import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

/**
 * An open directive editor keeps its draft while the user selects the error text under it
 * (`[data-selectable-error]` bypasses the editor's mouse handling). Covers a dimmed row too:
 * the erroring line is a child of a HIDDEN parent, expanded via its summary chevron.
 */
test.beforeEach(async () => { await clearFirestore() })

test('error text is selectable without closing the directive editor or losing its draft', async ({ page }) => {
  await gotoApp(page)
  const title = unique('directive-error')
  const id = await seedMultiLineNote(page, `${title}\n☐ Active\n☐ Hidden parent {.prominence: "hidden"}\n\t☐ Child with error {1 + 1}`)
  await waitForNoteInStore(page, id)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()

  await page.getByRole('button', { name: 'Expand hidden band' }).click()
  await page.getByTitle('{1 + 1}').click()
  const input = page.locator('input[placeholder]').first()
  await expect(input).toBeVisible()
  await input.press('End')
  await input.pressSequentially(' + 2')
  const draft = await input.inputValue()

  const error = page.locator('div[data-selectable-error]')
  await expect(error).toBeVisible()
  const box = (await error.boundingBox())!
  await page.mouse.move(box.x + 2, box.y + box.height / 2)
  await page.mouse.down()
  await page.mouse.move(box.x + box.width - 2, box.y + box.height / 2, { steps: 5 })
  await page.mouse.up()

  expect((await page.evaluate(() => window.getSelection()?.toString() ?? '')).length).toBeGreaterThan(0)
  await expect(input).toBeVisible()
  await expect(input).toHaveValue(draft)
})
