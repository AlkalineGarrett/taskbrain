import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

test.beforeEach(async () => { await clearFirestore() })

for (const embedded of [false, true]) {
  test('recurring task rolls live ' + (embedded ? 'inside a view' : 'in the main note'), async ({ page }) => {
    await gotoApp(page)
    const title = unique('live-recurrence')
    const taskId = await seedMultiLineNote(page, title + '\n☐ Ping {recur(after: "3s")}')
    await waitForNoteInStore(page, taskId)
    let openTitle = title
    if (embedded) {
      openTitle = unique('recurrence-host')
      const hostId = await seedMultiLineNote(page, openTitle + '\n{view(note(id: "' + taskId + '"))}')
      await waitForNoteInStore(page, hostId)
    }
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: openTitle }).click()
    const url = page.url()
    await page.getByText('☐', { exact: false }).first().click()
    if (embedded) {
      await page.getByRole('button', { name: 'Save', exact: true }).click()
      await waitForSaved(page)
    }
    await expect(page.getByText('☑', { exact: false }).first()).toBeVisible()
    await expect(page.getByText('☐', { exact: false }).first()).toBeVisible({ timeout: 10_000 })
    await expect(page).toHaveURL(url)
    await expect.poll(() => page.evaluate(async id => {
      const { noteStore } = await import('/src/data/NoteStore.ts')
      return noteStore.getNote(id)?.text
    }, taskId)).toContain('☐ Ping')
    await page.reload()
    await expect(page.getByText('☐', { exact: false }).first()).toBeVisible()
  })
}
