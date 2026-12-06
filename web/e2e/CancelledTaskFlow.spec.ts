import { test, expect, type Page } from '@playwright/test'
import {
  clearFirestore,
  gotoApp,
  seedMultiLineNote,
  syncNoteStore,
  unique,
  waitForNoteInStore,
  waitForSaved,
} from './support'

/**
 * End-to-end coverage of the cancelled task state (⊘). Cross-platform mirror of
 * CancelledTaskFlowTest.kt. These exercise the RUNTIME chain unit tests can't:
 * Firestore persistence + reconstruction + the real editor UI.
 *
 * `⊘ ` matches CHECKBOX_CANCELLED, `☐ ` CHECKBOX_UNCHECKED, `☑ ` CHECKBOX_CHECKED.
 */
function textareaValues(page: Page): Promise<string[]> {
  return page.locator('textarea').evaluateAll((els) =>
    (els as HTMLTextAreaElement[]).map((el) => el.value),
  )
}

test.describe('CancelledTaskFlow', () => {
  test.beforeEach(async () => { await clearFirestore() })

  test('a cancelled line collapses/re-expands with "Collapse completed" (uniform with checked)', async ({ page }) => {
    await gotoApp(page)

    const title = unique('title')
    const cancelledTail = unique('cancelled')
    const seedId = await seedMultiLineNote(page, `${title}\n⊘ ${cancelledTail}`)
    await waitForNoteInStore(page, seedId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: title }).click()

    // Editor open — cancelled line visible (COMPLETED is expanded by default).
    await expect.poll(() => textareaValues(page)).toEqual(
      expect.arrayContaining([expect.stringContaining(cancelledTail)]),
    )

    // Collapse the COMPLETED band via the StatusBar overflow (⋮ / "Note menu").
    const commandBarMenu = page.getByTitle('Note menu').first()
    await commandBarMenu.click()
    await page.getByRole('button', { name: /Collapse completed$/ }).click()

    // Cancelled line is hidden and collapses into the SAME "(N completed)"
    // placeholder as a checked line — proving isClosedLine uniformity.
    await expect.poll(() => textareaValues(page)).not.toEqual(
      expect.arrayContaining([expect.stringContaining(cancelledTail)]),
    )
    await expect(page.getByText('(1 completed)')).toBeVisible()

    // Toggle back — the cancelled line returns.
    await commandBarMenu.click()
    await page.getByRole('button', { name: /Collapse completed$/ }).click()
    await expect.poll(() => textareaValues(page)).toEqual(
      expect.arrayContaining([expect.stringContaining(cancelledTail)]),
    )
  })

  test('"Mark task(s) cancelled" from the command bar persists ⊘ to Firestore', async ({ page }) => {
    await gotoApp(page)

    const title = unique('title')
    const tail = unique('task')
    const seedId = await seedMultiLineNote(page, `${title}\n☐ ${tail}`)
    await waitForNoteInStore(page, seedId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: title }).click()

    // Focus the task line (its textarea holds the content after the gutter glyph).
    await expect.poll(() => textareaValues(page)).toEqual(
      expect.arrayContaining([expect.stringContaining(tail)]),
    )
    const taskIdx = (await textareaValues(page)).findIndex((v) => v.includes(tail))
    expect(taskIdx).toBeGreaterThanOrEqual(0)
    await page.locator('textarea').nth(taskIdx).click()

    // Command bar → "More actions" → "Mark task(s) cancelled".
    await page.getByTitle('More actions').click()
    await page.getByTitle('Mark task(s) cancelled').click()

    // Gutter now shows the cancelled glyph.
    await expect(page.getByText('⊘', { exact: false })).toBeVisible()

    // Save, then re-sync the store from the emulator (defeats own-echo
    // suppression) and assert the WIRE state carries the ⊘ prefix.
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await waitForSaved(page)
    await syncNoteStore(page)

    await page.waitForFunction(
      async ({ rootId, marker }) => {
        const mod = await import('/src/data/NoteStore.ts')
        return mod.noteStore.getNote(rootId)?.text.includes(marker) ?? false
      },
      { rootId: seedId, marker: `⊘ ${tail}` },
      { timeout: 15_000 },
    )
  })

  test('a cancelled task is excluded from a hopper (like a checked one)', async ({ page }) => {
    await gotoApp(page)

    // B is cancelled; with n=2 the hopper takes the first two OPEN tasks (A, C)
    // and skips B — proving cancelled is filtered like checked, not shown.
    const a = unique('A'); const b = unique('B'); const c = unique('C')
    const workId = await seedMultiLineNote(page, `Work\n☐ ${a}\n⊘ ${b}\n☐ ${c}`)
    await waitForNoteInStore(page, workId)

    const todayTitle = unique('today')
    const todayId = await seedMultiLineNote(page, `${todayTitle}\n{view(hopper(note(id: "${workId}"), n: 2))}`)
    await waitForNoteInStore(page, todayId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: todayTitle }).click()

    await expect.poll(() => textareaValues(page)).toEqual(expect.arrayContaining(['Work', a, c]))
    expect(await textareaValues(page)).not.toContain(b)
  })
})
