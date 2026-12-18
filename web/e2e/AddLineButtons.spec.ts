import { test, expect, type Locator, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

test.beforeEach(async () => { await clearFirestore() })

async function openNote(page: Page, title: string) {
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()
}

/** Clicks near the circle's top edge — outside the thin row it sits on, so this proves the overhang takes clicks. */
async function clickOverhang(button: Locator) {
  const box = (await button.boundingBox())!
  await button.click({ position: { x: box.width / 2, y: 3 } })
}

/** Saved lines of [noteId] as (branchId, content). */
const savedLines = (page: Page, noteId: string) => page.evaluate(async (id: string) => {
  const { noteStore } = await import('/src/data/NoteStore.ts')
  return (noteStore.getNote(id)?.lines ?? []).map((l) => [l.branchId, l.content.trimStart()])
}, noteId)

/**
 * The "+" buttons reach gaps no cursor can: around a view line (whose own row is hidden) and the
 * note's edges. The top one keeps the note's root branch on top, with an empty title.
 */
test('plus buttons add lines around a view and at the top and bottom of the note', async ({ page }) => {
  await gotoApp(page)
  const childTitle = unique('add-child')
  const childId = await seedMultiLineNote(page, `${childTitle}\nChild line`)
  await waitForNoteInStore(page, childId)
  const hostTitle = unique('add-host')
  const hostId = await seedMultiLineNote(page, `${hostTitle}\n{view(note(id: "${childId}"))}\nTail`)
  await waitForNoteInStore(page, hostId)
  await openNote(page, hostTitle)
  await expect(page.getByRole('textbox').filter({ hasText: 'Child line' })).toBeVisible()

  const plus = page.getByRole('button', { name: 'Add line' })
  // Top, before the view, after the view, bottom.
  await expect(plus).toHaveCount(4)

  await clickOverhang(plus.nth(1))
  await page.keyboard.type('Above view')
  await clickOverhang(plus.nth(2))
  await page.keyboard.type('Below view')
  await clickOverhang(plus.nth(3))
  await page.keyboard.type('End')
  await clickOverhang(plus.nth(0))
  await page.keyboard.type('New top')

  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await waitForSaved(page)
  await expect.poll(() => savedLines(page, hostId)).toEqual([
    [hostId, 'New top'],
    [expect.any(String), hostTitle],
    [expect.any(String), 'Above view'],
    [expect.any(String), `{view(note(id: "${childId}"))}`],
    [expect.any(String), 'Below view'],
    [expect.any(String), 'Tail'],
    [expect.any(String), 'End'],
  ])
})

test('a view on the first line shares one button with the top of the note', async ({ page }) => {
  await gotoApp(page)
  const childTitle = unique('first-child')
  const childId = await seedMultiLineNote(page, `${childTitle}\nChild line`)
  await waitForNoteInStore(page, childId)
  const hostId = await seedMultiLineNote(page, `{view(note(id: "${childId}"))}\nTail`)
  await waitForNoteInStore(page, hostId)
  await page.goto(`/note/${hostId}`)
  await expect(page.getByRole('textbox').filter({ hasText: 'Child line' })).toBeVisible()
  // Top (= before the view), after the view, bottom.
  await expect(page.getByRole('button', { name: 'Add line' })).toHaveCount(3)
})
