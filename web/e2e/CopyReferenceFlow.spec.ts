import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

test.describe('CopyReferenceFlow', () => {
  test.beforeEach(async () => { await clearFirestore() })

  // Chromium gates `navigator.clipboard` behind a permissions prompt; grant
  // both so writeText and readText work in headless mode.
  test.use({
    permissions: ['clipboard-read', 'clipboard-write'],
  })

  test('Copy reference writes `note(id: "<id>")` to clipboard', async ({ page }) => {
    await gotoApp(page)

    const tag = unique('copyref')
    const seedId = await seedMultiLineNote(page, `${tag}\nbody`)
    await waitForNoteInStore(page, seedId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: tag }).click()
    await expect(page).toHaveURL(new RegExp(`/note/${seedId}$`))

    // ⋮ button's label is in `title`, not as accessible-name text.
    await page.getByTitle('Note menu').click()
    await page.getByText('Copy reference').click()

    const clip = await page.evaluate(() => navigator.clipboard.readText())
    expect(clip).toBe(`note(id: "${seedId}")`)
  })
})
