import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore } from './support'

/**
 * Mirrors `RecycleFlowTest.kt`.
 *
 * Seed a note where every line is an unchecked task → open it → confirm
 * initial order → click the recycle button → confirm the first task is now
 * at the bottom of the unchecked run, the cursor stayed at index 0 (so the
 * next sibling has floated up), and the button is *still* enabled. Tap a
 * second time and verify the next item defers in turn — that's the
 * "defer multiple items in a row" UX recycle is shaped for.
 *
 * The unchecked checkbox prefix is needed on every line; otherwise the
 * focused first line and its following lines would be different states
 * and recycle would start disabled.
 */
test.describe('RecycleFlow', () => {
  test.beforeEach(async () => { await clearFirestore() })

  test('recycle defers the top task, keeps focus at the same position', async ({ page }) => {
    await gotoApp(page)

    const tA = unique('a')
    const tB = unique('b')
    const tC = unique('c')
    const tD = unique('d')
    const seedId = await seedMultiLineNote(
      page,
      `☐ ${tA}\n☐ ${tB}\n☐ ${tC}\n☐ ${tD}`,
    )
    await waitForNoteInStore(page, seedId)

    await page.getByRole('button', { name: 'All notes' }).click()
    // Match by unique tail — the row's accessible name includes the checkbox prefix.
    await page.getByRole('button', { name: new RegExp(tA) }).click()

    const readTextareas = () =>
      page.locator('textarea').evaluateAll((els) =>
        (els as HTMLTextAreaElement[]).map((el) => el.value),
      )

    // Initial order: A, B, C, D.
    await expect.poll(readTextareas).toEqual([
      expect.stringContaining(tA),
      expect.stringContaining(tB),
      expect.stringContaining(tC),
      expect.stringContaining(tD),
    ])

    // First textarea is auto-focused on open. CommandBar's
    // `onMouseDown preventDefault` keeps it focused when the toolbar
    // button is clicked.
    await expect(page.locator('textarea').first()).toBeFocused()

    const recycleButton = page.getByTitle('Recycle: defer past same-state siblings')
    await expect(recycleButton).toBeEnabled()
    await recycleButton.click()

    // A leapfrogged B/C/D → [B, C, D, A]. Focus stayed at index 0, which now
    // holds B; the button stays enabled because B has unchecked siblings.
    await expect.poll(readTextareas).toEqual([
      expect.stringContaining(tB),
      expect.stringContaining(tC),
      expect.stringContaining(tD),
      expect.stringContaining(tA),
    ])
    await expect(recycleButton).toBeEnabled()
    // The DOM-focused textarea must be the first one (now containing B).
    // Without this check, the unit-level focusedLineIndex assertion can pass
    // while the actual on-screen cursor sits on the moved line.
    await expect(page.locator('textarea').first()).toBeFocused()
    await expect.poll(async () =>
      (await page.locator('textarea').first().inputValue()),
    ).toContain(tB)

    // Tap again: B (still at index 0) defers past C, D, A → [C, D, A, B].
    await recycleButton.click()
    await expect.poll(readTextareas).toEqual([
      expect.stringContaining(tC),
      expect.stringContaining(tD),
      expect.stringContaining(tA),
      expect.stringContaining(tB),
    ])
    await expect(recycleButton).toBeEnabled()
  })
})
